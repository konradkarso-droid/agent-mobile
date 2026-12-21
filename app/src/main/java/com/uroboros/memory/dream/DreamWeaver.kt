package com.uroboros.memory.dream

import com.uroboros.memory.Layer
import com.uroboros.memory.MIN_WORD_LENGTH
import com.uroboros.memory.RiskTrigger
import com.uroboros.memory.STOP_WORDS
import com.uroboros.memory.SourceKind
import com.uroboros.memory.Sticker
import com.uroboros.util.TextFold

/**
 * Дешёвый сон: какие записи этой ночью свяжутся между собой.
 *
 * Чистая арифметика над записями (для сюжетов — ещё словарь начальных форм,
 * см. [DreamPlot]), без модели, без базы и без часов — поэтому
 * проверяется обычным тестом, а стоит миллисекунды. Сон ничего не меняет в
 * записях: его выход — список связей, которые кладутся рядом (см. [Dream]).
 *
 * ИЗ ЧЕГО СНИТСЯ. Два признака, и оба про то, чего поиск по вопросу не видит:
 *  - [Kind.BRIDGE] — у двух записей нет ни одного общего слова, но есть третья,
 *    с которой общие слова есть у обеих. «Алеет солнце на закате» и «Меркурий
 *    светит красным на восходе» сходятся через «Меркурий светит белым на
 *    закате». Цепочка хранится из трёх номеров: край, мост, край;
 *    Мостом может быть только короткая запись, см. [MAX_BRIDGE_WORDS];
 *  - [Kind.TIME] — записи сделаны в пределах [TIME_WINDOW_MS] друг от друга и
 *    общих слов не имеют. Время связывает соседей по разговору, а не по смыслу,
 *    и именно поэтому это сон, а не вывод.
 * Записи с общими словами между собой не снятся: их и так сводит поиск.
 *
 * СЛОИ. Снятся записи всех слоёв, холодные и архивные тоже: ассоциация со
 * старым — ровно то, чего поиск по вопросу не даёт. Сон слоя не меняет и
 * никого не греет — ни сейчас, ни когда его вспомнят: воспоминание о сне не
 * делает приснившееся нынешним. Сколько холодного и архивного попало в сон,
 * сосчитано в [Night]; доли по слоям не назначены, пока эти числа не покажут,
 * что холодное вытесняет горячее. Слой читается как есть, поэтому перед сном
 * звать остывание — забота вызывающего.
 *
 * СЮЖЕТЫ ([Kind.PLOT]) — до [MAX_PLOT_RECORDS] записей, собравшихся вокруг
 * записи-центра одной темой; как собираются и чего не умеют — у [DreamPlot].
 * Признаки простых снов сюжету не нужны: записи сюжета как раз делят слово —
 * тему. Сюжет, у которого больше половины записей уже есть в другом сюжете
 * ночи, не строится: соседние центры дают почти одно и то же, и первым
 * остаётся сюжет с более новым центром.
 *
 * МЕСТА. Простой сон — ассоциация к ответу (DreamRecall), сюжет — то, что можно
 * рассказать; у них разная работа, и места под потолком у них раздельные:
 * сюжетам — до [PLOT_PLACES], простым — остальные. Простых связей в живой
 * памяти всегда больше потолка, и общие места они занимали целиком, до
 * сюжетов не доходило ни одной ночи.
 *
 * КТО НЕ СНИТСЯ, и почему каждый:
 *  - запись на проверке — сон обходил бы карантин;
 *  - запись из одних вопросов — вопрос ничего не утверждает, и тем же
 *    признаком его снимает судья (RiskTrigger.isOnlyQuestions);
 *  - запись из одних просьб — по той же причине (RiskTrigger.isOnlyRequests).
 *    Короткая просьба к тому же идеальный мост: «Расскажи про правило»
 *    связывала всё со всем. Считаются отдельно от вопросов;
 *  - запись из одного обычая («Доброй тебе ночи.», «Понял, спасибо.»,
 *    RiskTrigger.isOnlySocial) — ничего не утверждает, а сон связывал такие
 *    записи друг с другом, и ассоциация потом приносила «спасибо» к ответу.
 *    Считаются отдельно;
 *  - отчёт агента о своей работе. В отчётах куски кода и десятки слов, и через
 *    них как через мост связывается всё со всем: на живой памяти это дало сотни
 *    снов за ночь вместо единиц.
 *
 * ЧЕГО НЕ УМЕЕТ:
 *  - слова сравниваются по первым [WORD_PREFIX] буквам. Это грубо: «станок» и
 *    «станция» сойдутся. Для сна это приемлемо — сон и не обязан быть точным;
 *  - варианты одного сна не схлопываются: «закат — Меркурий на восходе» и
 *    «закат — Меркурий у полудня» — два сна, хотя по смыслу один;
 *  - потолок [MAX_DREAMS_PER_NIGHT]: когда снов больше мест, места делятся
 *    так — внутри сюжетов и внутри простых отдельно: сначала сны, которых не
 *    было последние [FRESH_NIGHTS] ночей, затем повторы, внутри каждой
 *    очереди — между записями поровну, и первой та запись, что не снилась
 *    дольше всех (см. [fairShare]). Что потолок сработал, сказано в
 *    [Night.ceilingHit], сколько вошло повторов — в [Night.repeats];
 *  - сюжеты без словаря начальных форм не плетутся вовсе ([Night.plotCenters]);
 *  - мосты ищутся перебором пар с пересечением соседей: при тысячах записей это
 *    уже заметная работа, при сотнях — нет.
 */
object DreamWeaver {

    enum class Kind { BRIDGE, TIME, PLOT }

    /**
     * Один сон: номера записей в порядке цепочки и чем он приснился. [core] —
     * ядро сюжета (DreamPlot.Plot.core); у простых снов null. В базе не
     * хранится: оно для отчёта ночи.
     */
    data class Woven(val recordIds: List<Long>, val kind: Kind, val core: String? = null)

    /**
     * Итог ночи вместе с тем, кого сон не видел.
     *
     * Числа пропущенных нужны на экране: ноль снов при сотне записей, из которых
     * девяносто — вопросы, и ноль снов, потому что проход сломан, должны
     * выглядеть по-разному.
     */
    data class Night(
        val dreams: List<Woven>,
        /** Сколько записей участвовало. */
        val dreamers: Int,
        val skippedHidden: Int,
        val skippedQuestions: Int,
        val skippedRequests: Int,
        /** Записи из одного обычая (RiskTrigger.isOnlySocial). */
        val skippedSocial: Int = 0,
        val skippedAgentReports: Int,
        /** Из участвовавших — сколько в холодном слое (BLUE) и в архиве (PURPLE). */
        val dreamersCold: Int,
        val dreamersArchive: Int,
        /**
         * Сны по самому холодному звену: сон с архивной записью считается
         * архивным, иначе с холодной — холодным. Горячие — остальные. Считаются
         * сны, вошедшие в ночь, то есть после потолка.
         */
        val coldDreams: Int,
        val archiveDreams: Int,
        /** Потолок снов за ночь сработал — часть снов (простых или сюжетов) не вошла. */
        val ceilingHit: Boolean,
        /**
         * Сколько вошедших в ночь снов уже снилось в ночи, переданные в
         * [weave] как недавние. При сработавшем потолке это повторы, которым
         * не хватило свежих снов на все места.
         */
        val repeats: Int = 0,
        /**
         * Сколько записей нашли ядро сюжета (DreamPlot.Result.centers); null —
         * сюжеты не плелись: слов-тем не подали (нет словаря). Ноль сюжетов при
         * нуле и при null — разные поломки, и отчёт ночи их различает.
         */
        val plotCenters: Int? = null,
    )

    /**
     * @param recent цепочки снов последних [FRESH_NIGHTS] ночей перед этой
     *        (см. [chainsOf]); пустое — ночей не было, и все сны свежие. Влияет
     *        только на то, какие сны займут места под потолком, — какие сны
     *        вообще сплетутся, решают записи.
     * @param lastDreamt когда какая запись снилась в последний раз (см.
     *        [lastDreamtOf]); пустое — очереди между ночами нет. Влияет на
     *        то же, что [recent], и только на это.
     * @param plotWords слова-темы для сюжетов ([DreamPlot.Words]); null —
     *        сюжеты не плетутся, это видно в [Night.plotCenters]. Значения по
     *        умолчанию нет намеренно: путь, забывший словарь, молча остался бы
     *        без сюжетов.
     */
    fun weave(
        records: List<Sticker>,
        recent: Set<List<Long>> = emptySet(),
        lastDreamt: Map<Long, Long> = emptyMap(),
        plotWords: DreamPlot.Words?,
    ): Night {
        var hidden = 0
        var questions = 0
        var requests = 0
        var social = 0
        var reports = 0
        val dreamers = mutableListOf<Sticker>()
        for (record in records.sortedBy { it.id }) {
            when {
                record.reviewPending -> hidden++
                RiskTrigger.isOnlyQuestions(record.content) -> questions++
                RiskTrigger.isOnlyRequests(record.content) -> requests++
                RiskTrigger.isOnlySocial(record.content) -> social++
                record.source == SourceKind.AGENT_INFERRED.name -> reports++
                else -> dreamers += record
            }
        }

        val words = dreamers.associate { it.id to wordsOf(it.content) }
        val byId = dreamers.associateBy { it.id }
        // Кто с кем делит хоть одно слово. Через это считаются и отказ «общие
        // слова есть — не сон», и мосты.
        val sharing = HashMap<Long, MutableSet<Long>>()
        val byWord = HashMap<String, MutableList<Long>>()
        for (record in dreamers) {
            for (word in words.getValue(record.id)) byWord.getOrPut(word) { mutableListOf() } += record.id
        }
        for (ids in byWord.values) {
            for (a in ids) for (b in ids) if (a != b) sharing.getOrPut(a) { HashSet() } += b
        }
        fun share(a: Long, b: Long) = sharing[a]?.contains(b) == true

        val dreams = mutableListOf<Woven>()

        val ids = dreamers.map { it.id }
        for (i in ids.indices) {
            for (k in i + 1 until ids.size) {
                val a = ids[i]
                val b = ids[k]
                if (share(a, b)) continue
                val bridge = (sharing[a] ?: emptySet<Long>())
                    .intersect(sharing[b] ?: emptySet())
                    .filter { words.getValue(it).size <= MAX_BRIDGE_WORDS }
                    .minOrNull()
                if (bridge != null) dreams += Woven(listOf(a, bridge, b), Kind.BRIDGE)
                val gap = kotlin.math.abs(byId.getValue(a).createdAt - byId.getValue(b).createdAt)
                if (gap <= TIME_WINDOW_MS) dreams += Woven(listOf(a, b), Kind.TIME)
            }
        }

        val woven = plotWords?.let { DreamPlot.weave(dreamers, it) }
        val plots = withoutNearDuplicates(woven?.plots.orEmpty())
        val keptPlots = fairShare(plots, PLOT_PLACES, recent, lastDreamt)
        val simplePlaces = MAX_DREAMS_PER_NIGHT - keptPlots.size
        val ceilingHit = dreams.size > simplePlaces || plots.size > keptPlots.size
        val kept = fairShare(dreams, simplePlaces, recent, lastDreamt) + keptPlots
        fun layerOf(id: Long) = byId.getValue(id).layer
        val archiveDreams = kept.count { d -> d.recordIds.any { layerOf(it) == Layer.PURPLE.name } }
        val coldDreams = kept.count { d ->
            d.recordIds.none { layerOf(it) == Layer.PURPLE.name } &&
                d.recordIds.any { layerOf(it) == Layer.BLUE.name }
        }
        return Night(
            dreams = kept,
            dreamers = dreamers.size,
            skippedHidden = hidden,
            skippedQuestions = questions,
            skippedRequests = requests,
            skippedSocial = social,
            skippedAgentReports = reports,
            dreamersCold = dreamers.count { it.layer == Layer.BLUE.name },
            dreamersArchive = dreamers.count { it.layer == Layer.PURPLE.name },
            coldDreams = coldDreams,
            archiveDreams = archiveDreams,
            ceilingHit = ceilingHit,
            repeats = kept.count { it.recordIds in recent },
            plotCenters = woven?.centers,
        )
    }

    /**
     * Сюжеты без почти-дублей (описание объекта, «СЮЖЕТЫ»): [plots] — от более
     * новых центров к старым, как их отдаёт DreamPlot.weave.
     */
    private fun withoutNearDuplicates(plots: List<DreamPlot.Plot>): List<Woven> {
        val taken = mutableListOf<Set<Long>>()
        val out = mutableListOf<Woven>()
        for (plot in plots) {
            val set = plot.recordIds.toSet()
            if (taken.any { (it intersect set).size * 2 > set.size }) continue
            taken += set
            out += Woven(plot.recordIds, Kind.PLOT, plot.core)
        }
        return out
    }

    /**
     * Цепочки снов, которые сплела сама ночь, из строк базы. Сны реки сюда не
     * входят: их плетёт не ночь, а вспомненные сны прошлой (см. [DreamRiver]),
     * и ни сравнивать с плетением, ни считать его повторами их нельзя.
     *
     * Сны сравниваются цепочками номеров, а не строкой из базы: так формат
     * хранения ([Dream.recordIds]) может меняться, не ломая сравнение. Одна
     * цепочка — один сон, как и в ключе таблицы снов.
     */
    fun chainsOf(rows: List<Dream>): Set<List<Long>> =
        rows.filter { it.kind != DreamRiver.KIND }.map { it.ids() }.toSet()

    /**
     * Когда какая запись снилась в последний раз — начало той ночи, мс, из
     * строк базы [rows] (сны [QUEUE_NIGHTS] ночей перед плетением). Записи,
     * которой в них нет, нет и здесь: для очереди она «не снилась». Сны реки
     * не считаются по той же причине, что в [chainsOf].
     */
    fun lastDreamtOf(rows: List<Dream>): Map<Long, Long> {
        val out = HashMap<Long, Long>()
        for (row in rows) {
            if (row.kind == DreamRiver.KIND) continue
            for (id in row.ids()) if ((out[id] ?: Long.MIN_VALUE) < row.nightAt) out[id] = row.nightAt
        }
        return out
    }

    /**
     * Строка о сюжетах ночи. Пишется всегда, и ноль тоже: «сюжетов нет» должно
     * отличаться от «строки нет». [lengths] — длины вошедших сюжетов; [cores] —
     * их ядра (есть только у отчёта ночи: в базе ядро не хранится); [why] —
     * почему сюжетов ноль ([plotsWhy]).
     */
    fun plotsLine(lengths: List<Int>, cores: List<String> = emptyList(), why: String? = null): String = when {
        lengths.isEmpty() -> "Сюжетов: ни одного" + (why?.let { " — $it" } ?: "")
        else -> buildString {
            append("Сюжетов: ").append(lengths.size)
            if (lengths.min() == lengths.max()) append(", длиной ").append(lengths.min()).append(" записей")
            else append(", длиной от ").append(lengths.min()).append(" до ").append(lengths.max()).append(" записей")
            if (cores.isNotEmpty()) append("; ядра: ").append(cores.joinToString(", ") { "«$it»" })
        }
    }

    /**
     * Почему у ночи [night] нет сюжетов; null — сюжеты есть. Две поломки
     * различаются: словаря не было — сюжеты и не плелись; словарь был — ни
     * одна запись не собрала ядра (DreamPlot, «КАК СОБИРАЕТСЯ»).
     */
    fun plotsWhy(night: Night): String? = when {
        night.dreams.any { it.kind == Kind.PLOT } -> null
        night.plotCenters == null -> "словарь начальных форм не загружен, без него у записей нет слов-тем"
        else -> "ни у одной записи из ${night.dreamers} нет ядра"
    }

    /** Строка о сработавшем потолке; одна на ночной отчёт и экран «Сны». */
    const val CEILING_LINE = "Потолок снов сработал — часть снов не вошла."

    /**
     * Строка о повторах для итога ночи и экрана снов: сколько снов ночи
     * снилось и в [FRESH_NIGHTS] ночи до неё. Нужна при сработавшем потолке —
     * тогда видно, хватило ли свежих снов на все места или ночь добрала
     * повторами. Без потолка вошли все сны, и строка ничего не говорит о
     * выборе. Ночь, сплетённая раньше, чем появилась очередь свежих, тоже
     * получает честное число: оно о том, что снилось, а не о том, как
     * выбиралось.
     */
    fun repeatsLine(dreams: Int, repeats: Int): String =
        "Повторов прошлых $FRESH_NIGHTS ночей: $repeats из $dreams."

    /**
     * Строка экрана снов об очереди записей ([fairShare], «ОЧЕРЕДЬ МЕЖДУ
     * НОЧАМИ»): сколько записей снилось за [QUEUE_NIGHTS] последних ночей из
     * [dreamers], участвовавших в последней. Числа сходятся — круг пройден;
     * [dreamt] не растёт от ночи к ночи — очередь стоит.
     */
    fun queueLine(dreamt: Int, dreamers: Int): String =
        "Очередь записей: за последние $QUEUE_NIGHTS ночей снились $dreamt из $dreamers участвующих."

    /**
     * Какие [limit] снов из [dreams] оставить, когда все не помещаются.
     *
     * ПОРОВНУ, А НЕ ПО СТАРШИНСТВУ. Пары записей перебираются по номерам, и сны
     * копятся в том же порядке: сначала все пары самой старой записи, потом
     * следующей. Отрезать хвост значило бы отдать все места нескольким старым
     * записям. На живой памяти так и было: одна старая запись стояла краем в
     * каждом показанном сне, а почти половина записей не приснилась ни разу.
     *
     * Правило: следующим берётся сон, в котором есть запись, снившаяся реже
     * всех (меньшее число её снов среди уже взятых), а при равенстве — сон,
     * самая частая запись которого снилась реже. Так запись без снов получает
     * место раньше, чем кто-то получит лишний, и одна запись не собирает все
     * места, даже будучи краем каждой пары. При полном равенстве — прежний
     * порядок, то есть «проще — раньше», и одна и та же память даёт одну и ту
     * же ночь. Взятые сны возвращаются в прежнем порядке.
     *
     * ОЧЕРЕДЬ МЕЖДУ НОЧАМИ ([lastDreamt]). «Поровну» выше считает только эту
     * ночь, а мест в ней меньше, чем записей: в начале ночи у всех записей
     * снов ноль, равенство решал прежний порядок — от старых записей к новым,
     * — и каждую ночь места брали одни и те же старые записи. Свежесть снов
     * этого не лечит: у старой записи хватает пар, которые ещё не снились.
     * На живой памяти из последней десятой части записей снилась одна из
     * шестнадцати, из записей собеседника в телеграме — ни одна. Поэтому
     * среди снов с тем же наименьшим счётом первым берётся тот, чья запись с
     * этим счётом не снилась дольше всех; не снившаяся ни разу — раньше
     * любой снившейся. Так записи проходят ночи по кругу, а новой записи
     * ждать не дольше, чем остальным не снившимся.
     *
     * СВЕЖИЕ — РАНЬШЕ. Сон из [recent] (снился в последние [FRESH_NIGHTS]
     * ночей) берётся только тогда, когда свежих не осталось: правило «поровну»
     * действует внутри каждой из двух очередей, и счёт снов каждой записи у
     * них общий. Без этого одна и та же память давала одну и ту же ночь, и
     * потолок из ночи в ночь уходил на одни и те же наборы, а остальные связи
     * не снились никогда. Повторы не выкидываются, а встают в остаток: по снам
     * последней ночи работает ассоциация в разговоре ([DreamRecall],
     * [DreamDoor]), и ночь из одних новых снов отняла бы у неё то, что
     * владелец вчера подхватил.
     *
     * ЧЕГО НЕ УМЕЕТ:
     *  - очередь помнит [QUEUE_NIGHTS] ночей: запись, снившаяся раньше, для
     *    неё «не снилась» и встаёт вровень с новой. Пока круг короче этого
     *    срока, разницы нет;
     *  - очередь — про записи, а не про пары: какая из многих пар записи
     *    приснится, решают свежесть и прежний порядок;
     *  - считает все звенья цепочки одинаково, мост тоже. Короткая запись,
     *    которая одна сводит многие пары, остаётся мостом во многих снах, если
     *    каждый из них приносит запись, которой ещё не снилось: это уже не
     *    очередь, а выбор моста, и решается он не здесь;
     *  - делит места только между уже сплетёнными снами. Какие записи вообще
     *    связаны, решают признаки выше; запись без единой связи не приснится
     *    и здесь;
     *  - свежесть — по цепочке целиком: сон «A — B», приснившийся через другой
     *    мост, для очереди уже другой сон, хотя края у него те же.
     */
    internal fun fairShare(
        dreams: List<Woven>,
        limit: Int,
        recent: Set<List<Long>> = emptySet(),
        lastDreamt: Map<Long, Long> = emptyMap(),
    ): List<Woven> {
        if (dreams.size <= limit) return dreams
        val uses = HashMap<Long, Int>()
        val taken = BooleanArray(dreams.size)
        val stale = BooleanArray(dreams.size) { dreams[it].recordIds in recent }
        repeat(limit) {
            var best = -1
            var bestStale = true
            var bestLeast = Int.MAX_VALUE
            var bestWaited = Long.MAX_VALUE
            var bestMost = Int.MAX_VALUE
            for (i in dreams.indices) {
                if (taken[i]) continue
                var least = Int.MAX_VALUE
                var most = 0
                // Когда снилась та из записей с наименьшим счётом, что ждёт дольше всех.
                var waited = Long.MAX_VALUE
                for (id in dreams[i].recordIds) {
                    val n = uses[id] ?: 0
                    val at = lastDreamt[id] ?: Long.MIN_VALUE
                    if (n < least) {
                        least = n
                        waited = at
                    } else if (n == least && at < waited) waited = at
                    if (n > most) most = n
                }
                val better = when {
                    best == -1 -> true
                    stale[i] != bestStale -> !stale[i]
                    least != bestLeast -> least < bestLeast
                    waited != bestWaited -> waited < bestWaited
                    else -> most < bestMost
                }
                if (better) {
                    best = i
                    bestStale = stale[i]
                    bestLeast = least
                    bestWaited = waited
                    bestMost = most
                }
            }
            taken[best] = true
            for (id in dreams[best].recordIds.distinct()) uses[id] = (uses[id] ?: 0) + 1
        }
        return dreams.filterIndexed { i, _ -> taken[i] }
    }

    /**
     * Значимые слова записи — тем же правилом, что у поиска (MIN_WORD_LENGTH,
     * STOP_WORDS), и укороченные до [WORD_PREFIX] букв вместо разбора окончаний.
     */
    internal fun wordsOf(text: String): Set<String> =
        wordForms(text).mapTo(linkedSetOf()) { it.take(WORD_PREFIX) }

    /** Для отчёта нужны целые слова, по которым совпали начала. */
    internal fun wordForms(text: String): List<String> =
        TextFold.fold(text)
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.length >= MIN_WORD_LENGTH && it !in STOP_WORDS }

    /**
     * Сколько первых букв слова сравнивается. Пять — та же ступень, что у
     * лестницы поиска (HourglassMemory.ladder): «рубанка» и «рубанок»,
     * «деревянная» и «деревянной» сходятся, а четыре буквы уже сводили бы
     * случайное. Перепроверяется утренним экраном: сны, связанные мусорным
     * словом, видны там сразу.
     */
    const val WORD_PREFIX = 5

    /**
     * Насколько близко по времени записи снятся вместе. Десять минут — один
     * заход разговора: на живой памяти так связались пачки фраз, набранных
     * подряд. Область — нынешний способ пользоваться агентом короткими
     * заходами; перепроверяется утренним экраном.
     */
    const val TIME_WINDOW_MS = 10 * 60 * 1000L

    /**
     * Сколько значимых слов может быть у записи, чтобы она служила мостом.
     *
     * Длинный текст делит хоть одно слово почти с любой записью, и через него
     * связывается всё со всем: одно подробное описание мастерской на живой
     * памяти стало мостом для трёх десятков снов из шестидесяти, вытеснив
     * остальные потолком. Короткая запись связывает двух других одной мыслью,
     * длинная — разными своими частями, и это уже не мост, а совпадение.
     *
     * Сама длинная запись при этом снится как обычно — концом цепочки и по
     * времени. Число — граница, а не подбор: обычная фраза памяти укладывается
     * в него с запасом. Перепроверяется утренним экраном: если мостом снова
     * становится одна запись на десятки снов, граница стоит не там.
     */
    const val MAX_BRIDGE_WORDS = 8

    /**
     * Самый длинный сюжет, в записях. Объявленная граница, не подбор: столько же
     * записей берётся к ответу (memory.DolmenCircle.RECORDS_CEILING) — меньше
     * сюжет не успевает стать историей, больше уже не держится вместе. К ответу
     * сюжет не идёт (DreamRecall берёт только простые сны), поэтому чужого
     * текста за одно место он не тащит.
     */
    const val MAX_PLOT_RECORDS = 10

    /**
     * Сколько мест из [MAX_DREAMS_PER_NIGHT] отдано сюжетам. Объявленное число,
     * не подобранное: треть — сюжеты на виду, а простых связей, которыми живёт
     * ассоциация в разговоре, остаётся вдвое больше. Неиспользованные сюжетами
     * места уходят простым. Перепроверяется экраном «Сны»: сюжетов там видно
     * число и длины.
     */
    const val PLOT_PLACES = 20

    /**
     * Потолок снов за ночь. Стартовое число, не вывод. Область — память в
     * десятки записей, где простых связей десятки и сюжетов того же порядка.
     * Сработал ли он — [Night.ceilingHit]; если срабатывает каждую ночь, число
     * пора пересмотреть. Как делятся места, когда снов больше, — [fairShare].
     */
    const val MAX_DREAMS_PER_NIGHT = 60

    /**
     * Сколько прошлых ночей сон считается недавним и уступает место под
     * потолком свежим (см. [fairShare]). Объявленное число, не подобранное.
     * Короче — ночи чередовали бы два-три одних и тех же набора; длиннее —
     * сон, подхваченный владельцем, надолго уходил бы из ночей. Перепроверяется
     * строкой повторов ([repeatsLine]): если при потолке повторов почти нет,
     * свежих хватает с запасом, если мест почти целиком — повторы, число
     * стоит не там или связей просто мало.
     */
    const val FRESH_NIGHTS = 3

    /**
     * Сколько прошлых ночей помнит очередь записей (см. [fairShare], «ОЧЕРЕДЬ
     * МЕЖДУ НОЧАМИ»). Объявленное число, не подобранное. Область: круг
     * короче этого срока — то есть участвующих записей меньше, чем успевает
     * присниться за столько ночей (за ночь снится около полутора сотен
     * записей при потолке [MAX_DREAMS_PER_NIGHT]). Перепроверяется строкой
     * [queueLine].
     */
    const val QUEUE_NIGHTS = 30
}
