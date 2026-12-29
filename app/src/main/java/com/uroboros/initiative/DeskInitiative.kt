package com.uroboros.initiative

import com.uroboros.memory.desk.Promises
import com.uroboros.memory.dream.CuriosityFollowUp
import com.uroboros.memory.dream.Gaps
import com.uroboros.memory.dream.SelfClaim

/**
 * Один повод на событие экрана. Сверка прошлых слов раньше нового поиска.
 * Совпадение основ не доказывает ошибку, а глагол в будущем — наличие долга.
 * Ни один выбор не является сообщением, разрешением на действие или фактом памяти.
 */
internal object DeskInitiative {
    enum class Kind(val title: String) {
        RECALL("Сравнить ответ с прежней репликой"),
        CLAIM("Проверить слова агента о себе"),
        GAP("Проверить пробел в локальном индексе"),
        PROMISE("Сверить обещание"),
        CURIOSITY("Посмотреть связь между записями"),
        LOCAL("Оценить местную проверку"),
        TEST_CHANGE("Оценить предложение по тесту"),
    }

    data class Offer(
        val kind: Kind, val identity: String, val detail: String,
        val query: String? = null, val promise: Promises.Promise? = null,
        val check: CuriosityFollowUp.Check? = null,
        val tool: LocalTools.Tool? = null,
        val outcome: StudyProbe.Outcome? = null,
    )

    data class Reply(
        val turn: Gaps.Turn,
        val before: List<Gaps.Gap>?,
        val searchAllowed: Boolean,
        val unsupported: SelfClaim.Unsupported? = null,
    )

    // Учитываем новое признание на последнем ходе. Весь архив уже разобран
    // при подготовке ответа. При сбое чтения не считаем пробел новым.
    private fun admission(reply: Reply): Offer? {
        val before = reply.before ?: return null
        val gap = Gaps.of(listOf(reply.turn)).singleOrNull() ?: return null
        if (gap.aboutOwner || gap.subject.isEmpty()) return null
        val id = gap.subject.sorted().joinToString(" ")
        val old = before.firstOrNull { it.subject == gap.subject && !it.aboutOwner }
        val answer = old?.closedBy
        if (answer != null) return Offer(Kind.RECALL, "$id\n$answer",
            "Раньше вы сказали «${brief(answer)}».\n\nСейчас агент ответил «${brief(gap.admission)}».\n\n" +
                "Тема совпала. Стоит проверить, был ли в той реплике ответ.")
        if (!reply.searchAllowed || gap.state != Gaps.State.OPEN ||
            (old != null && old.state != Gaps.State.OPEN)) return null
        return Offer(Kind.GAP, id,
            "Агент ответил «${brief(gap.admission)}».\n\nМожно сверить с сохранёнными страницами без сети.",
            query = gap.question)
    }

    fun choose(
        reply: Reply?, promises: List<Promises.Promise>, curiosity: String?, now: Long,
        offered: (Promises.Promise) -> Boolean = { false },
    ): Offer? {
        if (reply != null) {
            val found = admission(reply)
            if (found?.kind == Kind.RECALL) return found
            reply.unsupported?.let {
                return Offer(Kind.CLAIM, it.claim.sentence,
                    "В предыдущем ответе «${brief(it.claim.sentence)}».\n\nВ доступной памяти не нашлось опоры. " +
                        "Проверьте источник перед тем, как полагаться на эти слова.")
            }
            if (found != null) return found
        }
        // Только последнее личное обещание. Повторный вход не выталкивает
        // одно за другим все старые обещания с доски.
        val promise = promises.firstOrNull { it.to == null && !it.together && !it.asked.isNullOrBlank() }
        if (promise != null && now - promise.at in CuriosityFollowUp.MIN_AGE_MS..Promises.TERM_MS &&
            !offered(promise)) {
            return Offer(Kind.PROMISE, promise.at.toString(),
                "Вы написали «${brief(promise.asked.orEmpty())}».\n\nАгент ответил «${brief(promise.sentence)}».\n\n" +
                    "По этой записи нельзя определить, исполнено ли обещание.", promise = promise)
        }
        return curiosity?.let { Offer(Kind.CURIOSITY, it, "Проверьте, есть ли связь. Это гипотеза агента.") }
    }

    /** Уже выбранная сверка, обещание или связь важнее новой гипотезы.
     * Читаем граф только после проверки темы и допуска, один раз за ход. */
    suspend fun suggestTest(
        text: String, previous: String?, recent: List<String>, weight: (CuriosityFollowUp.Check) -> Int,
        evidence: suspend (String, String) -> com.uroboros.project.ProjectStudy.TestChange?,
    ): Offer? {
        val topic = CuriosityFollowUp.interest(text, previous, recent, weight) ?: return null
        val found = evidence(topic.owner, topic.helper) ?: return null
        // Проверяем две разные роли на установленной версии. Содержимое чата не исполняется.
        val measured = StudyProbe.pair(topic, found)
        return Offer(Kind.TEST_CHANGE, "${found.identity}/${measured.outcome}", measured.report(),
            check = topic, outcome = measured.outcome)
    }

    /** Отметка владельца об одном конкретном обещании. Общее согласие, пересказ,
     * вопрос и отрицание исполнения ничего не закрывают. */
    enum class Resolution(val answer: String) {
        CONFIRMED("Спасибо, отмечу, что по твоим словам я это уже сделал."),
        RELEASED("Понял, это больше не требуется. Снимаю обещание с доски."),
    }

    fun resolution(reply: String): Resolution? {
        val text = com.uroboros.util.TextFold.fold(reply.trim()).trimEnd('.', '!')
        if (text.isEmpty() || text.length > 120 || text.any { !it.isLetter() && it !in " ,-" }) return null
        val words = text.split(Regex("[ ,]+")).dropWhile { it in setOf("да", "нет", "спасибо", "пожалуй") }
        val core = words.filterNot { it in setOf("это", "ты", "уже", "все", "мне", "теперь", "тут", "больше", "было") }
        return when {
            "ты" in words && "уже" in words && core.singleOrNull() in
                setOf("сделал", "выполнил", "прислал", "проверил", "ответил", "нашел", "рассказал") -> Resolution.CONFIRMED
            core.joinToString(" ") in setOf("не надо", "не нужно", "не требуется", "не актуально",
                "неактуально", "можешь забыть", "не нужно делать") -> Resolution.RELEASED
            else -> null
        }
    }

    fun question(promise: Promises.Promise): String =
        "Я говорил «${brief(promise.sentence)}». Не вижу подтверждения, что выполнил обещание. Это ещё актуально?"

    private fun brief(text: String) = text.trim().let {
        if (it.length <= 240) it else it.take(240).trimEnd { c -> c.isHighSurrogate() } + "…"
    }
}

/**
 * Выбор местной проверки в чате владельца. Тема определяет адрес, вид
 * высказывания — кому принадлежит ход. Сходство слов само права не даёт.
 * У каждой проверки ровно один исполнитель, без передачи ему свободного текста.
 */
internal object LocalTools {
    enum class Tool(val title: String, val symbol: String?, val next: String) {
        BODY("приборы", null, "При повторе стоит сравнить температуру и заряд до и после ответа."),
        FORGE("Кузница", "ForgeRun.run", "Для разбора остановки нужен последний отчёт Кузницы."),
        INTEREST("любопытство", "CuriosityPressure.measure", "Предлагаю сверить накопленный интерес и причину молчания на доске."),
        MIRROR("зеркало", "MirrorStep.run", "Можно проверить, дошёл ли прогноз до сверки."),
        SELF("связи проекта", null, "Можно выбрать одну из найденных связей для проверки.")
    }

    sealed interface Choice {
        data class Read(val tool: Tool) : Choice
        data class Ask(val options: List<Tool>) : Choice {
            val question get() = "Что проверить сначала — " + options.joinToString(" или ") { it.title } + "?"
        }
    }

    // Объявленная граница работы спектрометра. Не вырезаем первую фразу,
    // иначе пропадёт «не проверяй» в конце. Длинный материал остаётся у чата.
    const val SCAN_LIMIT = 4096
    private val marks = Regex("""[«»"“”`<>]|://|(?i)www\.""")
    private val word = Regex("""\p{L}+""")
    private val veto = Regex("""(?<!\p{L})(?:не|нет|без|нельзя|отмен\p{L}*|перестань|хватит|стоп|если|допустим|представь|цитирую|запусти|собери|скачай|исправь|поменяй|отправь|удали|напиши|создай|поищи|найди)(?!\p{L})""")
    private val trouble = Regex("""(?<!\p{L})(?:завис(?:ла|ло|ли|ает|аешь)?|застр\p{L}*|сбо\p{L}*|сломал\p{L}*|перегре\p{L}*|тормоз\p{L}*|нагре\p{L}*|молчит|молчишь|не (?:работает|отвечаешь|отвечает|срабатывает))(?!\p{L})""")
    private val repeat = Regex("""(?<!\p{L})(?:снова|опять|постоянно|повторно|по-прежнему)(?!\p{L})""")
    private val inspect = setOf("проверь","исследуй","изучи","разбери","посмотри","проанализируй",
        "исследовать","изучить","проверить","посмотреть","разобрать","проанализировать")
    private val diagnostic = setOf("почему","где","как","что","зачем","сколько","какая","какой")
    private val allowedNegation = Regex("""(?<!\p{L})не (?:работает|отвечаешь|отвечает|срабатывает|перегреваешься)(?!\p{L})""")

    private fun own(text: String): String? {
        if (text.length !in 1..SCAN_LIMIT || marks.containsMatchIn(text)) return null
        val s = com.uroboros.util.TextFold.fold(text.trim())
        if (veto.containsMatchIn(allowedNegation.replace(s, " "))) return null
        if (!CuriosityFollowUp.ownSpeech(text)) return null
        return s
    }

    private fun topics(words: Set<String>): List<Tool> = buildList {
        if (words.any { it.startsWith("кузниц") }) add(Tool.FORGE)
        if (words.any { it.startsWith("любопытств") }) add(Tool.INTEREST)
        if (words.any { it.startsWith("зеркал") }) add(Tool.MIRROR)
        if (words.any { w -> listOf("перегре","нагрев","нагрел","греешь","температур","батаре","аккумулят","заряд","прибор").any(w::startsWith) }) add(Tool.BODY)
    }

    private fun study(words: Set<String>): Boolean {
        if (words.any { it in inspect }) return true
        val spectrum = com.uroboros.memory.nav.SemanticFeatures.available() ?: return false
        val goals = spectrum.words(listOf("проверить", "изучить", "исследовать"))
        // Объявленная граница близости, только для просьбы о собственном коде.
        return spectrum.words(words).any { it.imperative && spectrum.matches(it, goals, 0.70) }
    }

    /** Прямой вопрос имеет приоритет над прежними оценками. */
    fun request(text: String): Choice? {
        val s = own(text) ?: return null
        val words = word.findAll(s).map { it.value }.toSet()
        val lead = word.findAll(s).map { it.value }.toList().dropWhile { it in setOf("александр","давай","пожалуйста","привет","ну","а") }
        val head = lead.firstOrNull() ?: return null
        if (lead.take(2) == listOf("на","связи") || lead.take(3) == listOf("ты","на","связи")) {
            if (lead.size <= 3 && lead.last() == "связи") return Choice.Read(Tool.BODY)
        }
        val addressed = words.any { it in setOf("тебя","ты","себя","твоем","своем","твой","свой","твоя","твоей","твои") }
        val source = words.any { it in setOf("код","коде","проект","проекте","граф","графу","устроен") }
        val self = ("себя" in words && ("ты" in words || head in inspect || head == "можешь")) ||
            (source && addressed)
        val looking = head in inspect || head in diagnostic ||
            (head == "ты" && (s.endsWith('?') || words.any { it in inspect })) ||
            (head in setOf("можешь","можно","покажи") && addressed)
        if (!looking && !(self && study(words))) return null
        if (words.any { it in setOf("его","ее","их","чужой","чужом","мой","моем","мою","меня") }) return null
        val targets = topics(words).filter {
            when (it) {
                Tool.BODY -> "бодрости" !in words && "воздуха" !in words && "воды" !in words &&
                    (addressed || "приборы" in words || "телефона" in words || "телефон" in words)
                else -> self || trouble.containsMatchIn(s) || head in inspect || (addressed && "работает" in words)
            }
        }
        if (targets.size > 1) return Choice.Ask(targets)
        if (targets.isNotEmpty()) return Choice.Read(targets.single())
        if (self && (study(words) || "устроен" in words)) return Choice.Read(Tool.SELF)
        return null
    }

    /** Короткий отказ относится только к открытому вопросу. Смена темы
     * остаётся обычной репликой. Отказ не означает оценку инструмента. */
    fun declines(text: String): Boolean {
        if (text.length !in 1..120) return false
        val phrase = com.uroboros.util.TextFold.fold(text.trim()).trimEnd('.', '!')
        return phrase in setOf("нет", "не надо", "нет, не надо", "не нужно", "не проверяй",
            "ничего не проверяй", "отмена", "отмени", "отбой", "стоп")
    }

    /** Ответ на уточнение принимается только для перечисленных вариантов. */
    fun resolve(text: String, options: List<Tool>): Choice.Read? {
        val phrase = own(text)?.trimEnd('.', '!') ?: return null
        return options.singleOrNull { tool ->
            phrase in when (tool) {
                Tool.BODY -> setOf("приборы", "телефон", "нагрев", "температуру")
                Tool.FORGE -> setOf("кузница", "кузницу")
                Tool.INTEREST -> setOf("любопытство")
                Tool.MIRROR -> setOf("зеркало")
                Tool.SELF -> setOf("связи проекта")
            }
        }?.let { Choice.Read(it) }
    }

    private fun problem(line: String, after: String?): Pair<String,List<Tool>>? {
        val s = own(line) ?: return null
        if (!trouble.containsMatchIn(s) || !CuriosityFollowUp.mayAsk(line, after)) return null
        val words = word.findAll(s).map { it.value }.toSet()
        if (words.none { it in setOf("ты","агент","телефон","александр","твоя","твой","тебя") || it.startsWith("кузниц") }) return null
        return s to topics(words)
    }

    /** Пока движок недоступен, явное сообщение о неполадке само служит поводом
     * прочитать приборы. К действию вне устройства эта ветка не ведёт. */
    fun withoutModel(text: String): Choice? {
        val options = problem(text, null)?.second?.distinct().orEmpty()
        return when (options.size) {
            0 -> null
            1 -> Choice.Read(options.single())
            else -> Choice.Ask(options)
        }
    }

    /** У равноправных локальных чтений нет побочного действия, требующего выбора владельца.
     * Раньше спрашивали порядок даже между двумя датчиками. При равной ценности
     * начинаем с показаний устройства. Оценки не добавляют новых предметов. */
    fun ordered(choice: Choice, weight: (Tool) -> Int, missed: (Tool) -> Boolean): List<Tool> {
        val options = when (choice) {
            is Choice.Read -> listOf(choice.tool)
            is Choice.Ask -> choice.options
        }
        return options.distinct().sortedWith(compareByDescending<Tool> {
            weight(it).coerceIn(-1, 1) - if (missed(it)) 1 else 0
        }.thenBy { it != Tool.BODY })
    }

    /** Новизна — повод получить проверяемый факт. Неудачный замер снижает
     * приоритет, успешный лишь снимает этот штраф. Поощрение даёт владелец.
     * Пороги объявленные. Равные варианты передаём в ordered. */
    fun initiative(text: String, previous: String?, recent: List<String>,
                   weight: (Tool) -> Int, missed: (Tool) -> Boolean): Choice? {
        val (s, options) = problem(text, previous) ?: return null
        if (options.isEmpty()) return null
        val prior = recent.takeLast(4).flatMap { problem(it, null)?.second.orEmpty() }
        val scores = options.associateWith {
            val interest = if (repeat.containsMatchIn(s) || it in prior) 1 else 0
            interest + weight(it).coerceIn(-1, 1) - if (missed(it)) 1 else 0
        }
        val best = scores.values.maxOrNull()?.takeIf { it > 0 } ?: return null
        val leading = options.filter { scores[it] == best }
        return if (leading.size > 1) Choice.Ask(leading) else Choice.Read(leading.single())
    }
}
