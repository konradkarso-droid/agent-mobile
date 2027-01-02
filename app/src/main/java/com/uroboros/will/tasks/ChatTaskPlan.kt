package com.uroboros.will.tasks

import com.uroboros.memory.SentenceKind
import com.uroboros.memory.nav.SemanticFeatures
import com.uroboros.memory.nav.LemmaHolder
import com.uroboros.util.TextFold
import com.uroboros.will.forge.ApplicationPlan
import com.uroboros.will.forge.ForkRequest
import com.uroboros.will.forge.ForgeOrder
import com.uroboros.will.forge.KotlinModule
import com.uroboros.will.forge.ExampleSearch
import com.uroboros.will.forge.StringExamples
import com.uroboros.search.SearchCommand
import com.uroboros.search.SearchIntent
import org.json.JSONArray
import org.json.JSONObject

/** Смысл реплики даёт повод строить план. Полномочия даёт канал. */
internal object ChatTaskPlan {
    private val split = Regex("""(?:[.!?;\n]+|,\s*|\s+и\s+)(?:\s*(?:а\s+)?(?:потом|затем|после этого)\s+)?""", RegexOption.IGNORE_CASE)
    private val quoted = Regex("""[«»"“”`]|(?:^|\n)\s*>""")

    fun parts(text: String): List<String> {
        if (text.length > 1600 || quoted.containsMatchIn(text) || SearchIntent.hasLink(text)) return emptyList()
        return text.split(split).map { it.trim().trimStart('-', '•').trim() }.filter { part ->
            val word = part.takeWhile(Char::isLetter).lowercase()
            SentenceKind.of(part).isSureRequest ||
                LemmaHolder.loaded?.analyze(word)?.any { "impr" in it.tags } == true
        }
    }

    // Только прямая просьба о двух известных действиях или итог самого разговора.
    // Читаем всю строку. Нельзя потерять третье действие, условие или отрицание
    // при разбиении на части. В сеть из этого плана пути нет.
    private val recallThenWrite = Regex(
        """(вспомни [\p{L}\d -]+?)(?:,? (?:и |затем |а затем )|, )((?:сравни|сопоставь|подытожь|обобщи|перескажи|опиши) [\p{L}\d -]+)[.!]?""", RegexOption.IGNORE_CASE)
    private val discussionSummary = Regex(
        """(?:(?:дай|сделай|составь) (?:краткую |короткую )?сводку (?:нашего |этого )?(?:разговора|обсуждения|диалога|беседы|переписки)|(?:обобщи|подытожь|перескажи) (?:кратко )?(?:наш |этот )?(?:разговор|диалог|обсуждение|беседу|переписку))[.!]?""", RegexOption.IGNORE_CASE)
    private val extra = Regex("""\b(не|без|никогда|если|когда|пока|и|или|но|потом|затем|сначала|после|кроме|только|кто|что|как|вместо|найди|поищи|отправь|проверь|запусти|загрузи|скачай|интернет\p{L}*|сети|файл\p{L}*|кузниц\p{L}*)\b""", RegexOption.IGNORE_CASE)

    // Объявленный предел — два шага по 180 знаков, как у проверяемого плана.
    fun direct(text: String): JSONArray? {
        if (text.length !in 3..360 || '\n' in text) return null
        val line = text.trim()
        fun step(tool: String, goal: String) = JSONObject().put("tool", tool).put("goal", goal)
        if (discussionSummary.matches(line)) return JSONArray().put(step("write", line))
        val match = recallThenWrite.matchEntire(line) ?: return null
        val (read, write) = match.destructured
        if (SearchCommand.hasDelay(line) || listOf(read, write).any {
                it.length > 180 || it.substringAfter(' ').none(Char::isLetter) || extra.containsMatchIn(it)
            }) return null
        return JSONArray().put(step("memory", read)).put(step("write", write))
    }

    // Два поручения уже образуют список. Для одной реплики ищем просьбу о составном результате.
    fun accepts(text: String): Boolean {
        if (direct(text) != null) return true
        if (SearchCommand.hasDelay(text)) {
            if (SearchCommand.fromOwnerWords(text) is SearchCommand.Deferred) return false
        }
        val parts = parts(text)
        if (parts.size >= 2) return true
        val part = parts.singleOrNull() ?: return false
        val semantic = SemanticFeatures.available() ?: return false
        val words = semantic.words(tokens.findAll(part).map { it.value }.toList())
        val goals = semantic.words(listOf("сопоставление", "обзор", "сравнение", "сводка"))
        return words.any { it.noun && semantic.matches(it, goals, 0.60) }
    }

    private val tokens = Regex("""[\p{L}]+""")

    // Сходство слов предлагает проверку. Даже точное совпадение не запускает сборку.
    private val forgeTopic = Regex("""(?<!\p{L})кузниц[аыеуой]*(?!\p{L})""")
    private val action = setOf("запусти", "запускай", "собери", "собирай", "скомпилируй",
        "выполни", "выполняй", "прогони", "продолжи", "возобнови")
    private val discussion = Regex("""(?<!\p{L})(не|без|если|как|зачем|почему|обсуди|объясни|расскажи|покажи|напиши|опиши|обзор|сводку|информацию|сведения)(?!\p{L})""")

    // Отделяем только приветствие и предложение попробовать инструмент.
    // Искать императив после произвольной точки опасно: до неё могли быть
    // запрет, условие или указание, что дальше приведены чужие слова.
    private val greeting = Regex(
        """^(?:привет|здравствуй(?:те)?|добрый (?:день|вечер)|доброе утро)[!,.\n]+\s*""", RegexOption.IGNORE_CASE)
    private val trial = Regex(
        """^(?:(?:ну|так)(?:\s+что)?[,\s]+)?(?:давай(?:те)?\s+)?""" +
            """(?:испытаем|проверим|попробуем|протестируем)\s+(?:нашу\s+)?кузницу[.!?,:\n]+\s*""",
        RegexOption.IGNORE_CASE)

    private fun projectGoal(text: String) = trial.replaceFirst(greeting.replaceFirst(text, ""), "")

    /** Только черновик плана в приложении. Длинное описание проверяем
     * целиком, не переносим этот допуск в запуск, ссылки и Telegram. */
    fun projectDiscussion(text: String): String? {
        if (text.length !in 1..com.uroboros.initiative.LocalTools.SCAN_LIMIT) return null
        val goal = projectGoal(text.trim()).removeSuffix("?").trimEnd()
        if (text.length <= 1600 && !text.trimEnd().endsWith('?')) return null
        if ('?' in goal || quoted.containsMatchIn(goal) || SearchIntent.hasLink(goal) ||
            ForgeOrder.mentionsOrder(goal) || Regex("""(?<!\p{L})(?:не|нельзя|стоп|отмен\p{L}*|если|никак\p{L}*|передумал\p{L}*)(?!\p{L})""").containsMatchIn(TextFold.fold(goal))) return null
        val intent = Regex("""^(?:сделай|создай|разработай|спроектируй|напиши)\s+(?:мне\s+)?(?:приложение|программу)\s+(?:для|чтобы)\s+""")
        val rest = TextFold.fold(goal).replaceFirst(intent, "")
        if (rest == TextFold.fold(goal) || rest.none(Char::isLetter)) return null
        return goal.takeIf { com.uroboros.memory.dream.CuriosityFollowUp.ownSpeech(it) }
    }

    fun applicationRequest(text: String): Boolean {
        if (text.length !in 1..1600) return false
        val goal = projectGoal(text.trim())
        if (!plainProjectText(goal)) return false
        val words = tokens.findAll(TextFold.fold(goal)).map { it.value }.toList().dropWhile { it in SentenceKind.LEAD_INS }
        val subject = words.indexOfFirst { it in setOf("приложение", "программу", "программа", "apk", "апк") }
        if (subject !in 1..8) return false
        val lead = words.take(subject)
        val verbs = setOf("сделай", "создай", "разработай", "спроектируй", "собери", "напиши",
            "хочу", "нужно", "нужна", "хотелось", "хотел", "хотела")
        if (lead.none { it in verbs } || lead.any { it !in verbs && it !in SentenceKind.LEAD_INS &&
                it !in setOf("мне", "я", "бы", "для", "меня", "простое", "простую", "небольшое", "небольшую",
                    "мобильное", "мобильную", "android", "андроид", "десктопное", "десктопную", "кузница") }) return false
        val tail = words.drop(subject + 1)
        if (tail.firstOrNull() == "к") return false
        if (tail.isEmpty()) return true
        if (tail.first() == "для" && tail.getOrNull(1) in setOf("учета", "учёта") &&
            tail.getOrNull(2) in setOf("расходов", "трат")) return true
        // Программа тренировок и уже поддержанные задачи на одну функцию — отдельные случаи.
        if (!words[subject].startsWith("программ")) return true
        if (tail.first() in setOf("тренировок", "передач")) return false
        if (ApplicationPlan.needsPurpose(goal)) return true
        if (tail.first() == "на" && tail.getOrNull(1) in setOf("телефоне", "андроиде", "компьютере") &&
            tail.getOrNull(2) in setOf("для", "чтобы")) return true
        if (tail.any { it in setOf("python", "питоне", "питон", "пайтоне", "android", "apk",
                "телефон", "телефона", "компьютер", "компьютера", "десктопа", "пк", "windows", "linux") }) return true
        if (tail.any { it in setOf("число", "строку") } && tail.any { it == "kotlin" || it == "котлине" })
            return false
        return tail.zipWithNext().any { (preposition, word) ->
            preposition == "на" && (word == "котлине" || word.all { it in 'a'..'z' })
        }
    }

    // Распознавание ссылок остаётся на стороне чата. Чистому диалогу доступен
    // только вид реплики, без зависимости от сетевого поиска.
    fun receiveForge(dialogue: ForgeDialogue, text: String, build: Boolean): ForgeDialogue.Reply? {
        val turn = when {
            build && applicationRequest(text.trim()) -> ForgeDialogue.ProjectTurn.START
            !build && plainProjectText(text.trim()) -> ForgeDialogue.ProjectTurn.DETAIL
            else -> ForgeDialogue.ProjectTurn.NONE
        }
        val goal = if (turn == ForgeDialogue.ProjectTurn.START) projectGoal(text.trim()) else text
        return dialogue.receive(goal, build, turn)
    }

    private fun plainProjectText(text: String): Boolean = text.length in 1..1600 &&
        '?' !in text && !quoted.containsMatchIn(text) && !SearchIntent.hasLink(text) && !ForgeOrder.mentionsOrder(text)

    /** Новое задание предлагает диалог. Текст реплики не управляет заказами из APK. */
    fun forgeBuildRequest(text: String): Boolean {
        val phrase = TextFold.fold(text.trim())
        if (phrase.length > 1600 || ForgeOrder.mentionsOrder(phrase) ||
            quoted.matchesAt(phrase, 0) || SearchIntent.hasLink(phrase) || phrase.endsWith('?')) return false
        if (applicationRequest(phrase) || ForkRequest.requested(text)) return true
        // Кавычки разрешаем только в полностью разобранных парах после просьбы.
        // Слова внутри примеров не могут превратить обсуждение в поручение.
        if (':' in phrase && quoted.containsMatchIn(phrase)) {
            val lead = phrase.substringBefore(':').trim()
            if (ExampleSearch.requested(lead, true) && StringExamples.rows(phrase.substringAfter(':')) != null)
                return forgeBuildRequest(lead)
        }
        val words = tokens.findAll(phrase).map { it.value }.toList()
        if ("модуль" in words && !quoted.containsMatchIn(phrase) && '?' !in phrase &&
            KotlinModule.directRequest(phrase) && words.any { it in setOf("kotlin", "число", "файлах") }) return true
        if (words.none { it in setOf("код", "функцию", "функции", "функция", "класс", "программу", "метод", "алгоритм") })
            return false
        if (words.any { it in setOf("обзор", "сводку", "рассказ", "инструкцию") }) return false
        val explicit = forgeTopic.containsMatchIn(phrase)
        // Без обращения к Кузнице предмет просьбы должен быть явным.
        // «Напиши код» может относиться и к двери, «опиши функцию» — к обсуждению.
        if (!explicit && (quoted.containsMatchIn(phrase) || '?' in phrase ||
                words.none { it in setOf("функцию", "функции", "функция", "метод", "программу") } ||
                words.any { it in setOf("про", "объясни", "расскажи", "опиши", "зачем", "почему", "пример") }))
            return false
        val direct = words.dropWhile { it in SentenceKind.LEAD_INS }
        val subject = direct.indexOfFirst { it in setOf("функцию", "функция") }
        if (subject in 1 until direct.lastIndex) {
            val lead = direct.take(subject)
            val want = lead.any { it in setOf("хочу", "нужна", "хотелось", "хотел", "хотела") } ||
                ("бы" in lead && "мне" in lead)
            if (want && lead.all { it in setOf("мне", "бы", "хочу", "нужна", "хотелось", "хотел", "хотела",
                    "я", "чтобы", "такая", "такую", "простая", "простую", "небольшая", "небольшую") })
                return true
        }
        val action = words.indexOfFirst { it in setOf("напиши", "создай", "построй", "сделай", "реализуй", "собери") ||
            (it == "запили" && SentenceKind.of(phrase).isSureRequest) }
        val index = if (action >= 0) action else {
            val meaning = SemanticFeatures.available() ?: return false
            val goals = meaning.words(listOf("написать", "создать", "построить", "реализовать"))
            val verb = meaning.words(words).firstOrNull { it.imperative && meaning.matches(it, goals, 0.60) }
                ?: return false
            words.indexOf(verb.surface)
        }
        if (index < 0 || !words.take(index).all { it in SentenceKind.LEAD_INS ||
                it in setOf("в", "для", "кузница", "кузнице", "кузницу", "кузницы") }) return false
        if (explicit) return true
        val after = words.drop(index + 1).dropWhile { it in setOf("мне", "пожалуйста", "небольшую", "простую", "kotlin") }
        return after.size > 1 && (after.first() == "функцию" ||
            (after.first() in setOf("метод", "программу") &&
                after.any { it in setOf("которая", "который", "kotlin", "число", "строку") }))
    }

    fun forgeRequest(text: String): Boolean = forgeBuildRequest(text) || forgeRunRequest(text)

    fun forgeRunRequest(text: String): Boolean {
        val phrase = TextFold.fold(text.trim())
        if (ForgeOrder.requested(phrase) != null) return false
        if (!forgeTopic.containsMatchIn(phrase) && !ForgeOrder.mentionsOrder(phrase)) return false
        if ('?' in phrase || quoted.containsMatchIn(phrase) || discussion.containsMatchIn(phrase) ||
            SearchIntent.hasLink(phrase)) return false
        val words = tokens.findAll(phrase).map { it.value }.toList()
        if (words.any { it in action }) return true
        val meaning = SemanticFeatures.available() ?: return false
        val goals = meaning.words(listOf("собрать", "запустить", "скомпилировать", "выполнить"))
        return meaning.words(words).any { it.imperative && meaning.matches(it, goals, 0.60) }
    }

    /** Проверяем и дополнения сохранённого поручения. Старая версия плана
     * и просьба продолжить не заменяют подтверждение в приложении. */
    fun needsForgeConfirmation(request: String): Boolean =
        request.split("\nУточнение: ").any(::forgeRequest)

    // Порядок задаётся в начале реплики. «Потом» внутри плана относится к его
    // пунктам. Даже когда ждём деталь, обсуждение будущего не уточняет старый план.
    private val nextTask = Regex(
        """^(?:(?:а\s+)?(?:потом|затем|следом|после этого|когда (?:закончишь|завершишь|справишься)(?: с этим)?)|и ещ[её])(?:[\s,.:!—–-]+|(?=\?)|$)""",
        RegexOption.IGNORE_CASE)

    fun following(text: String): String? {
        if (text.length > 1600) return null
        val line = text.trim()
        val prefix = nextTask.find(line) ?: return null
        return line.drop(prefix.value.length)
    }

    fun canQueue(body: String): Boolean {
        if (body.length !in 3..1600 || SearchCommand.hasDelay(body) ||
            quoted.containsMatchIn(body) || SearchIntent.hasLink(body)) return false
        val verb = body.takeWhile(Char::isLetter).lowercase()
        // Нельзя вырывать просьбу из «решим, стоит ли ...» или «не делай ...».
        if (verb.isBlank() || verb == "не" || body.substringAfter(' ', "").isBlank()) return false
        val imperative = LemmaHolder.loaded?.analyze(verb)?.any { "impr" in it.tags } == true
        if (!imperative && verb !in setOf("вспомни", "сравни", "сопоставь", "составь", "найди",
                "поищи", "обобщи", "опиши", "перескажи")) return false
        if (control(body, active = true, awaitingDetail = false) in setOf("cancel", "resume", "status", "clear")) return false
        return accepts(body) || verb in setOf("сравни", "сопоставь", "обобщи", "перескажи") ||
            (verb == "составь" && Regex("""(?i)\b(сводку|обзор|сравнение)\b""").containsMatchIn(body))
    }

    fun control(text: String, active: Boolean, awaitingDetail: Boolean): String? {
        if (text.length > 1600 || quoted.containsMatchIn(text)) return null
        if (following(text) != null) return null
        val surface = tokens.findAll(TextFold.fold(text)).map { it.value }.toList()
        when (surface.joinToString(" ")) {
            "очисти очередь", "отмени очередь", "отмени следующие поручения" -> return "clear"
            "что в очереди", "как продвигается очередь", "статус очереди" -> return "status"
        }
        val forms = surface.flatMap { listOf(it) + LemmaHolder.loaded?.lemmas(it).orEmpty() }.toSet()
        val topic = forms.any { it in setOf("задача", "задачей", "поручение", "поручением", "план", "прогресс") }
        if ((topic && forms.any { it in setOf("что", "как", "статус", "где", "этап") }) ||
            ("где" in forms && "остановились" in forms)) return "status"
        if (!active) return null
        if (surface.firstOrNull() in setOf("только", "уточнение", "поправка", "вместо") ||
            SearchIntent.forbidsSearch(text)) return "amend"
        if (surface.joinToString(" ") in setOf("уже не нужно", "не надо", "больше не нужно")) return "cancel"
        val requested = parts(text).isNotEmpty() || surface.size == 1
        if (requested && "не" !in forms && forms.any {
            it in setOf("отменить", "остановиться", "остановись", "отмени", "прекратить", "отменять")
        }) return "cancel"
        if ((requested && "не" !in forms && forms.any { it in setOf("продолжить", "продолжать", "продолжи", "продолжай") }) ||
            surface.joinToString(" ") in setOf("давай дальше", "попробуй еще раз")) return "resume"
        return if (awaitingDetail) "amend" else null
    }

    // В сеть уходит только тема из просьбы человека, никогда — дополнение из личной памяти.
    fun webQueries(text: String): List<String> = if (SearchIntent.forbidsSearch(text)) emptyList() else
        parts(text).mapNotNull { (SearchCommand.fromOwnerWords(it) as? SearchCommand.Find)?.query }.distinct()

    /** Для простой последовательности из запроса человека модель-планировщик не требуется. */
    fun searchAndWrite(text: String, queries: List<String>): org.json.JSONArray? {
        if (queries.size !in 1..2 || SearchIntent.forbidsSearch(text)) return null
        val clauses = parts(text)
        if (clauses.size != queries.size + 1) return null
        val searches = clauses.dropLast(1).map { (SearchCommand.fromOwnerWords(it) as? SearchCommand.Find)?.query }
        if (searches != queries) return null
        val output = clauses.last()
        val verb = output.substringBefore(' ').lowercase()
        if (verb !in setOf("сравни", "сопоставь", "обобщи", "перескажи", "опиши")) return null
        if (output.length !in 3..180) return null
        return org.json.JSONArray().apply {
            searches.forEach { put(org.json.JSONObject().put("tool", "web").put("goal", "Найти источник: ${it.orEmpty().take(145)}")) }
            put(org.json.JSONObject().put("tool", "write").put("goal", output))
        }
    }

    /** Короткая работа с материалом текущего разговора в приложении.
     * Пожелание не открывает сеть, память других собеседников или отправку файла.
     * Семантическая близость уточняет предмет, но не превращает обсуждение в просьбу.
     */
    fun conversationGoal(text: String): String? {
        if (text.length > 500 || '?' in text || '\n' in text || quoted.containsMatchIn(text) ||
            SearchIntent.hasLink(text)) return null
        val words = tokens.findAll(TextFold.fold(text)).map { it.value }.toList()
        if (words.any { it in setOf("не", "ни", "если", "когда", "почему", "зачем", "позже", "завтра",
                "напомни", "отправь", "поищи", "найди", "проверь", "скачай", "интернет", "интернете", "сети", "файл",
                "кузнице", "функцию", "функция", "программу", "документ") }) return null
        val start = words.dropWhile { it in SentenceKind.LEAD_INS }
        val subject = start.indexOfFirst { it in setOf("сравнить", "сопоставить", "сравнение",
            "сводку", "сводка", "резюме", "итоги", "обобщить", "подытожить") }
        if (subject !in 1 until start.lastIndex) return null
        val lead = start.take(subject)
        val qualifiers = setOf("краткий", "короткий", "небольшой", "сжатый")
        if (lead.any { word ->
                word !in setOf("хочу", "нужно", "нужна", "мне", "бы", "хотелось", "хотел", "хотела",
                    "я", "кратко", "коротко", "краткая", "краткую", "короткая", "короткую", "подвести", "получить") &&
                    LemmaHolder.loaded?.lemmas(word)?.any { it in qualifiers } != true
            } ||
            (lead.none { it in setOf("хочу", "нужно", "нужна", "хотелось", "хотел", "хотела") } &&
                !("мне" in lead && "бы" in lead))) return null
        if (SearchCommand.hasDelay(text) || parts(text).isNotEmpty()) return null
        val tail = start.drop(subject + 1)
        val context = setOf("разговор", "беседа", "переписка", "обсуждение", "вариант", "предложение", "решение", "идея")
        val related = tail.any { word ->
            word in context || LemmaHolder.loaded?.lemmas(word)?.any { it in context } == true ||
                listOf("разговор", "бесед", "переписк", "обсужден", "вариант", "предложен", "решени", "иде").any { word.startsWith(it) }
        }
        if (!related) {
            val semantics = SemanticFeatures.available() ?: return null
            val topics = semantics.words(context)
            if (semantics.words(tail).none { it.noun && semantics.matches(it, topics, 0.60) }) return null
        }
        return if (start[subject] in setOf("сравнить", "сопоставить", "сравнение"))
            "Сопоставить варианты из разговора по общим критериям. Если неясно, какие варианты нужны, задать один вопрос."
        else "Кратко подвести итог разговора. Отделить решения от предположений и назвать открытый вопрос, если он остался."
    }

    fun validate(raw: String, webSteps: Int): org.json.JSONArray? = runCatching {
        // Небольшая модель иногда окружает корректный массив пояснением.
        val first = raw.indexOf('[')
        val last = raw.lastIndexOf(']')
        require(first >= 0 && last > first)
        val parser = org.json.JSONTokener(raw.substring(first, last + 1))
        val steps = parser.nextValue() as org.json.JSONArray
        require(parser.nextClean() == 0.toChar())
        require(steps.length() in 1..3)
        val tools = (0 until steps.length()).map { index ->
            val step = steps.getJSONObject(index)
            require(step.getString("goal").trim().length in 3..180)
            step.getString("tool").also { require(it in setOf("write", "memory", "web")) }
        }
        require(tools.last() == "write" && tools.count { it == "web" } == webSteps)
        steps
    }.getOrNull()


    // Один корректный шаг иногда приходит без квадратных скобок.
    // Разрешено только восстановить оболочку. Содержание и число инструментов
    // проверяет та же схема. Конкурирующие варианты не выбираем.
    fun singleStep(raw: String, webSteps: Int): JSONArray? {
        if (webSteps != 0 || !raw.trimStart().startsWith('{') || !raw.trimEnd().endsWith('}')) return null
        val candidate = validate("[$raw]", webSteps) ?: return null
        if (candidate.length() != 1) return null
        val item = candidate.getJSONObject(0)
        return candidate.takeIf { item.length() == 2 && item.opt("goal") is String }
    }

    /**
     * Короткий промпт ремонта плана: схема + прежний ответ срезом. Второй проход
     * чинит формат, а не пересочиняет план с нуля — меньше токенов и вызовов.
     */
    fun repairInstruction(previous: String, webCount: Int): String =
        "Прежний план не прошёл проверку. Верни исправленный JSON-массив из 1–3 объектов " +
            "с полями tool и goal; tool только memory, web или write; последний пункт write; " +
            "goal от 3 до 180 знаков; пунктов web ровно $webCount. " +
            "Прежний ответ: " + previous.take(600)
}
