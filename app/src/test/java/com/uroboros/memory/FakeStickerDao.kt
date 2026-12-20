package com.uroboros.memory

/**
 * Подставной StickerDao для обычных JVM-тестов. Живёт в тестовом наборе
 * исходников, в APK не попадает.
 *
 * Устройство. Ответы задаются лямбдами, обращения записываются списками. Ни
 * настоящей базы, ни Android — значит тест запускается на CI за миллисекунды и
 * его результат не зависит от содержимого устройства.
 *
 * НЕПОДГОТОВЛЕННЫЙ МЕТОД БРОСАЕТ ИСКЛЮЧЕНИЕ, а не возвращает ноль или пустой
 * список. Методов в интерфейсе под три десятка, а любой путь чтения трогает
 * шесть-восемь;
 * молчаливое умолчание у остальных двадцати означало бы зелёный тест на пустом
 * месте — проверяемый код позвал бы что-то незамеченное и получил бы правдоподобный
 * ответ ни о чём. Падение с именем метода вдобавок отвечает на вопрос, что путь
 * трогает НА САМОМ ДЕЛЕ, а не по чьей-то памяти: неожиданное падение здесь — это
 * находка, а не поломка теста.
 *
 * ЧЕГО ЭТА ПОДДЕЛКА НЕ УМЕЕТ, и это важнее того, что умеет:
 *
 * 1. Она не воспроизводит SQLite. Настоящий searchAnyCase сравнивает байты, и
 *    кириллическое слово с заглавной буквы поэтому не находится строчным
 *    префиксом — ради чего второй параметр и заведён. Здесь ответ отдаёт лямбда
 *    теста, то есть найдётся ровно то, что тест положил.
 *
 *    Отсюда граница: через эту подделку доказуемо только то, что вызывающий
 *    ЗАПРАШИВАЕТ оба варианта регистра. Что он их НАХОДИТ — свойство SQL, и
 *    проверяется оно либо на устройстве, либо тестом с базой в памяти. Тест,
 *    заявляющий здесь второе, будет зелёным при сломанном запросе.
 *
 *    То же и вдвойне про searchHiddenAnyCase. Он обязан искать теми же двумя
 *    условиями LIKE, что и searchAnyCase, иначе видимое и скрытое сосчитаются
 *    по разным множествам. Здесь оба ответа приходят от разных лямбд теста,
 *    так что расхождение самих запросов эта подделка не увидит НИКОГДА —
 *    равенство держится только соседством в StickerDao.kt. Доказуемо здесь
 *    лишь то, что вызывающий спрашивает оба, на тех же ступенях и теми же
 *    префиксами.
 *
 * 2. Она не сортирует и не режет лимитом. Настоящие getRanked и searchAnyCase
 *    делают ORDER BY и LIMIT на стороне базы; здесь лямбда возвращает что дали,
 *    включая случай, когда записей больше запрошенного лимита. Тест, которому
 *    важен лимит базы, должен резать сам — иначе он проверит не то.
 *
 * 3. Она ничего не хранит между вызовами: записанные touchAccess и touchUserMatch
 *    не меняют того, что вернёт следующий getRanked. Проверять здесь можно факт
 *    обращения, а не его последствия.
 *
 * update() ОСТАВЛЕН НЕПОДГОТОВЛЕННЫМ НАМЕРЕННО, и это не пробел. Путь сохранения
 * пишет запись ровно один раз: вердикт проверки вычисляется до вставки и входит
 * в неё. Второй записи там взяться неоткуда, и если она появится, падение с
 * именем метода скажет об этом само — отдельного утверждения в тестах на это нет.
 */
class FakeStickerDao : StickerDao {

    // --- Что отдавать (задаёт тест) ---

    /** Ответ на getRanked(layers, limit). */
    var onGetRanked: ((layers: List<String>, limit: Int) -> List<Sticker>)? = null

    /**
     * Ответ на searchAnyCase(query, queryCapitalized, limit, layers, excluded). Слои
     * приходят лямбде, но подделка по ним НЕ фильтрует — как и LIKE, это
     * свойство SQL; тест, которому нужен отсев по слою, делает его сам.
     *
     * Условие `content NOT IN (:excluded)` подделка ставит сама, на ответ
     * лямбды, — то же условие, что в запросе. Но ставит ПОСЛЕ лямбды, а в SQL
     * оно стоит до лимита. Тест, которому важен этот порядок (реплики ленты не
     * должны вытеснять живую запись лимитом), берёт список исключений из
     * searchCalls.last() внутри своей лямбды и отсекает до лимита сам.
     */
    var onSearchAnyCase: ((query: String, queryCapitalized: String, limit: Int, layers: List<String>) -> List<Sticker>)? = null

    /**
     * Ответ на searchHiddenAnyCase(query, queryCapitalized, limit, layers) — записи в
     * карантине. Лямбда СВОЯ, а не общая с onSearchAnyCase: тест обязан иметь
     * возможность задать разные ответы видимому и скрытому поиску, иначе
     * случай "нашлось ноль, а трое скрыты" — ради которого счётчик и заведён —
     * выразить было бы нечем.
     */
    var onSearchHiddenAnyCase: ((query: String, queryCapitalized: String, limit: Int, layers: List<String>) -> List<HiddenRow>)? = null

    /**
     * Ответ на countContaining(query, queryCapitalized, layers) — сколько записей
     * содержат слово; по нему окно якорей считает редкость слова. Строку в
     * заглавной лямбда не получает: подделка, как и для searchAnyCase, не
     * воспроизводит LIKE.
     */
    var onCountContaining: ((query: String, layers: List<String>) -> Int)? = null

    /** Ответ на countInLayers(layers) — всего записей в слоях, знаменатель редкости. */
    var onCountInLayers: ((layers: List<String>) -> Int)? = null

    /** Ответ на getAll() — всю таблицу целиком читает ночной показ снов. */
    var onGetAll: (() -> List<Sticker>)? = null

    /**
     * Ответ на recordsOf(speaker, source) — записи одной персоны, которые
     * горячий путь читает вместо всей базы: портрет и имя на экране, поправка
     * о себе при сохранении (HourglassMemory.correctOwn). Подделка, как и
     * всюду, не воспроизводит SQL: предикат WHERE (говорящий, очередь
     * проверки, отвергнутые) — свойство базы, и тест кладёт в ответ ровно
     * то, что должен вернуть запрос. Проверять здесь сам запрос — тестом с
     * базой в памяти, как и у searchAnyCase.
     */
    var onRecordsOf: ((speaker: String?, source: String?) -> List<Sticker>)? = null

    /** Ответ на getById(id) — записи сна по номеру читает подхват. */
    var onGetById: ((id: Long) -> Sticker?)? = null

    /** Ответ на countInLayer(layer) — число записей в красном печатает прибор круга. */
    var onCountInLayer: ((layer: String) -> Int)? = null

    /** Ответ на getExpired(now) — путь чтения зовёт его первым, через migrateExpired. */
    var onGetExpired: ((now: Long) -> List<Sticker>)? = null

    /** Ответ на insert(sticker) — id, который база якобы присвоила. */
    var onInsert: ((sticker: Sticker) -> Long)? = null

    /**
     * Ответ на getByTagInLayers(tag, layers) — горячий пул, с которым сверяется
     * новая запись. Лямбде разрешено бросить исключение: так выражается сбой базы
     * на этом месте, и это единственный способ проверить, куда ошибётся сохранение,
     * когда сравнение не состоится.
     */
    var onGetByTagInLayers: ((tag: String, layers: List<String>) -> List<Sticker>)? = null

    /**
     * Ответ на setReviewPending(id) — поднятие бита у записи, уже лежащей в
     * базе. Лямбде разрешено бросить исключение по той же причине, что и у
     * горячего пула: иначе нечем выразить сбой запроса, а именно на нём
     * проверяется, куда ошибётся скрытие.
     *
     * Лямбда ничего не возвращает: настоящий запрос тоже не возвращает
     * ничего, и подделка не должна уметь больше подделываемого.
     */
    var onSetReviewPending: ((id: Long) -> Unit)? = null

    /**
     * Ответ на identityWall(limit) — принятые строки о себе. Путь ответа
     * читает их для правила подсказки (promptedStems), когда есть кому
     * засчитать касание.
     */
    var onIdentityWall: ((limit: Int) -> List<String>)? = null

    // --- Что записалось (читает тест) ---

    data class SearchCall(
        val query: String,
        val queryCapitalized: String,
        val limit: Int,
        val layers: List<String>,
        /** Исключённые тексты; у карантинного поиска их нет — пусто. */
        val excluded: List<String> = emptyList(),
    )
    data class RankedCall(val layers: List<String>, val limit: Int)
    data class LayerUpdate(val id: Long, val layer: String, val expiryTime: Long?)

    /** Обращения к searchAnyCase по порядку — по ним и читается лестница. */
    val searchCalls = mutableListOf<SearchCall>()

    /**
     * Обращения к searchHiddenAnyCase. Отдельный список, а не общий с
     * searchCalls: слитые в один, они не дали бы проверить главное — что
     * скрытое спрашивается на ТЕХ ЖЕ ступенях, что и видимое, и что счётчик
     * скрытых не двигает спуск по лестнице.
     */
    val hiddenSearchCalls = mutableListOf<SearchCall>()
    val rankedCalls = mutableListOf<RankedCall>()
    val layerUpdates = mutableListOf<LayerUpdate>()
    val touchedAccess = mutableListOf<Long>()
    val touchedUserMatch = mutableListOf<Long>()
    val touchedUserMatchUnprompted = mutableListOf<Long>()

    /**
     * Записи, которым поднимали бит, в порядке обращения. Порядок и число
     * значимы: скрытие нескольких противников идёт по одной, и тест обязан
     * видеть, что обошли всех, а не первого.
     */
    val reviewPendingSet = mutableListOf<Long>()

    /** Отвергнутые: номер, момент и путь, в порядке вызова. */
    val rejected = mutableListOf<Triple<Long, Long, String>>()

    /**
     * Сколько записей «изменил» запрос отвержения. По умолчанию одну; ноль
     * изображает запись, которой нет или которая уже отвергнута.
     */
    var rejectChanges: Int = 1

    /**
     * Записи, дошедшие до вставки, в порядке обращения. Хранятся ссылками, а не
     * копиями: путь сохранения правит переданный объект перед вставкой, и тесту
     * нужен именно тот вид, в каком запись ушла в базу.
     */
    val inserted = mutableListOf<Sticker>()

    /** Только запрошенные строчные префиксы, в порядке обращения. */
    val searchedPrefixes: List<String> get() = searchCalls.map { it.query }

    // --- Подготовленные методы ---

    override suspend fun searchAnyCase(
        query: String,
        queryCapitalized: String,
        limit: Int,
        layers: List<String>,
        excluded: List<String>
    ): List<Sticker> {
        searchCalls += SearchCall(query, queryCapitalized, limit, layers, excluded)
        val answer = onSearchAnyCase ?: unprepared("searchAnyCase")
        return answer(query, queryCapitalized, limit, layers).filter { it.content !in excluded }
    }

    override suspend fun countContaining(query: String, queryCapitalized: String, layers: List<String>): Int =
        (onCountContaining ?: unprepared("countContaining"))(query, layers)

    override suspend fun countInLayers(layers: List<String>): Int =
        (onCountInLayers ?: unprepared("countInLayers"))(layers)

    override suspend fun searchHiddenAnyCase(
        query: String,
        queryCapitalized: String,
        limit: Int,
        layers: List<String>
    ): List<HiddenRow> {
        hiddenSearchCalls += SearchCall(query, queryCapitalized, limit, layers)
        val answer = onSearchHiddenAnyCase ?: unprepared("searchHiddenAnyCase")
        return answer(query, queryCapitalized, limit, layers)
    }

    override suspend fun getRanked(layers: List<String>, limit: Int): List<Sticker> {
        rankedCalls += RankedCall(layers, limit)
        val answer = onGetRanked ?: unprepared("getRanked")
        return answer(layers, limit)
    }

    override suspend fun getExpired(now: Long): List<Sticker> {
        val answer = onGetExpired ?: unprepared("getExpired")
        return answer(now)
    }

    override suspend fun updateLayer(id: Long, layer: String, expiryTime: Long?) {
        layerUpdates += LayerUpdate(id, layer, expiryTime)
    }

    override suspend fun touchAccess(id: Long, now: Long) {
        touchedAccess += id
    }

    override suspend fun touchUserMatch(id: Long) {
        touchedUserMatch += id
    }

    override suspend fun touchUserMatchUnprompted(id: Long) {
        touchedUserMatchUnprompted += id
    }

    override suspend fun insert(sticker: Sticker): Long {
        inserted += sticker
        val answer = onInsert ?: unprepared("insert")
        return answer(sticker)
    }

    // Новый абстрактный член StickerDao (L0). Подделка не пишет в базу: ей нужен
    // сам доменный объект (inserted выше), а не строка. Этот метод не вызывается
    // никогда — insert здесь переопределён и перехватывает обращение целиком.
    override suspend fun insertRow(row: StickerRow): Long { /* no-op: строка подделке не нужна */ return 0L }

    override suspend fun getByTagInLayers(tag: String, layers: List<String>): List<Sticker> {
        val answer = onGetByTagInLayers ?: unprepared("getByTagInLayers")
        return answer(tag, layers)
    }

    override suspend fun setReviewPending(id: Long) {
        // Обращение записывается ДО ответа лямбды: запрос состоялся, даже если
        // она бросит. Иначе упавший вызов выглядел бы как несостоявшийся.
        reviewPendingSet += id
        val answer = onSetReviewPending ?: unprepared("setReviewPending")
        answer(id)
    }

    // --- Неподготовленные: падают с именем метода ---

    override suspend fun getAll(): List<Sticker> =
        onGetAll?.invoke() ?: unprepared("getAll")

    override suspend fun getById(id: Long): Sticker? {
        val answer = onGetById ?: unprepared("getById")
        return answer(id)
    }
    override suspend fun getRecent(limit: Int): List<Sticker> = unprepared("getRecent")
    override suspend fun forDreamStudy(limit: Int, chars: Int, anchors: List<Long>): List<Sticker> =
        unprepared("forDreamStudy")
    override suspend fun search(query: String, limit: Int): List<Sticker> = unprepared("search")
    override suspend fun getPendingReview(): List<Sticker> = unprepared("getPendingReview")
    override suspend fun clearReviewPending(id: Long) = unprepared("clearReviewPending")
    override suspend fun clearAllReviewPending(): Int = unprepared("clearAllReviewPending")
    override suspend fun reject(id: Long, at: Long, via: String): Int {
        rejected += Triple(id, at, via)
        return rejectChanges
    }
    override suspend fun getRejected(): List<Sticker> = unprepared("getRejected")
    override suspend fun countRejected(): Int = unprepared("countRejected")
    override suspend fun update(sticker: Sticker) = unprepared("update")

    override suspend fun count(): Int = unprepared("count")
    override suspend fun countExpired(now: Long): Int = unprepared("countExpired")
    override suspend fun countInLayer(layer: String): Int {
        val answer = onCountInLayer ?: unprepared("countInLayer")
        return answer(layer)
    }
    override suspend fun countPendingReview(): Int = unprepared("countPendingReview")
    override suspend fun oldestExpiredAt(now: Long): Long? = unprepared("oldestExpiredAt")
    override suspend fun nextExpiryAt(now: Long): Long? = unprepared("nextExpiryAt")
    override suspend fun countWithoutExpiry(): Int = unprepared("countWithoutExpiry")
    override suspend fun sumUserMatches(): Int = unprepared("sumUserMatches")
    override suspend fun countWithUserMatches(): Int = unprepared("countWithUserMatches")
    override suspend fun maxUserMatches(): Int = unprepared("maxUserMatches")
    override suspend fun sumUnpromptedUserMatches(): Int = unprepared("sumUnpromptedUserMatches")
    override suspend fun maxUnpromptedUserMatches(): Int = unprepared("maxUnpromptedUserMatches")
    override suspend fun unpromptedTouches(): List<UnpromptedTouch> = unprepared("unpromptedTouches")
    override suspend fun identityWall(limit: Int): List<String> {
        val answer = onIdentityWall ?: unprepared("identityWall")
        return answer(limit)
    }
    override suspend fun countAcceptedIdentity(): Int = unprepared("countAcceptedIdentity")
    override suspend fun pendingIdentity(): Sticker? = unprepared("pendingIdentity")
    override suspend fun settledIdentityBasedOn(baseId: Long): List<Sticker> =
        unprepared("settledIdentityBasedOn")
    override suspend fun saidBy(speaker: String, limit: Int): List<Sticker> = unprepared("saidBy")
    override suspend fun saidIn(chat: String, limit: Int): List<Sticker> = unprepared("saidIn")
    // Горячий путь (портрет/имя на экране, поправка о себе) читает записи
    // одного говорящего. Неподготовлен без заготовки — как saidBy: сбой
    // чтения поправка глотает, и тесты сохранения идут мимо.
    override suspend fun recordsOf(speaker: String?, source: String?): List<Sticker> {
        val answer = onRecordsOf ?: unprepared("recordsOf")
        return answer(speaker, source)
    }
    override suspend fun passportWall(): List<String> = unprepared("passportWall")
    override suspend fun passportAll(): List<Sticker> = unprepared("passportAll")
    override suspend fun acceptPendingPassport(): Int = unprepared("acceptPendingPassport")

    override suspend fun reassignProvenanceByPrefix(
        contentPrefix: String,
        oldSource: String,
        newSource: String,
        newConfidence: String
    ): Int = unprepared("reassignProvenanceByPrefix")

    private fun unprepared(name: String): Nothing = throw IllegalStateException(
        "FakeStickerDao: проверяемый код позвал $name(), а тест этого не готовил. " +
            "Либо путь чтения изменился и теперь трогает больше, чем считалось, " +
            "либо тесту не хватает настройки. Разбираться надо с обоими вариантами, " +
            "а не подставлять сюда пустой ответ."
    )
}
