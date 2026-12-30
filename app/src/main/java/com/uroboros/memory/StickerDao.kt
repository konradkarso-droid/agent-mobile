package com.uroboros.memory

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update

/**
 * Строка карантина в урезанном виде: только то, чем её можно отфильтровать и
 * сосчитать. Содержимое НЕ читается — счётчик скрытых говорит, сколько записей
 * не дошло до отбора, и для этого текст записи не нужен. Тот же довод, по
 * которому строки trace в HourglassMemory несут идентификаторы, а не содержимое:
 * список пересекает границу слоя памяти, и дальше им распоряжается вызывающий.
 *
 * Слой здесь обязателен. Слои окна отсекаются уже в SQL (параметр layers у
 * обоих поисков), а в Kotlin стоит второй забор теми же двумя строками, что у
 * видимого пути (см. searchByWords): отбросить RED и чужие слои. Разойдись
 * видимый и скрытый в слоях — запись из архива попала бы в счёт, а такая же
 * видимая не попала бы, и два числа мерили бы разные множества.
 */
data class HiddenRow(
    val id: Long,
    val layer: String
)

/**
 * Касания без подсказки одной записи (Sticker.userMatchUnpromptedCount) и то,
 * по чему правило лидера её отбирает (см. dream.UnpromptedLeader).
 */
data class UnpromptedTouch(
    val id: Long,
    val count: Int,
    val tag: String,
    val rejectedAt: Long?,
    val reviewPending: Boolean,
    /** Текст записи: лидер не считается среди записей, что ничего не утверждают. */
    val content: String = "",
)

/**
 * Дыра №4, вторая половина (аудит 2026-08-21): раньше горячий путь getContext()
 * тянул ВСЮ таблицу в память через getAll() (дважды за вызов — ещё раз внутри
 * migrateExpired), фильтровал и сортировал в Kotlin, а потом писал каждую строку
 * целиком через @Update. Две проблемы:
 *
 *   1. O(N) полный скан на каждое обращение к контексту — на нескольких тысячах
 *      стикеров это заметная пауза на слабом устройстве.
 *   2. @Update пишет ВСЕ колонки строки. Два параллельных обращения (например,
 *      UI "Показать" и вакцина-строка из TOTE-цикла) перетирали друг другу
 *      accessCount и — что хуже — layer: прогрев или остывание молча откатывались.
 *
 * Решение: фильтрация, сортировка и лимит уезжают в SQL; обновления становятся
 * точечными по id и по конкретным колонкам. Инкремент accessCount делается
 * выражением в самом UPDATE, а не read-modify-write в Kotlin — потерянных
 * инкрементов больше не бывает по построению.
 */
@Dao
interface StickerDao {
    /**
     * Вставка доменной записи. Маппинг в строку [StickerRow] — здесь, в L0, а не
     * в мозге (CHECKLIST п.2/п.7): мозг не знает строки, потребители зовут
     * [insert] как прежде, поэтому волна правок у потребителей = 0. Конфликт
     * ключа — ошибка, а не пропуск: дубликат записи не должен молча теряться.
     */
    suspend fun insert(sticker: Sticker): Long = insertRow(
        StickerRow(
            id = sticker.id,
            content = sticker.content,
            createdAt = sticker.createdAt,
            lastAccessedAt = sticker.lastAccessedAt,
            accessCount = sticker.accessCount,
            tag = sticker.tag,
            layer = sticker.layer,
            expiryTime = sticker.expiryTime,
            importance = sticker.importance,
            reviewPending = sticker.reviewPending,
            source = sticker.source,
            confidence = sticker.confidence,
            userMatchCount = sticker.userMatchCount,
            userMatchUnpromptedCount = sticker.userMatchUnpromptedCount,
            rejectedAt = sticker.rejectedAt,
            rejectedVia = sticker.rejectedVia,
            agentRecallCount = sticker.agentRecallCount,
            lastAgentRecallAt = sticker.lastAgentRecallAt,
            basedOnId = sticker.basedOnId,
            contentFolded = sticker.contentFolded,
            speaker = sticker.speaker,
            place = sticker.place,
            chat = sticker.chat,
            addressRing = sticker.addressRing,
            replyTo = sticker.replyTo,
            messageId = sticker.messageId,
            confirmationMessageId = sticker.confirmationMessageId,
            speakerIsBot = sticker.speakerIsBot,
        )
    )

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertRow(row: StickerRow): Long

    @Query("SELECT * FROM stickers WHERE id = :id")
    suspend fun getById(id: Long): Sticker?

    @Query("SELECT * FROM stickers ORDER BY createdAt DESC LIMIT :limit")
    suspend fun getRecent(limit: Int): List<Sticker>

    /** Отбор до чтения текста. Не затрагивает счётчик обращений. */
    @Query("SELECT * FROM stickers WHERE reviewPending = 0 AND rejectedAt IS NULL AND source = 'USER_STATED' " +
        "AND speaker IS NULL AND place IS NULL AND chat IS NULL AND addressRing IS NULL AND basedOnId IS NULL " +
        "AND layer != 'RED' AND length(content) <= :chars " +
        "ORDER BY CASE WHEN id IN (:anchors) THEN 0 ELSE 1 END, createdAt DESC, id DESC LIMIT :limit")
    suspend fun forDreamStudy(limit: Int, chars: Int, anchors: List<Long>): List<Sticker>

    /**
     * Полнотекстовый поиск. reviewPending теперь отсекается В SQL, а не после LIMIT:
     * раньше лимит применялся до фильтра, поэтому наличие спорных записей молча
     * уменьшало число реально возвращаемых результатов.
     *
     * ВНИМАНИЕ (29.08.2026): этот запрос НЕ находит слово, написанное в записи с
     * заглавной буквы, — см. searchAnyCase ниже. Оставлен как есть для тех мест,
     * где регистр заведомо совпадает; путь отбора контекста переведён на
     * searchAnyCase.
     */
    @Query(
        "SELECT * FROM stickers WHERE reviewPending = 0 " +
            "AND content LIKE '%' || :query || '%' " +
            "ORDER BY createdAt DESC LIMIT :limit"
    )
    suspend fun search(query: String, limit: Int): List<Sticker>

    /**
     * Тот же поиск, но не слепнущий на заглавную букву.
     *
     * ЧТО СЛОМАНО. Оператор LIKE в SQLite нечувствителен к регистру ТОЛЬКО для
     * латиницы: для кириллицы он сравнивает байты. Слова вопроса приводятся к
     * нижнему регистру ещё в HourglassMemory.meaningfulWords, а содержимое
     * записи не приводится нигде. Значит слово, стоящее в записи с заглавной
     * буквы, для поиска не существует вовсе.
     *
     * Замер на живой базе 29.08.2026 (13 записей), прямыми запросами:
     *
     *     '%мнем%'   -> 0 записей        '%Мнем%'   -> 1
     *     '%всегда%' -> 0                '%Всегда%' -> 1
     *     '%мой%'    -> 0                '%Мой%'    -> 1
     *
     * Пять пользовательских фраз из шести начинаются со значимого слова, то
     * есть с заглавной буквы, — и каждое такое слово выпадало из отбора.
     *
     * Наблюдённый промах целиком: на вопрос "Какое мнемоническое правило ты
     * знаешь?" слово "мнемоническое" не находилось, оставалось одно "правило"
     * из трёх слов, доля вопроса выходила 33% и запись отсеивалась по узости —
     * в память не уходило НИЧЕГО. С этим запросом доля становится 67% и нужная
     * запись приходит.
     *
     * Это ошибка в сторону пропуска, а она невосстановима: ни одна проверка
     * ниже по конвейеру не добудет запись, которой ей не подали, и молчание на
     * выходе неотличимо от честного "в памяти нет ответа".
     *
     * ЧЕГО ЭТОТ ЗАПРОС НЕ ЧИНИТ, сознательно. Он берёт ровно два варианта —
     * как передали и с заглавной первой буквой, — потому что заглавная в
     * середине предложения бывает почти только в начале слова. ВЕСЬ КАПС и
     * заглавные внутри слова остаются ненайденными. Общего решения в SQLite
     * нет: UPPER() и LOWER() там такие же ASCII-only, как и сам LIKE, поэтому
     * второй вариант обязан прийти готовым из Kotlin.
     *
     * ПРИВЕДЁННАЯ КОЛОНКА. Настоящая починка — [Sticker.contentFolded]: там
     * содержимое уже приведено (util.TextFold), и слово вопроса, приведённое
     * тем же правилом, находит и ВЕСЬ КАПС, и латинскую «ë». Два LIKE по
     * content остаются только для записей, у которых колонка ещё не заполнена
     * (между обновлением и проходом MemoryDatabase.fillFolded), — чтобы в этот
     * промежуток ничего не пропало.
     *
     * Два LIKE вместо одного полный скан не удваивают: скан и так один, просто
     * на каждой строке проверяются два условия вместо одного.
     *
     * СЛОИ — В САМОМ ЗАПРОСЕ, а не после него. Лимит режет по createdAt, самые
     * новые первыми, а холодные записи по определению самые старые. Если
     * слои отсекать после лимита, частое слово, набравшее limit горячих
     * записей, вытесняло бы холодную всегда, и окно холода говорило бы
     * «искал — пусто» при живой записи. С условием на слой каждое окно
     * набирает кандидатов только из своих слоёв.
     *
     * РЕПЛИКИ ЛЕНТЫ — ТОЖЕ В САМОМ ЗАПРОСЕ, по той же причине. [excluded] —
     * реплики владельца, которые модель видит в этом запросе (см. параметр
     * excludedTexts у HourglassMemory.getContextWithSummary). Автозапись кладёт
     * каждую реплику, и они — самые новые записи базы. Отсекай их после
     * лимита, и получились бы две поломки: слово, частое в разговоре, набрало
     * бы limit реплик ленты и вытеснило живую запись, а лестница остановилась
     * бы на ступени, где нашлись одни реплики, и короче не пошла бы. Условие
     * ловит точный текст — автозапись кладёт реплику без обрезки; запись того
     * же текста в другой форме отсекается вторым забором в лестнице.
     *
     * Пустой список — не исключать ничего: Room разворачивает его в `NOT IN ()`,
     * а это в SQLite всегда истина. Длина списка — число ходов ленты плюс
     * один, то есть десятки строк: до потолка переменных SQLite (999 на
     * старых версиях) далеко.
     */
    @Query(
        "SELECT * FROM stickers WHERE reviewPending = 0 AND layer IN (:layers) " +
            "AND (contentFolded LIKE '%' || :query || '%' " +
            "OR (contentFolded IS NULL AND (content LIKE '%' || :query || '%' " +
            "OR content LIKE '%' || :queryCapitalized || '%'))) " +
            "AND content NOT IN (:excluded) " +
            "ORDER BY createdAt DESC LIMIT :limit"
    )
    suspend fun searchAnyCase(
        query: String,
        queryCapitalized: String,
        limit: Int,
        layers: List<String>,
        excluded: List<String>
    ): List<Sticker>

    /**
     * Сколько записей слоёв [layers] содержат [query] — тем же условием, что
     * [searchAnyCase], без лимита и исключений. Редкость слова для порядка
     * записей в окне якорей (HourglassMemory, nav.Anchors).
     */
    @Query(
        "SELECT COUNT(*) FROM stickers WHERE reviewPending = 0 AND layer IN (:layers) " +
            "AND (contentFolded LIKE '%' || :query || '%' " +
            "OR (contentFolded IS NULL AND (content LIKE '%' || :query || '%' " +
            "OR content LIKE '%' || :queryCapitalized || '%')))"
    )
    suspend fun countContaining(query: String, queryCapitalized: String, layers: List<String>): Int

    /** Сколько записей в слоях [layers], кроме ждущих решения, — знаменатель редкости слова. */
    @Query("SELECT COUNT(*) FROM stickers WHERE reviewPending = 0 AND layer IN (:layers)")
    suspend fun countInLayers(layers: List<String>): Int

    /**
     * Зеркало searchAnyCase: те же слова, но по записям В КАРАНТИНЕ.
     *
     * Зачем. Все три запроса пути чтения начинаются с `reviewPending = 0`, то
     * есть спорная запись для отбора не существует — не "нашлась и отброшена", а
     * не нашлась вовсе. На экране это неотличимо от честного "в памяти нет
     * ответа", а лечится противоположным: там двигают пороги, здесь разбирают
     * очередь. Этот запрос существует только чтобы назвать второй случай числом.
     *
     * ДУБЛИРОВАНИЕ, которое нельзя убрать. Пара условий LIKE здесь обязана
     * совпадать с searchAnyCase дословно, иначе два числа посчитают разные
     * множества и разойдутся молча. Свести их в одно место нечем: SQL не умеет
     * звать другой @Query. Держится это равенство ничем, кроме соседства —
     * подставной DAO не воспроизводит SQLite и такого расхождения не поймает
     * (см. границу в LadderSearchTest). Меняя регистровую починку в searchAnyCase
     * — например, добавляя вариант для ВСЕГО КАПСА, — правьте и здесь.
     *
     * ORDER BY стоит не ради порядка, а ради повторяемости: при обрезке лимитом
     * без него набор возвращаемых строк не определён, и один и тот же вопрос мог
     * бы давать разные числа. Прибор, показания которого дрожат сами по себе,
     * хуже грубого.
     *
     * Условие на слои — то же, что у видимого пути, и по той же причине (см.
     * KDoc searchAnyCase): иначе лимит отрезал бы скрытые записи холода раньше
     * фильтра, и счёт скрытых описывал бы другое множество, чем видимый поиск.
     * См. KDoc у HiddenRow.
     */
    @Query(
        "SELECT id, layer FROM stickers WHERE reviewPending = 1 AND rejectedAt IS NULL " +
            "AND layer IN (:layers) " +
            "AND (contentFolded LIKE '%' || :query || '%' " +
            "OR (contentFolded IS NULL AND (content LIKE '%' || :query || '%' " +
            "OR content LIKE '%' || :queryCapitalized || '%'))) " +
            "ORDER BY createdAt DESC LIMIT :limit"
    )
    suspend fun searchHiddenAnyCase(
        query: String,
        queryCapitalized: String,
        limit: Int,
        layers: List<String>
    ): List<HiddenRow>

    /**
     * Ранжированная выборка по набору слоёв — замена getAll()+сортировки в Kotlin.
     *
     * CASE воспроизводит ровно Importance.valueOf(importance).ordinal по убыванию
     * (LOW=0, MEDIUM=1, HIGH=2): сортировка по самой строке дала бы алфавитный
     * порядок HIGH/LOW/MEDIUM, то есть другой результат. Неизвестное значение
     * importance деградирует до 0, то есть до ранга LOW, а не роняет выборку
     * исключением — то же правило, что и в HourglassMemory.importanceRank.
     *
     * Равенство этой строки и enum ничем внутри файла не держится: SQL не знает
     * про Importance. Держит его снаружи ImportanceRankTest — он падает, если в
     * Importance добавить значение или переставить объявления. Меняя enum,
     * правьте и CASE: тест поймает изменение enum, но саму эту строку он не
     * читает и опечатку в ней не увидит.
     *
     * Чего здесь нет: отметки о том, что сработала ветка ELSE. Мусорное значение
     * важности неотличимо от честного LOW, и по этой выборке о нём не узнать.
     */
    @Query(
        "SELECT * FROM stickers WHERE reviewPending = 0 AND layer IN (:layers) " +
            "ORDER BY CASE importance WHEN 'HIGH' THEN 2 WHEN 'MEDIUM' THEN 1 ELSE 0 END DESC, " +
            "createdAt DESC LIMIT :limit"
    )
    suspend fun getRanked(layers: List<String>, limit: Int): List<Sticker>

    /** Только те строки, которым реально пора менять слой, — вместо скана всей таблицы. */
    @Query("SELECT * FROM stickers WHERE expiryTime IS NOT NULL AND expiryTime <= :now")
    suspend fun getExpired(now: Long): List<Sticker>

    /** Точечная запись слоя: не трогает accessCount, reviewPending и содержимое. */
    @Query("UPDATE stickers SET layer = :layer, expiryTime = :expiryTime WHERE id = :id")
    suspend fun updateLayer(id: Long, layer: String, expiryTime: Long?)

    /** Инкремент внутри SQL — параллельные обращения не теряют счёт. */
    @Query("UPDATE stickers SET accessCount = accessCount + 1, lastAccessedAt = :now WHERE id = :id")
    suspend fun touchAccess(id: Long, now: Long)

    /**
     * Item 3: отметка о том, что запись оказалась уместной по запросу пользователя.
     *
     * Отдельно от touchAccess, и слить их нельзя, хотя соблазн есть. touchAccess
     * растёт у всего, что попало в выдачу, а выдачей распоряжается сортировка по
     * важности — то есть его рост частично объясняется тем, что запись уже стояла
     * наверху. Здесь считается другое: запись прошла отбор релевантности по словам
     * запроса, а этот отбор важность не читает. Слияние спрятало бы ровно ту ошибку,
     * ради которой счётчик и заводится, — бесполезную запись, закрепившуюся в топе.
     *
     * lastAccessedAt намеренно не трогается: давность обращения — это ось Prism,
     * и подмешивать в неё второй смысл значило бы сдвигать сроки жизни записей
     * побочным действием.
     *
     * Кто именно считается пользователем, решает не DAO, а вызывающий: сюда доходят
     * только те записи, про которые это уже решено.
     */
    @Query("UPDATE stickers SET userMatchCount = userMatchCount + 1 WHERE id = :id")
    suspend fun touchUserMatch(id: Long)

    /**
     * Касание без подсказки агента — см. Sticker.userMatchUnpromptedCount.
     * Зовётся рядом с [touchUserMatch], а не вместо него: старый счётчик
     * считает всё. Кому засчитывать, решает вызывающий (promptedStems).
     */
    @Query("UPDATE stickers SET userMatchUnpromptedCount = userMatchUnpromptedCount + 1 WHERE id = :id")
    suspend fun touchUserMatchUnprompted(id: Long)

    @Query("SELECT * FROM stickers ORDER BY createdAt DESC")
    suspend fun getAll(): List<Sticker>

    /**
     * Видимые записи, сказанные одним собеседником ([speaker] — его ключ, как
     * его пишет дверь записи, memory.Heard), свежие первыми. Для узкого отбора
     * чата телеграма (gate.ChatRecall): чужому собеседнику видно только это.
     * Ничего не греет и обращением не считается — как [getById]. Красного
     * слоя нет: он подаётся стеной.
     */
    @Query(
        "SELECT * FROM stickers WHERE speaker = :speaker AND reviewPending = 0 AND rejectedAt IS NULL " +
            "AND layer != 'RED' ORDER BY createdAt DESC LIMIT :limit"
    )
    suspend fun saidBy(speaker: String, limit: Int): List<Sticker>

    /**
     * Видимые записи одной персоны — SQL-предфильтр по говорящему для горячего
     * пути: портрет и имя на экране (MainActivity) и поправка о себе
     * (HourglassMemory.correctOwn) читают только их, а не всю базу (разбор
     * §2.1: dao.getAll() в горячем пути запрещён — ARCHITECTURE §3.3). Параметры
     * — из Coordinates.speakerQuery, обратного к Coordinates.speakerOf:
     * предфильтр и подсчёт говорящего обязаны отбирать одни и те же записи, и
     * держит это соседство двух отображений в одном файле Coordinates.
     *
     * Слой, в отличие от [saidBy], не отбирается — НАМЕРЕННО: правила
     * потребителей не меняются (портрет nav.Portrait.ownRecords и поправка
     * nav.OwnCorrection слоя не смотрят), и предфильтр, глядящий на слой,
     * разошёлся бы с ними. Очередь проверки и отвергнутые — как у них же.
     */
    @Query(
        "SELECT * FROM stickers WHERE reviewPending = 0 AND rejectedAt IS NULL " +
            "AND (speaker = :speaker OR (speaker IS NULL AND source = :source)) " +
            "ORDER BY createdAt DESC"
    )
    suspend fun recordsOf(speaker: String?, source: String?): List<Sticker>

    /**
     * Видимые записи, прозвучавшие в одном чате ([chat] — ключ чата и ветки,
     * memory.Heard), свежие первыми. Для группы: ей видно только сказанное в
     * ней. В остальном — как [saidBy].
     */
    @Query(
        "SELECT * FROM stickers WHERE chat = :chat AND reviewPending = 0 AND rejectedAt IS NULL " +
            "AND layer != 'RED' ORDER BY createdAt DESC LIMIT :limit"
    )
    suspend fun saidIn(chat: String, limit: Int): List<Sticker>

    /**
     * Пул сравнения по тегу и слоям: с ним сверяют при сохранении, перед приёмом
     * и при показе спора. Записи из очереди в нём есть — спор с ними ещё не
     * решён. Отвергнутых нет: они больше не часть памяти, с которой спорят.
     * Иначе запись, сказанная заново после отвержения, отсеивалась бы как повтор
     * отвергнутой, а ждущая в очереди числилась бы спорящей с тем, что уже
     * отвергнуто.
     */
    @Query("SELECT * FROM stickers WHERE tag = :tag AND layer IN (:layers) AND rejectedAt IS NULL")
    suspend fun getByTagInLayers(tag: String, layers: List<String>): List<Sticker>

    /**
     * Очередь: скрытые записи, ждущие решения. Отвергнутые сюда не входят — они
     * скрыты тем же битом, но решение по ним уже принято (см. Sticker.rejectedAt).
     */
    @Query("SELECT * FROM stickers WHERE reviewPending = 1 AND rejectedAt IS NULL ORDER BY createdAt DESC")
    suspend fun getPendingReview(): List<Sticker>

    /**
     * Снять бит — принять запись из очереди. Отвергнутую не снимает: принять
     * её отсюда нельзя, даже если номер пришёл по ошибке.
     */
    @Query("UPDATE stickers SET reviewPending = 0 WHERE id = :id AND rejectedAt IS NULL")
    suspend fun clearReviewPending(id: Long)

    /**
     * Отвергнуть запись: скрыть и отметить момент и путь решения одним запросом,
     * чтобы не было мгновения, когда запись отмечена, но видна, или скрыта, но
     * числится ждущей, или отмечена без пути.
     *
     * ПЕРВОЕ РЕШЕНИЕ ОСТАЁТСЯ. Уже отвергнутую запись запрос не трогает: иначе
     * второе нажатие другим путём перетёрло бы и момент, и путь первого, и из
     * базы нельзя было бы узнать, почему запись на самом деле замолчала.
     *
     * @return сколько записей изменено: 1 — отвергнута сейчас; 0 — записи с
     *         таким номером нет или она уже отвергнута. Чем именно из двух,
     *         запрос не различает — это видно по [getById].
     */
    @Query(
        "UPDATE stickers SET reviewPending = 1, rejectedAt = :at, rejectedVia = :via " +
            "WHERE id = :id AND rejectedAt IS NULL"
    )
    suspend fun reject(id: Long, at: Long, via: String): Int

    /** Отвергнутые записи, последние решения первыми. */
    @Query("SELECT * FROM stickers WHERE rejectedAt IS NOT NULL ORDER BY rejectedAt DESC")
    suspend fun getRejected(): List<Sticker>

    @Query("SELECT COUNT(*) FROM stickers WHERE rejectedAt IS NOT NULL")
    suspend fun countRejected(): Int

    /**
     * Поднять бит у записи, уже лежащей в базе.
     *
     * ЗАЧЕМ ОТДЕЛЬНЫЙ ЗАПРОС. До его появления бит поднимался ровно одним
     * способом — при вставке новой записи. Значит запись, однажды попавшая в
     * выдачу, оставалась там навсегда, чем бы ей ни противоречило пришедшее
     * после: проверка стоит на входе и назад не смотрит. Полная перезапись
     * строки через @Update для этого не годится — она затирает слой и
     * счётчики (см. KDoc интерфейса).
     *
     * КТО РЕШАЕТ. Никакой механизм этот запрос сам не зовёт и звать не должен:
     * правило противоречия отвечает «спорят или нет» и не знает, какая из двух
     * сторон верна. Выбор стороны — решение человека, и запрос существует
     * только чтобы это решение можно было исполнить.
     *
     * НАПРАВЛЕНИЕ ПРОМАХА. Скрытие обратимо: запись цела, попадает в очередь и
     * принимается назад одним нажатием. Этим оно отличается от приёма, который
     * необратим, и поэтому здесь допустимо то, что для приёма запрещено, —
     * например применить действие сразу к нескольким записям.
     *
     * ЧЕГО НЕ УМЕЕТ. Причина поднятия здесь не сохраняется, как не сохраняется
     * и при вставке: в очереди запись, скрытая рукой человека, неотличима от
     * скрытой проверкой. Повторный вызов на уже скрытой записи ничего не
     * меняет и ошибкой не является.
     */
    @Query("UPDATE stickers SET reviewPending = 1 WHERE id = :id")
    suspend fun setReviewPending(id: Long)

    /** Сбросить очередь. Отвергнутые не выпускает: сброс касается только ждущих. */
    @Query("UPDATE stickers SET reviewPending = 0 WHERE reviewPending = 1 AND rejectedAt IS NULL")
    suspend fun clearAllReviewPending(): Int

    /**
     * Полная перезапись строки. Оставлена для RiskTrigger в saveEvent() — там строка
     * только что вставлена и никто другой её ещё не видит. В путях чтения НЕ
     * использовать: см. KDoc интерфейса.
     *
     * Строка — [StickerRow]: entity= в аннотации направляет Room на строку L0,
     * а сигнатура остаётся доменной, поэтому потребители не меняются.
     */
    @Update(entity = StickerRow::class)
    suspend fun update(sticker: Sticker)

    @Query("SELECT COUNT(*) FROM stickers")
    suspend fun count(): Int

    // --- Canary (2026-08-22): read-only метрики для снимка "до/после" первого
    // реального запуска sweep. Взято из чужого опыта (canary-скрипт praxis):
    // поведенческий дрейф ловится сравнением цифр, а не отсутствием краша.
    //
    // Все запросы ниже — только COUNT/MIN, без загрузки строк в память: снимок
    // не должен сам создавать ту нагрузку, ради контроля которой он снимается.
    // Ни один из них ничего не пишет. Схема БД не меняется, миграция не нужна.

    /** Сколько строк реально просрочено на момент now — размер накопленного долга. */
    @Query("SELECT COUNT(*) FROM stickers WHERE expiryTime IS NOT NULL AND expiryTime <= :now")
    suspend fun countExpired(now: Long): Int

    /** Сколько строк в конкретном слое — для распределения по спектру. */
    @Query("SELECT COUNT(*) FROM stickers WHERE layer = :layer")
    suspend fun countInLayer(layer: String): Int

    /**
     * Сколько ждут решения. Отвергнутые не считаются — см. countRejected.
     * Sweep их не трогает: число обязано остаться прежним.
     */
    @Query("SELECT COUNT(*) FROM stickers WHERE reviewPending = 1 AND rejectedAt IS NULL")
    suspend fun countPendingReview(): Int

    /** Самый старый истёкший срок — показывает, насколько давно копится долг. */
    @Query("SELECT MIN(expiryTime) FROM stickers WHERE expiryTime IS NOT NULL AND expiryTime <= :now")
    suspend fun oldestExpiredAt(now: Long): Long?

    // --- Canary, добавка 2026-08-22 (после первого снимка на устройстве).
    //
    // Первый реальный замер показал "Просрочено 0" при 14 записях. Это могло
    // означать две разные вещи, и снимок их не различал:
    //   (а) сроки у записей есть, но все ещё не наступили — sweep'у просто рано;
    //   (б) сроков нет вовсе (expiryTime IS NULL) — sweep'у нечего разбирать
    //       никогда, и ждать бессмысленно.
    // Оба запроса ниже существуют ровно ради этого различения.

    /**
     * Ближайший ещё НЕ наступивший срок истечения, либо null если таких нет.
     *
     * Условие "> :now" обязательно: без него MIN вернул бы самый старый
     * просроченный срок, то есть продублировал бы oldestExpiredAt и выдал бы
     * прошлое за "ближайшее будущее". Сейчас просроченных нет и разницы не
     * видно — тем важнее заложить правильно, пока это ничего не стоит.
     */
    @Query("SELECT MIN(expiryTime) FROM stickers WHERE expiryTime IS NOT NULL AND expiryTime > :now")
    suspend fun nextExpiryAt(now: Long): Long?

    /**
     * Сколько строк вообще без срока. Это и есть диагноз случая (б): такие
     * записи не попадут в sweep ни сегодня, ни через год.
     */
    @Query("SELECT COUNT(*) FROM stickers WHERE expiryTime IS NULL")
    suspend fun countWithoutExpiry(): Int

    // --- Наблюдение за счётчиком пользы (item 3).
    //
    // Три запроса нужны втроём и по отдельности мало что говорят. Общая сумма
    // отвечает на вопрос "механизм вообще хоть раз сработал" — без неё «правило
    // написано, но не применяется» неотличимо от «правило применяется, совпадений
    // нет». Число записей со счётом больше нуля вместе с суммой показывает, размазан
    // ли счёт по многим записям или собрался на одной. Максимум даёт верхнюю границу
    // разброса — без него не из чего назначать пороги, когда дойдёт до вывода
    // важности.
    //
    // Все три только читают и ничего не меняют.

    /** Сколько отметок пользы поставлено всего. Ноль здесь значит "не сработало ни разу". */
    @Query("SELECT COALESCE(SUM(userMatchCount), 0) FROM stickers")
    suspend fun sumUserMatches(): Int

    /** Сколько записей хоть раз оказались уместными. */
    @Query("SELECT COUNT(*) FROM stickers WHERE userMatchCount > 0")
    suspend fun countWithUserMatches(): Int

    /** Самая часто пригождавшаяся запись — верхняя граница разброса. */
    @Query("SELECT COALESCE(MAX(userMatchCount), 0) FROM stickers")
    suspend fun maxUserMatches(): Int

    /** Сколько касаний без подсказки агента всего (Sticker.userMatchUnpromptedCount). */
    @Query("SELECT COALESCE(SUM(userMatchUnpromptedCount), 0) FROM stickers")
    suspend fun sumUnpromptedUserMatches(): Int

    /** Больше всего касаний без подсказки у одной записи — у лидера. */
    @Query("SELECT COALESCE(MAX(userMatchUnpromptedCount), 0) FROM stickers")
    suspend fun maxUnpromptedUserMatches(): Int

    /**
     * Записи с касаниями без подсказки — для лидера (см. dream.UnpromptedLeader).
     * Отбор тот же, что у правила лидера, и там же объяснён; в Kotlin он
     * повторён, и правило закрепляется тестами там, а не здесь.
     */
    @Query(
        "SELECT id, userMatchUnpromptedCount AS count, tag, rejectedAt, reviewPending, content FROM stickers " +
            "WHERE userMatchUnpromptedCount > 0 AND rejectedAt IS NULL AND reviewPending = 0 " +
            "AND tag != '" + Prism.IDENTITY_TAG + "'"
    )
    suspend fun unpromptedTouches(): List<UnpromptedTouch>

    // --- Строки «о себе» в стене (см. dream.SelfLine).
    //
    // «Принятая» строка — с меткой identity, не на проверке и не отвергнутая.
    // Условие одно на все запросы ниже; стена, счёт стены и правило подсказки
    // обязаны видеть один и тот же набор.
    //
    // Строка о себе — с основанием (basedOnId); без основания — строка паспорта
    // (dream.Passport), у неё свои запросы ниже. Почему развести — там.

    /**
     * Тексты принятых строк «о себе», старые первыми, не больше [limit]. Это
     * нажитое в стене (LlmEngine.wallFor) и основание правила подсказки
     * (promptedStems): стена — подсказка ровно в том составе, в каком стоит.
     * Порядок по времени создания: новая строка встаёт в конец, и совпавшее
     * начало стены движок переиспользует.
     */
    @Query(
        "SELECT content FROM stickers WHERE tag = '" + Prism.IDENTITY_TAG + "' AND basedOnId IS NOT NULL " +
            "AND reviewPending = 0 AND rejectedAt IS NULL ORDER BY createdAt ASC, id ASC LIMIT :limit"
    )
    suspend fun identityWall(limit: Int): List<String>

    /** Сколько строк «о себе» принято — для потолка стены (SelfLine.WALL_CEILING). */
    @Query(
        "SELECT COUNT(*) FROM stickers WHERE tag = '" + Prism.IDENTITY_TAG + "' AND basedOnId IS NOT NULL " +
            "AND reviewPending = 0 AND rejectedAt IS NULL"
    )
    suspend fun countAcceptedIdentity(): Int

    /** Строка «о себе», ждущая решения, самая новая; null — такой нет. */
    @Query(
        "SELECT * FROM stickers WHERE tag = '" + Prism.IDENTITY_TAG + "' AND basedOnId IS NOT NULL " +
            "AND reviewPending = 1 AND rejectedAt IS NULL ORDER BY createdAt DESC LIMIT 1"
    )
    suspend fun pendingIdentity(): Sticker?

    /** Принятые строки паспорта (dream.Passport), старые первыми — для стены. */
    @Query(
        "SELECT content FROM stickers WHERE tag = '" + Prism.IDENTITY_TAG + "' AND basedOnId IS NULL " +
            "AND reviewPending = 0 AND rejectedAt IS NULL ORDER BY createdAt ASC, id ASC"
    )
    suspend fun passportWall(): List<String>

    /**
     * Принять все ждущие строки паспорта (dream.Passport) разом; возвращает,
     * сколько снято. Только паспорт — метка identity без основания; строки о
     * себе (с основанием) и обычные записи в очереди не задевает, отвергнутые
     * тоже. Почему паспорт принимается без человека — у dream.Passport,
     * «ПУТЬ СТРОКИ».
     */
    @Query(
        "UPDATE stickers SET reviewPending = 0 WHERE tag = '" + Prism.IDENTITY_TAG + "' AND basedOnId IS NULL " +
            "AND reviewPending = 1 AND rejectedAt IS NULL"
    )
    suspend fun acceptPendingPassport(): Int

    /** Все строки паспорта — принятые, ждущие и отвергнутые: что уже предлагалось. */
    @Query("SELECT * FROM stickers WHERE tag = '" + Prism.IDENTITY_TAG + "' AND basedOnId IS NULL ORDER BY createdAt ASC, id ASC")
    suspend fun passportAll(): List<Sticker>

    /**
     * Строки «о себе» с основанием [baseId], которые человек уже решил:
     * принятые или отвергнутые. Ждущая решения сюда не входит — о ней
     * отдельный запрос [pendingIdentity].
     */
    @Query(
        "SELECT * FROM stickers WHERE tag = '" + Prism.IDENTITY_TAG + "' AND basedOnId = :baseId " +
            "AND (rejectedAt IS NOT NULL OR reviewPending = 0)"
    )
    suspend fun settledIdentityBasedOn(baseId: Long): List<Sticker>

    // --- Разовый ремонт провенанса (2026-08-24).
    //
    // Строки, созданные ДО правки "дыры №4", помечены USER_STATED/OBSERVED,
    // хотя писал их сам агент: тогда saveEvent() вообще не принимал провенанс.
    // Правка кода прошлые строки не переписывает, поэтому они до сих пор лежат
    // в горячей памяти и читаются моделью как сказанное пользователем.
    //
    // Критерий по СОДЕРЖИМОМУ, а не по дате. Дата сработала бы только на этой
    // конкретной базе и промахнулась бы на записях, перенесённых с другого
    // устройства. Условие source = :oldSource делает запрос идемпотентным:
    // повторный запуск не найдёт ни одной строки и вернёт 0.
    //
    // Обе колонки меняются одним запросом: провенанс — это пара "кто сказал"
    // и "насколько уверенно", и переставить только половину значило бы
    // заменить одну неправду другой.
    //
    // Это сознательное исключение из правила "провенанс ставится один раз при
    // создании и не пересматривается" (см. Sticker.kt). Запрос существует
    // только ради разового ремонта и не должен вызываться из горячих путей.
    @Query(
        "UPDATE stickers SET source = :newSource, confidence = :newConfidence " +
            "WHERE source = :oldSource AND content LIKE :contentPrefix || '%'"
    )
    suspend fun reassignProvenanceByPrefix(
        contentPrefix: String,
        oldSource: String,
        newSource: String,
        newConfidence: String
    ): Int
}
