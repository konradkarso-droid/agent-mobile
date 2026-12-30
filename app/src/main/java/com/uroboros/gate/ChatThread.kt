package com.uroboros.gate

import com.uroboros.llm.ConversationJournal
import com.uroboros.memory.nav.ChoiceTrace
import com.uroboros.memory.nav.ChoiceTrace.Support
import com.uroboros.memory.nav.Episodes
import com.uroboros.memory.nav.ForeignSpeech
import com.uroboros.memory.nav.LemmaDictionary
import com.uroboros.memory.nav.Prochnost
import com.uroboros.memory.nav.WindowMap
import com.uroboros.util.TextFold

/**
 * Нить разговора в чате телеграма — выжимка того, чего модель в окне
 * (ChatFeed.window) не видит: что ушло за начало окна и что в группе говорят не
 * агенту. Собирает её код из ленты чата, без модели. Чистая логика.
 *
 * ЗАЧЕМ. Окно чата — хвост ленты в пару тысяч знаков. Ушедшее за его начало для
 * модели не существует, общее группы (кольцо GENERAL) она не читает вовсе, и
 * агент теряет, с кем и о чём идёт разговор.
 *
 * НЕ ХРАНИТСЯ, А ПЕРЕСЧИТЫВАЕТСЯ из ленты чатов на каждом ходе. Лента лежит на
 * диске целиком, окно — лишь её хвост; поэтому нить переживает любой сдвиг
 * окна. Те же строки дают тот же текст слово в слово: голова нити не рвёт
 * совпадение начала запроса (ChatFeed, «СТРОКИ СИСТЕМЫ»), а отдельная копия
 * со временем разошлась бы с лентой. Лента стёрта — нити тоже нет, и это верно.
 *
 * ДВЕ ЧАСТИ — по тому, как часто меняются:
 *  - ГОЛОВА ([head]) — читаемые строки (к агенту, про агента, сомнительные и
 *    свои ответы) перед началом окна, в том же разговоре, что первая строка
 *    окна: кто писал, сколько раз отвечал агент, о чём. Зависит только от
 *    строк перед началом окна, поэтому меняется лишь со скачком окна;
 *  - ХВОСТ ([tail]) — общее группы после последнего ответа агента, а если он в
 *    этом разговоре не отвечал — с начала разговора: сколько, кто, о чём. Свой
 *    на каждом ходе.
 *
 * РАЗГОВОР — по правилу чата (ChatFeed.conversations: тишина дольше трёх
 * часов или установка сборки), то же, что режет окно: голова и окно говорят
 * об одном разговоре. Окно, начатое с разговора, головы не имеет — вместо неё
 * выжимка прошлого разговора ([previous]): кто, сколько ответов, слова, —
 * своей строкой «В прошлом разговоре…», чтобы прошлое не читалось нынешним.
 *
 * «О ЧЁМ» — слова-темы по правилу карты окна (WindowMap.topicWords:
 * существительные в начальных формах), только из слов людей: слова агента в
 * тему не идут по той же причине, что у карты. Вес — в скольких ходах слово
 * звучало. При равенстве у головы выше то, что прозвучало раньше: конец
 * ушедшего окно чаще продолжает само, а начало разговора не видно ничем,
 * кроме головы; у хвоста — то, что позже: фон — это сказанное только что. Ход у
 * головы — реплики людей между двумя ответами агента, у хвоста — каждая
 * строка (ответов агента там нет). Не по давности, как у карты: голова — о
 * том, что ушло из окна, и тема всего ушедшего важнее его последнего хода — по
 * давности тему, звучавшую весь разговор, вытеснили бы слова одного последнего
 * вопроса. Имена тех, кто пишет, и имена агента темой не считаются: «Вика,
 * поехали» — обращение, а не разговор о вике.
 * Модели слова подаются как слова («звучали чаще»), а не пересказом: это
 * догадка кода по словам, и так она и названа.
 *
 * В ПАМЯТЬ НЕ ИДЁТ. Нить — догадка кода, а не сведения: записью памяти она не
 * становится и судье не подаётся.
 *
 * ЧЕГО НЕ УМЕЕТ:
 *  - темы — по словам, не по смыслу: смены темы не видит, местоимение темы не несёт;
 *  - интонации нет: грубость, нажим, восклицание сюда не доходят;
 *  - общее группы есть, только если бот его получает: при включённой в
 *    @BotFather приватности в группе хвоста не бывает никогда;
 *  - голова видит не дальше [HEAD_READ] читаемых строк перед окном;
 *  - загрузился словарь между ходами — слова головы один раз станут другими.
 */
object ChatThread {

    /** Объявленные числа, не подобранные: сколько слов-тем и имён подавать модели. */
    const val HEAD_WORDS = 5
    const val TAIL_WORDS = 4
    const val VOICES = 3

    /** Сколько читаемых строк перед окном смотрит голова. Объявленное число, не подобранное. */
    const val HEAD_READ = 200

    /**
     * Настойчивость — сколько сообщений мне за окно времени от того, кто
     * пишет сейчас ([insistence]). Объявленные числа, не подобранные: строка
     * появляется от [INSIST_MIN] сообщений за [INSIST_WINDOW_MS].
     */
    const val INSIST_MIN = 3
    const val INSIST_WINDOW_MS = 10 * 60_000L

    /** Кто писал: первые [VOICES] имён по числу строк и сколько ещё имён осталось за ними. */
    data class Voices(val names: List<String>, val more: Int)

    /**
     * Голова: [since] — время первой строки этого разговора перед окном;
     * [agentAnswers] — сколько раз там отвечал агент; [words] — слова-темы.
     */
    data class Head(val since: Long, val voices: Voices, val agentAnswers: Int, val words: List<String>, val until: Long? = null)

    /**
     * Хвост: [lines] — строк общего; [sinceMine] — считано после ответа агента
     * (иначе — с начала разговора).
     */
    data class Tail(val lines: Int, val voices: Voices, val words: List<String>, val sinceMine: Boolean)

    /**
     * Голова нити. [before] — читаемые строки перед началом окна, по порядку;
     * [windowStartAt] — время первой строки окна. null — в этом разговоре
     * перед окном строк людей нет.
     */
    fun head(
        before: List<ChatFeed.Line>,
        windowStartAt: Long,
        dictionary: LemmaDictionary?,
        agentNames: List<String> = emptyList(),
        installedAt: Long? = null,
    ): Head? = summary(sameEpisode(before, windowStartAt, installedAt), dictionary, agentNames)

    /** Только обращения нынешнего автора из той же ветки до окна.
     * Границу эпизода считаем до отбора по автору, иначе разрыв появится посреди беседы. */
    internal fun conditions(
        before: List<ChatFeed.Line>, startAt: Long, sender: String?, installedAt: Long? = null,
    ): ConversationConditions {
        if (sender.isNullOrBlank()) return ConversationConditions()
        val words = sameEpisode(before, startAt, installedAt).filter {
            !it.isAgent && !it.isBot && it.modelReads && it.addressed && it.sender == sender
        }.map { it.text }
        return ConversationConditions.select(words)
    }

    /**
     * Выжимка прошлого разговора — последнего в [before] (читаемые строки
     * перед началом окна, по порядку), для окна, начатого с разговора
     * ([ChatFeed.Window.startsConversation]). null — строк людей там нет.
     */
    fun previous(before: List<ChatFeed.Line>, dictionary: LemmaDictionary?, agentNames: List<String> = emptyList(), installedAt: Long? = null): Head? {
        if (before.isEmpty()) return null
        val numbers = ChatFeed.conversations(before.map { it.at }, installedAt)
        val last = before.filterIndexed { i, _ -> numbers[i] == numbers.last() }
        return summary(last, dictionary, agentNames)?.copy(until = last.last().at)
    }

    private fun summary(episode: List<ChatFeed.Line>, dictionary: LemmaDictionary?, agentNames: List<String>): Head? {
        val people = episode.filter { !it.isAgent }
        if (people.isEmpty()) return null
        val turns = ArrayList<String>()
        val turn = StringBuilder()
        for (line in episode) {
            if (line.isAgent) {
                if (turn.isNotEmpty()) turns += turn.toString()
                turn.setLength(0)
            } else {
                if (turn.isNotEmpty()) turn.append('\n')
                turn.append(line.text)
            }
        }
        if (turn.isNotEmpty()) turns += turn.toString()
        val words = words(turns, notTopics(people, agentNames), dictionary, HEAD_WORDS, laterFirst = false)
        return Head(episode.first().at, voices(people), episode.count { it.isAgent }, words)
    }

    /**
     * Хвост нити. [lines] — строки ленты чата до текущей включительно, по
     * порядку, всех колец. null — общего в этом разговоре после последнего
     * ответа агента нет.
     */
    fun tail(lines: List<ChatFeed.Line>, dictionary: LemmaDictionary?, agentNames: List<String> = emptyList(), installedAt: Long? = null): Tail? {
        if (lines.size < 2) return null
        val episode = sameEpisode(lines.dropLast(1), lines.last().at, installedAt)
        val lastMine = episode.indexOfLast { it.isAgent }
        val general = episode.drop(lastMine + 1).filter { !it.isAgent && !it.modelReads }
        if (general.isEmpty()) return null
        val words = words(general.map { it.text }, notTopics(general, agentNames), dictionary, TAIL_WORDS, laterFirst = true)
        return Tail(general.size, voices(general), words, sinceMine = lastMine >= 0)
    }

    /**
     * Сколько сообщений мне написал автор последней строки [lines] за
     * [INSIST_WINDOW_MS] до неё, считая её саму; null — меньше [INSIST_MIN].
     * Это счёт, а не приговор: навязчив ли человек, решает модель (llm.Silence).
     */
    fun insistence(lines: List<ChatFeed.Line>): String? {
        val current = lines.lastOrNull() ?: return null
        if (current.isAgent || current.sender.isEmpty()) return null
        val n = lines.count { !it.isAgent && it.modelReads && it.sender == current.sender && current.at - it.at in 0..INSIST_WINDOW_MS }
        if (n < INSIST_MIN) return null
        // Род по подписи не узнать, поэтому без глагола прошедшего времени.
        return "От «${current.displayed}» мне за ${INSIST_WINDOW_MS / 60_000} минут $n ${messages(n)}."
    }

    /** Голова словами модели, от первого лица. [clock] — время строки «ЧЧ:ММ». */
    fun headText(h: Head, clock: (Long) -> String): String {
        val answered = if (h.agentAnswers > 0) "; я ответил ${h.agentAnswers} ${times(h.agentAnswers)}" else ""
        return "Раньше в этом разговоре, выше реплик, что я вижу (с ${clock(h.since)}): писали ${names(h.voices)}$answered." +
            wordsClause(h.words)
    }

    /** Выжимка прошлого разговора ([previous]) словами модели. [day] — «4 ноября». */
    fun previousText(h: Head, clock: (Long) -> String, day: (Long) -> String): String {
        val answered = if (h.agentAnswers > 0) "; я ответил ${h.agentAnswers} ${times(h.agentAnswers)}" else ""
        val until = h.until ?: h.since
        return "В прошлом разговоре (${day(h.since)}, ${clock(h.since)}–${clock(until)}), его в ленте уже нет: писали ${names(h.voices)}$answered." +
            wordsClause(h.words)
    }

    /** Хвост словами модели, от первого лица. */
    fun tailText(t: Tail): String {
        val since = if (t.sinceMine) "после моего последнего ответа" else "в этом разговоре"
        return "В группе $since ещё ${t.lines} ${messages(t.lines)} не мне: писали ${names(t.voices)}." + wordsClause(t.words)
    }

    /**
     * Строка экрана врат: окно и что из нити ушло модели. [moved] — сдвинулось
     * ли начало окна с прошлого ответа в этом чате; null — прошлого ответа с
     * запуска службы не было. Печатается всегда: молчащая неотличима от сломанной.
     */
    fun meterLine(
        chatName: String,
        window: ChatFeed.Window,
        moved: Boolean?,
        head: Head?,
        tail: Tail?,
        dictionary: Boolean,
        clock: (Long) -> String,
        budgetChars: Int = ChatFeed.BUDGET_CHARS,
        previous: Head? = null,
    ): String {
        val place = when (moved) {
            null -> "встало"
            true -> "сдвинулось скачком"
            false -> "на месте"
        }
        val before = head?.let { "с ${clock(it.since)}, ${names(it.voices)}" + it.words.joinToString(", ").let { w -> if (w.isEmpty()) "" else "; $w" } }
            ?: previous?.let { "нет — окно с начала разговора; прошлый разговор ${clock(it.since)}–${clock(it.until ?: it.since)}, ${names(it.voices)}" + it.words.joinToString(", ").let { w -> if (w.isEmpty()) "" else "; $w" } }
            ?: "нет — в этом разговоре всё в окне"
        val conversation = window.opened?.let { o ->
            " · разговор с ${clock(o.at)} (" + (if (o.byBuild) "новая сборка" else "тишина ${o.silenceMs / 3_600_000} ч") + ")"
        } ?: ""
        val background = tail?.let { "${it.lines} не мне" + it.words.joinToString(", ").let { w -> if (w.isEmpty()) "" else "; $w" } } ?: "нет"
        val dict = if (dictionary) "" else " · словаря нет — слова как написаны"
        return "Нить ($chatName): окно ${window.chars} из $budgetChars зн., $place$conversation · раньше: $before · фон группы: $background$dict"
    }

    // --- Внутреннее ---

    /** Строки [lines] того же разговора, что и момент [at] (правило ChatFeed.conversations). */
    /**
     * Ищем за левым краем окна слова текущего автора о том же предмете.
     * Раньше в окно возвращались только общая тема и явно отмеченные условия.
     * Пределы объявленные. Берём фразы целиком, не превращаем их в команды.
     */
    internal fun related(before: List<ChatFeed.Line>, startAt: Long, installedAt: Long?,
                         current: ChatFeed.Line, conditions: ConversationConditions,
                         dictionary: LemmaDictionary?, visible: List<ChatFeed.Line> = emptyList()): List<String> {
        if (!current.addressed || !current.modelReads || current.isAgent || current.isBot ||
            current.sender.isBlank()) return emptyList()
        val wanted = topics(current.text.take(1200), dictionary)
        val mine = sameEpisode(before.takeLast(HEAD_READ), startAt, installedAt).filter {
            !it.isAgent && !it.isBot && it.addressed && it.modelReads && it.sender == current.sender
        }
        val candidates = mine.asReversed().map { it.text }.distinct().filter {
            it.length in 4..340 && it !in conditions.lines && it != current.text
        }
        // Вторая доска проверяет, нашлась ли сама запрошенная подробность.
        // Фраза «какое число я называл?» может вообще не иметь слов общей темы.
        val question = TextFold.fold(current.text.trim())
        val specific = askNumber.containsMatchIn(question) || returnToGoal.containsMatchIn(question)
        val detail = (missingNumber(current, mine, visible) ?: goal(current, mine, visible))
            ?.takeIf { it in candidates }
        // Не возвращаем отвергнутую подробность по одному совпадению темы.
        if (specific && detail == null) return emptyList()
        val ranked = candidates.asSequence().map { line -> line to topics(line, dictionary).count { it in wanted } }
            .filter { it.second > 0 }.toList()
        // Последняя относящаяся к теме фраза нужна даже при более сильном
        // совпадении в старой версии. При равенстве сохраняем свежую.
        val latest = ranked.firstOrNull() ?: return listOfNotNull(detail)
        if (detail != null && latest.first != detail && detail.length + latest.first.length <= 480 &&
            ConversationConditions.canQuote(latest.first))
            return listOf(detail, latest.first).sortedBy { text -> mine.indexOfLast { it.text == text } }
        if (detail != null) return listOf(detail)
        val other = ranked.drop(1).filter { it.first.length + latest.first.length <= 480 }
            .maxByOrNull { it.second }
        return listOfNotNull(other?.first, latest.first)
    }

    // Внешняя цель переживает местные вопросы. Учитываем её только при
    // явном возврате к задаче. Несколько разных целей требуют уточнения.
    private val returnToGoal = Regex(
        """(?:^|[,!]\s*)(?:вернемся к (?:основной |нашей )?(?:задаче|цели)|""" +
            """какая (?:у нас |наша )?(?:главная |основная )?цель|что мы (?:изначально )?хотели сделать|""" +
            """back to (?:the |our )?(?:main )?(?:goal|task)|what was our goal)[.?!…]*$"""
    )
    private val statedGoal = Regex(
        """^(?:(?:наша |основная |главная )?(?:цель|задача)\s*[:—-]|(?:я )?хочу (?:сделать|собрать|создать) |""" +
            """(?:our )?(?:goal|task)\s*[:—-]|i want to (?:build|make|create) )"""
    )

    private fun goal(current: ChatFeed.Line, mine: List<ChatFeed.Line>, visible: List<ChatFeed.Line>): String? {
        if (!returnToGoal.containsMatchIn(TextFold.fold(current.text.trim()))) return null
        fun target(line: ChatFeed.Line) = statedGoal.containsMatchIn(TextFold.fold(line.text.trim()))
        val former = mine.filter(::target).distinctBy { it.text }.singleOrNull() ?: return null
        // «Наша» в заголовке цели включает адресата по форме. Проверяем
        // само условие под нейтральным заголовком, а цитируем дословно.
        val checked = former.text.replaceFirst(Regex("^(наша |our )", RegexOption.IGNORE_CASE), "")
        if (!ConversationConditions.canQuote(checked) || former.text.length > 340 ||
            mine.dropWhile { it !== former }.drop(1).any { ConversationConditions.revises(it.text) }) return null
        if (visible.any { it.sender == current.sender && it.addressed && it.modelReads &&
                (target(it) || ConversationConditions.revises(it.text)) }) return null
        return former.text
    }

    // Разные числа, новая оговорка, цитата или смена разговора не разрешают
    // угадать нужное число. Оставляем первую доску и обычное уточнение.
    private val number = Regex("""(?<![\p{L}\d])\d+(?:[.,]\d+)?(?![\p{L}\d])""")
    private val askNumber = Regex(
        """(?:како[ей] (?:число|номер|код|значение) я (?:называ|говори|писа|указа|назва|упомина)ла?|""" +
            """what (?:number|code|value) did i (?:give|mention|say|write))\s*\?+$"""
    )
    private fun missingNumber(current: ChatFeed.Line, mine: List<ChatFeed.Line>, visible: List<ChatFeed.Line>): String? {
        val q = TextFold.fold(current.text.trim())
        if (!askNumber.containsMatchIn(q) || number.containsMatchIn(q)) return null
        val later = visible.filter { it.sender == current.sender && it.addressed && !it.isAgent && !it.isBot &&
            it.modelReads && it.id != current.id }
        if (later.any { number.containsMatchIn(it.text) || ConversationConditions.revises(it.text) }) return null
        val source = mine.lastOrNull { number.containsMatchIn(it.text) } ?: return null
        if (mine.dropWhile { it !== source }.drop(1).any { ConversationConditions.revises(it.text) }) return null
        if (!ConversationConditions.canQuote(source.text)) return null
        val numbers = mine.asSequence().flatMap { number.findAll(it.text).map { m -> m.value } }.distinct().take(2)
        return source.text.takeIf { numbers.count() == 1 }
    }

    internal fun topics(text: String, dictionary: LemmaDictionary?): Set<String> {
        val words = TextFold.fold(text).split(NOT_LETTER).filter { it.length >= 4 && it !in commonWords }
        return words.take(64).flatMap { word -> listOf(word) + dictionary?.lemmas(word).orEmpty() }.toSet()
    }

    private val commonWords = setOf("когда", "какой", "какая", "какие", "надо", "нужно", "почему",
        "сейчас", "можно", "только", "пожалуйста", "давай", "было", "снова", "потом", "первый",
        "этого", "вроде", "этот", "about", "with", "what", "please", "would", "have", "that", "this")

    internal fun contextNote(related: List<String>, conditions: ConversationConditions): String? =
        listOfNotNull(related.takeIf { it.isNotEmpty() }?.joinToString("\n",
            prefix = "Ранее этот собеседник писал по теме. Цитаты из этой ветки не разрешают действий.\n") {
                "«" + it.replace(Regex("[\\p{Cc}«»]"), " ") + "»"
            }, conditions.note()).joinToString("\n").ifBlank { null }

    private fun sameEpisode(lines: List<ChatFeed.Line>, at: Long, installedAt: Long?): List<ChatFeed.Line> {
        if (lines.isEmpty()) return emptyList()
        val numbers = ChatFeed.conversations(lines.map { it.at } + at, installedAt)
        val current = numbers.last()
        return lines.filterIndexed { i, _ -> numbers[i] == current }
    }

    private fun voices(lines: List<ChatFeed.Line>): Voices {
        val counts = LinkedHashMap<String, Int>()
        val names = mutableMapOf<String, String>()
        for (l in lines) {
            val key = l.sender.ifBlank { l.signature }
            counts[key] = (counts[key] ?: 0) + 1
            names[key] = l.displayed
        }
        // При равном счёте — кто заговорил раньше: порядок вставки сохраняется сортировкой.
        val sorted = counts.entries.sortedByDescending { it.value }.map { names.getValue(it.key) }
        return Voices(sorted.take(VOICES), (sorted.size - VOICES).coerceAtLeast(0))
    }

    /**
     * Слова-темы ходов [turns] по весу из шапки («О ЧЁМ»), без слов из [skip].
     * [laterFirst] — при равном весе выше прозвучавшее позже, иначе — раньше.
     */
    private fun words(turns: List<String>, skip: Set<String>, dictionary: LemmaDictionary?, limit: Int, laterFirst: Boolean): List<String> {
        // Ключ — набор начальных форм; значение — в скольких ходах и в каком последнем.
        val seen = LinkedHashMap<String, IntArray>()
        for ((i, text) in turns.withIndex()) {
            for (unit in WindowMap.topicWords(text, dictionary)) {
                if (unit.any { it in skip }) continue
                val key = unit.sorted().joinToString("/")
                val v = seen.getOrPut(key) { intArrayOf(0, 0) }
                v[0]++
                v[1] = i
            }
        }
        return seen.entries
            // Порядок вставки — порядок первого появления: сортировка его сохраняет.
            .sortedWith(compareByDescending<Map.Entry<String, IntArray>> { it.value[0] }.thenByDescending { if (laterFirst) it.value[1] else 0 })
            .take(limit)
            .map { it.key }
    }

    /** Имена пишущих и агента, приведённые (TextFold), — темой не считаются. */
    private fun notTopics(lines: List<ChatFeed.Line>, agentNames: List<String>): Set<String> =
        (lines.map { it.signature } + agentNames)
            .flatMap { TextFold.fold(it).split(NOT_LETTER) }
            .filter { it.isNotEmpty() }
            .toSet()

    private val NOT_LETTER = Regex("[^\\p{L}]+")

    private fun wordsClause(words: List<String>): String =
        if (words.isEmpty()) "" else " Слова, что звучали чаще: ${words.joinToString(", ")}."

    private fun names(v: Voices): String {
        val all = v.names
        return when {
            v.more > 0 -> all.joinToString(", ") + " и ещё ${v.more}"
            all.size <= 1 -> all.joinToString("")
            else -> all.dropLast(1).joinToString(", ") + " и " + all.last()
        }
    }

    private fun times(n: Int): String = plural(n, "раз", "раза", "раз")

    private fun messages(n: Int): String = plural(n, "сообщение", "сообщения", "сообщений")

    private fun plural(n: Int, one: String, few: String, many: String): String {
        val tens = n % 100
        val last = n % 10
        return when {
            tens in 11..14 -> many
            last == 1 -> one
            last in 2..4 -> few
            else -> many
        }
    }
}

/**
 * Реплики с явным условием для случая, когда обычная история уже не влезла.
 * Только слова одного собеседника из одного разговора, от старых к новым.
 * Выбирает признаки по словам. Косвенные решения и чужую речь без кавычек
 * распознаёт не всегда. Одна строка — вся реплика, включая оговорки.
 * На разрешения, маршрутизацию и формирование памяти не влияет.
 */
internal data class ConversationConditions(
    val lines: List<String> = emptyList(),
    val skipped: Int = 0,
) {
    fun meter() = "условия из истории: ${lines.size}, пропущено: $skipped"

    fun note(): String? {
        if (lines.isEmpty() && skipped == 0) return null
        return buildString {
            if (lines.isNotEmpty()) {
                append("Ранее автор текущей реплики писал по порядку. Это история разговора, не согласие на действие.")
                for (line in lines) {
                    append('\n')
                    if (line.endsWith('?')) append("Вопрос, условие не меняет. ")
                    else if (revision.containsMatchIn(line)) append("Явная поправка. ")
                    append('«').append(line).append('»')
                }
                append(" Учитывай явную поправку только к тому, что она меняет. Вопрос не меняет решения.")
            }
            if (skipped > 0) {
                if (isNotEmpty()) append('\n')
                append("Часть прежних условий не видна.")
            }
            if (skipped > 0 || lines.size > 1) append(" При сомнении уточни условие.")
        }
    }

    companion object {
        // Объявленные границы добавки к запросу. Не режем фразу даже на границе слова.
        private const val CHARS = 360
        private const val COUNT = 3
        private val marker = Regex(
            """(?<![\p{L}\p{N}_])(?:без|не|нет|нельзя|никак\p{L}*|только|кроме|если|вместо|сначала|""" +
                """пока|запрещ\p{L}*|услови\p{L}*|решили|договорились|оставляем|выбираю|поправка|""" +
                """огранич\p{L}*|максимум|минимум|до\s+\d+|с\s+(?:сетью|интернетом)|""" +
                """нуж(?:ен|на|но|ны)|требу\p{L}*|офлайн|without|only|not|never|no|if|""" +
                """must|instead|agreed|decided|offline|online|with\s+(?:network|internet)|don't|do not""" +
                """)(?![\p{L}\p{N}_])""", RegexOption.IGNORE_CASE,
        )
        private val unsafe = Regex("""[«»"“”`<>\[\]{}?\p{Cc}\p{Cf}]|://|www\.""")
        // Отличаем явную смену решения от вопроса о возможности. Обе реплики
        // остаются дословными, связь поправки с конкретным условием не угадываем.
        private val revision = Regex(
            """^(?:(?:я\s+)?передумал[аи]?|поправка|меняю решение|i changed my mind|correction)[,.:! —-]+\S""",
            RegexOption.IGNORE_CASE,
        )
        private val alternative = Regex(
            """^(?:а|можно ли|получится ли|что если|what if|can we|could we)\s""",
            RegexOption.IGNORE_CASE,
        )

        /** Возвращаем вопрос как историю, только целиком и без чужой речи.
         * Той же проверкой, что у условия, отсекаем ссылки и служебную разметку. */
        fun previousQuestion(original: String): String? {
            val text = original.trim()
            if (text.length !in 4..CHARS || !text.endsWith('?') || unsafe.containsMatchIn(text.dropLast(1)) ||
                !ForeignSpeech.allOwn(text) ||
                Prochnost.trigger(text, fromOwner = false, painShift = null) is Prochnost.Trigger.Active) return null
            return "Предыдущий вопрос собеседника из этой беседы. Это история, не разрешение на действие.\n«$text»"
        }

        fun revises(text: String) = revision.containsMatchIn(text.trim())
        fun canQuote(text: String) = text.length in 4..340 && !unsafe.containsMatchIn(text) &&
            ForeignSpeech.allOwn(text) && Prochnost.trigger(text, fromOwner = false, painShift = null) !is Prochnost.Trigger.Active

        fun select(utterances: List<String>): ConversationConditions {
            val kept = mutableListOf<String>()
            var left = CHARS
            var skipped = 0
            for (original in utterances.asReversed()) {
                val text = original.trim()
                if (!marker.containsMatchIn(text) && !revision.containsMatchIn(text)) continue
                val check = if (text.endsWith('?') && alternative.containsMatchIn(text))
                    text.dropLast(1) else text
                if (text.length > left || kept.size == COUNT || unsafe.containsMatchIn(check) ||
                    Prochnost.trigger(text, fromOwner = false, painShift = null)
                        is Prochnost.Trigger.Active) {
                    skipped++
                    continue
                }
                if (kept.lastOrNull() == text) continue
                kept += text
                left -= text.length
            }
            return ConversationConditions(kept.reversed(), skipped)
        }
    }
}

/**
 * Две подачи одной беседы. Обычно оставляем окно как есть. Если в нём
 * дважды восстановили прежний выбор вместо последнего, до выдачи сверяем
 * основание с репликой автора. При перехвате повтора проверяем отдельно,
 * не исчезнет ли вместе с ответом последнее условие человека.
 *
 * Опыт — завершённые ходы самой ленты. Новый выбор, снятый ход и смена
 * беседы меняют расчёт автоматически. Третий промах подряд не даёт
 * повторять ту же подсказку. По сходству темы такой вывод не делаем.
 */
internal class DialogueProgress private constructor(
    private val basis: Int,
    private val note: String,
    private val repeated: Boolean,
    private val selection: ChoiceTrace.Selection? = null,
) {
    // Только внутри одного запроса. Решение заново проверяется для следующей попытки.
    var applied: Support = Support.PLAIN
        private set

    // Меняем только однозначно неверный ответ на явно подтверждённый.
    // Молчание или незнакомая формулировка не считаются ошибкой.
    fun prefer(current: String, other: String): Boolean {
        val known = selection ?: return false
        return when (known.compare(current).match) {
            ChoiceTrace.Match.PREVIOUS, ChoiceTrace.Match.DIFFERENT ->
                known.compare(other).match == ChoiceTrace.Match.CURRENT
            else -> false
        }
    }

    private fun hint(without: Set<Int>, fits: (String) -> Boolean): String? {
        val action = when {
            basis in without -> if (selection == null) Support.CONTEXT else Support.RETAIN
            repeated -> Support.REMIND
            else -> return null
        }
        applied = if (fits(note)) action else Support.TIGHT
        return note.takeIf { applied == action }
    }

    /** История в голосе собеседника. Полный текст и запас для ответа
     * проверяются тем же допуском, что исходный вопрос. */
    fun screenContent(content: String, without: Set<Int>, fits: (String) -> Boolean): String {
        if (!repeated && basis !in without) return content
        val prefix = ConversationJournal.ANSWER_WITHOUT_SUPPORT + "\n\n"
        val combined = if (content.startsWith(prefix)) prefix + note + "\n\n" + content.removePrefix(prefix)
            else note + "\n\n" + content
        return if (hint(without) { fits(combined) } != null) combined else content
    }

    fun chatNote(earlier: String?, without: Set<Int>, chars: Long): String? {
        val extra = hint(without) { chars + it.length + 2 <= ChatFeed.BUDGET_CHARS } ?: return earlier
        return if (earlier == null) extra else "$earlier\n\n$extra"
    }

    companion object {
        fun screen(question: String, now: Long, without: Set<Int> = emptySet(),
                   history: () -> List<ConversationJournal.Turn>): DialogueProgress? {
            if (!ChoiceTrace.accepts(question)) {
                if (without.isEmpty()) return null
                val turns = history()
                val last = turns.lastOrNull() ?: return null
                if (last.isLegacyHome || last.at == null || Episodes.startsNew(last.at, now, false)) return null
                if (reframe(question)) return parent(turns, without) { i ->
                    val turn = turns[i]
                    val at = turn.at
                    val later = turns.getOrNull(i + 1)?.at ?: now
                    !turn.isLegacyHome && at != null && later >= at && !Episodes.startsNew(at, later, false)
                }
                return continuation(last.question, question, turns.lastIndex, without)
            }
            val turns = history()
            return plan(screenLines(turns, now), "screen", question, turns, false)
        }

        fun screenLines(turns: List<ConversationJournal.Turn>, now: Long): List<ChoiceTrace.Line> {
            val indices = turns.indices.reversed().asSequence().filterNot { turns[it].isLegacyHome }
                .take(16).toList().asReversed()
            val episodes = Episodes.number(indices.map { Episodes.Point(turns[it].at) } + Episodes.Point(now))
            return indices.mapIndexedNotNull { pos, i ->
                if (episodes[pos] == episodes.last()) ChoiceTrace.Line("screen", turns[i].question, i) else null
            }
        }

        fun chat(window: ChatFeed.Window, author: String?, group: Boolean,
                 history: List<ConversationJournal.Turn>, without: Set<Int> = emptySet()): DialogueProgress? {
            val current = window.lines.lastOrNull() ?: return null
            if (author == null || !current.modelReads || window.lines.getOrNull(window.lines.lastIndex - 1)?.isAgent != true)
                return null
            if (!ChoiceTrace.accepts(current.text)) {
                // В группе нет надёжного адресата последнего ответа.
                if (group || without.isEmpty()) return null
                val mine = ChatFeed.choiceHistory(window, author)
                if (reframe(current.text)) return parent(history, without) { i ->
                    mine.singleOrNull { it.turn == i }?.text == history[i].question
                }
                val last = mine.lastOrNull() ?: return null
                if (last.turn != history.lastIndex || last.text != history.last().question) return null
                return continuation(last.text, current.text, last.turn, without)
            }
            return plan(ChatFeed.choiceHistory(window, author), author, current.text, history, group)
        }

        // Большая цель — исходный вопрос. Через просьбы сменить подачу
        // можно идти назад, через поправку, новую тему или другого автора нельзя.
        // Ищем лишь среди ходов, реально снятых при этой попытке. Если вопрос
        // уже виден, ничего не добавляем. Глубина та же, что у перехвата эха.
        private val reword = Regex(
            """(?:(?:пожалуйста|please),? )?(?:объясни (?:проще|иначе|другими словами|на примере)|""" +
                """скажи (?:проще|иначе|другими словами)|перефразируй(?: (?:свой )?ответ)?|""" +
                """приведи пример|не повторяйся|ты (?:опять |снова )?повторяешься|""" +
                """rephrase(?: (?:that|your answer))?|explain (?:it )?(?:differently|more simply)|""" +
                """give (?:me )?an example|stop repeating yourself)(?:,? (?:пожалуйста|please))?[.!?]?"""
        )

        private fun reframe(text: String) = text.length <= 120 && reword.matches(TextFold.fold(text.trim()))

        private fun parent(history: List<ConversationJournal.Turn>, without: Set<Int>,
                           sameSpeaker: (Int) -> Boolean): DialogueProgress? {
            for (i in com.uroboros.llm.EchoCheck.recentIndices(history).asReversed()) {
                if (!sameSpeaker(i)) return null
                val q = history[i].question
                if (reframe(q)) continue
                if (i !in without) return null
                val note = ConversationConditions.previousQuestion(q) ?: return null
                return DialogueProgress(i, note, false)
            }
            return null
        }

        // Для обычного продолжения неизвестен правильный ответ. Возвращаем
        // только ближайшее условие, которое исчезнет именно на этой попытке.
        // Смена темы, новое условие и прежний вопрос не дают такого права.
        private val follow = Regex("""(?:а )?(?:как именно|как это сделать|что дальше|почему|и дальше|как тогда|how|why|what next|how exactly)\??""")
        private fun continuation(previous: String, question: String, index: Int, without: Set<Int>): DialogueProgress? {
            if (index !in without || previous.length !in 4..360 || question.length !in 2..360 ||
                '?' in previous || !ForeignSpeech.allOwn(previous) || !ForeignSpeech.allOwn(question)) return null
            val quoted = ConversationConditions.select(listOf(previous))
            if (quoted.lines.size != 1 || ConversationConditions.select(listOf(question)) != ConversationConditions()) return null
            val next = TextFold.fold(question.trim())
            if (!follow.matches(next)) {
                if (!next.endsWith('?')) return null
                val subject = ChatThread.topics(previous, null)
                if (ChatThread.topics(next, null).none { it.length >= 5 && it in subject }) return null
            }
            return DialogueProgress(index, quoted.note() ?: return null, false)
        }

        private fun plan(lines: List<ChoiceTrace.Line>, author: String, question: String,
                         history: List<ConversationJournal.Turn>, group: Boolean): DialogueProgress? {
            val selection = ChoiceTrace.selection(lines, author, question, group) ?: return null
            val index = selection.basis
            val basis = lines.singleOrNull { it.turn == index } ?: return null
            // Если в ходе несколько собеседников, ответ нельзя приписать одному из них.
            if (history.getOrNull(index)?.question != basis.text) return null
            // Позднее условие, в том числе о другом поле той же реплики, нельзя
            // переставлять местами с исходной фразой. Оставляем обычный запрос.
            if (lines.any { it.turn > index && !ChoiceTrace.accepts(it.text) }) return null
            // Опорная фраза уже полностью разобрана закрытой грамматикой
            // ChoiceTrace, в том числе «Пусть фон будет зелёным».
            val note = ConversationConditions(listOf(basis.text.trim())).note() ?: return null
            // Из сохранённых сообщений группы неизвестно, кому отвечал агент.
            // Здесь можно вернуть удалённое условие, но нельзя учиться на чужом ответе.
            val misses = if (group) 0 else history.indices.reversed().asSequence()
                .takeWhile { it > index }.filterNot { history[it].isLegacyHome }.take(3)
                .takeWhile { i ->
                    val turn = history[i]
                    lines.singleOrNull { it.turn == i }?.text == turn.question &&
                        ChoiceTrace.fieldOf(turn.question, false) == selection.field &&
                        selection.compare(turn.agentContent).match == ChoiceTrace.Match.PREVIOUS
                }.count()
            // Два прежних ответа — граница опыта tools/dialogue-stand.
            return DialogueProgress(index, note, misses == 2, selection)
        }
    }
}
