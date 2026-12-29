package com.uroboros.search

import com.uroboros.memory.SentenceKind
import com.uroboros.memory.Sentences
import com.uroboros.memory.nav.LemmaHolder
import com.uroboros.memory.nav.SemanticFeatures
import com.uroboros.util.TextFold

/**
 * Предмет и действие выделяются по словам и их начальным формам. Вид
 * предложения определяет, просит ли владелец о действии или о сведениях.
 * Источник полномочий — вход чата. Темы из предыдущего поиска берём только
 * для короткого уточнения, привязанного каналом к результату того поиска.
 */
internal object SearchIntent {
    data class RecentReply(val bot: Long, val chat: Long, val message: Long, val query: String?, val sentAt: Long) {
        // null — ответ о состоянии с предложением обновить. Сетевой запрос из него не строим.
        fun topicFor(botId: Long, chatId: Long, messageId: Long, replyTo: Long?, now: Long): RecentReply? {
            if (bot != botId || chat != chatId || messageId <= message ||
                !recent(sentAt, now)
            ) return null
            return takeIf { replyTo == message || (replyTo == null && messageId == message + 1) }
        }
    }

    // Объявленный срок, в течение которого «а вчера?» относится к последней выдаче.
    private const val FOLLOWUP_NS = 15L * 60L * 1_000_000_000L

    fun recent(sentAt: Long?, now: Long = System.nanoTime()) = sentAt != null && now - sentAt in 0L..FOLLOWUP_NS

    private val opening = Regex(
        """^(?:(?:пожалуйста|уроборос|агент)[,!:\s]+|(?:а|и)\s+|(?:слушай|кстати|скажи|подскажи|расскажи|покажи)[,\s]+|(?:мне интересно|хочу узнать|можешь узнать)[, :]+){0,4}""",
        RegexOption.IGNORE_CASE,
    )
    private val publicProduct = Regex(
        """(?i)\b(?:android|windows|linux|python|kotlin|java|telegram|ubuntu|rust|swift|ios|macos|chrome|firefox|андроид|телеграм|питон)\b"""
    )
    private val personal = Regex(
        """(?:^|[\s,])(?:у\s+(?:тебя|меня|нас|не[её]|него|них|вас)|в\s+(?:(?:твоей|моей|нашей|тво[её]м|мо[её]м|нашем)\s+)?(?:памяти|разговоре|чате|журнале|семье)|в\s+(?:наших|моих|твоих)\s+(?:записях|файлах)|с\s+тобой)(?=$|[\s,.:!?])""",
        RegexOption.IGNORE_CASE,
    )
    private val offline = Regex(
        """(?:^|[\s,;—–])(?:не\s+(?:(?:надо|нужно|хочу)\s+)?(?:ищи|поищи|гугли|проверяй|смотри|открывай|(?:выходи|выходить|ходи|ходить|лезь|лезть)\s+в\s+(?:сеть|интернет))(?:те)?|без\s+(?:поиска|интернета|сети)|(?:только\s+)?(?:из\s+памяти|по\s+памяти))(?=$|[\s,.:!?;—–])""",
        RegexOption.IGNORE_CASE,
    )
    private val link = Regex("""https?://|\bwww[.]""", RegexOption.IGNORE_CASE)
    private val continuation = Regex("""^(?:а|и)\s+""", RegexOption.IGNORE_CASE)
    private val temporal = Regex(
        """(?:^|\s+)(${PublicationQuery.PERIOD})(?=$|[\s,.:!?])""",
        RegexOption.IGNORE_CASE,
    )
    private val topicOpening = Regex("""^(?:были|есть|появились|сейчас)(?:\s+|$)|^(?:у|с)\s+""", RegexOption.IGNORE_CASE)

    private val word = Regex("""[\p{L}\p{N}]+""")
    private val index = Regex("""индекс(?:а|у|ом|е|ы|ов)?""")
    private val sources = Regex("""источник(?:и|ов|ам|ами|ах)?""")
    private val refresh = Regex("""(?:пере)?обнов\p{L}*|освеж\p{L}+|актуализ\p{L}+|переоб(?:ход\p{L}*|ой\p{L}+)""")
    private val freshness = Regex("""нов(?:ый|ая|ое|ые|ого|ому|ым|ом|ых)|свеж\p{L}+|актуальн\p{L}+""")
    private val auto = Regex("""автообнов\p{L}*""")
    private val search = Regex("""поиск\p{L}*|запрос\p{L}*""")
    private val queries = Regex("""запрос\p{L}*""")
    private val history = Regex("""истори\p{L}+""")
    private val recent = Regex("""последн\p{L}+|предыдущ\p{L}+""")
    private val results = Regex("""результат\p{L}*|выдач\p{L}*|итог\p{L}*|законч\p{L}+""")
    private val links = Regex("""ссылк\p{L}+""")
    private val show = Regex("""(?:покажи|пришли|скинь|дай|перечисли|выведи|напомни)(?:те)?""")
    private val doRefresh = Regex("""(?:(?:пере)?обнови|обновляй|освежи|актуализируй|переобойди)(?:те)?""")
    private val infinitive = Regex("""(?:обновить|обновлять|освежить|актуализировать|переобойти)""")
    private val updateQuestion = Regex("""(?:обновишь|освежишь|актуализируешь|переобойдешь|обновите|освежите)""")
    private val searchBase = Regex("""баз(?:а|у|е|ы|ой)|данны(?:е|х|ми)""")
    private val refreshNoun = Regex("""обновлени[еяю]|обход(?:а|у|ом)?""")
    private val indexWords = Regex("""поисков\p{L}+|поиск[аеу]?|веб|локальн\p{L}+|местн\p{L}+|наш\p{L}*|сво\p{L}+|тво\p{L}+|текущ\p{L}+""")
    private val conversational = setOf(
        "агент", "уроборос", "александр", "саша", "слушай", "кстати", "пожалуйста", "ты", "мне",
        "ну", "и", "а", "да", "давай", "давайте", "тогда", "ладно", "теперь", "сейчас", "сегодня",
        "прямо", "уже", "заодно", "еще", "раз", "разок", "один", "заново", "снова", "пока", "просто",
    )
    private val scheduleWords = setOf(
        "автоматически", "сам", "самостоятельно", "по", "расписанию", "регулярно", "ежедневно",
        "каждый", "день", "в", "сутки", "пусть", "всегда", "само",
    )
    private val start = Regex("""(?:включи|запусти|возобнови)(?:те)?""")
    private val stop = Regex("""(?:выключи|отключи|останови|прекрати|перестань)(?:те)?""")
    private val startInfinitive = Regex("""включить|запустить|возобновить""")
    private val stopInfinitive = Regex("""выключить|отключить|остановить|прекратить|перестать""")
    private val stopRepeated = Regex("""(?:^|[\s,])больше\s+не\s+(?:(?:сам|автоматически)\s+)?обновляй(?:те)?(?=$|[\s,.!?])""")
    private val reported = Regex("""(?:по)?(?:просил|говорил|советовал|рекомендовал)\p{L}*|(?:сказал|написал|спросил|обещал|предложил|цитир)\p{L}*""")
    private val outsideIndex = Regex("""биржев\p{L}*|электронн\p{L}*|почтов\p{L}*|таблиц\p{L}*|проект\p{L}*|файл\p{L}*|репозитори\p{L}*|(?:бд|sql|git|потребительских|котировок|цен|snp)""")
    private val localContext = Regex("""(?:^|[\s,])(?:в|по)\s+(?:(?:моей|твоей|нашей|локальной)\s+)?(?:памяти|разговоре|чате|журнале|доске|файлах|записях)(?=$|[\s,.:!?])""")
    private val newsWord = Regex("""новост\p{L}+""")
    private val newsFrame = Regex("""(?:какие|есть|были|будут|вышли|появились|нашлись|ли|бы|сейчас|ищу|хочу|подборка|подборку|свежие|свежих|новые|новых|последние|последних|новости|новостей|новостями)""")
    private val eventFrame = Regex("""что|нового|произошло|случилось|там|сейчас""")
    private val topicMarker = Regex("""^(?:об?|про|по|из|на|у|в)\s+""", RegexOption.IGNORE_CASE)
    private val searchVerb = Regex("""(?:поищи|найди|проверь|посмотри|(?:по)?гугли)(?:те)?|(?:поискать|найти|проверить|посмотреть)""")
    private val webMedium = Regex("""(?:^|[\s,])(?:в\s+(?:интернете|сети)|онлайн)(?=$|[\s,.:!?—–-])""", RegexOption.IGNORE_CASE)
    private val questionFind = Regex("""^(?:как|кто|что|где|како[ейм]|какая|какие|сколько)\s+""", RegexOption.IGNORE_CASE)
    private val readings = Regex("""стать(?:я|и|ю|ей|ям|ями|ях)|статей|публикаци\p{L}+|материал\p{L}*|источник\p{L}*""")
    private val readingFrame = Regex("""(?:где|можно|ли|есть|найдутся|свежие|надежные|какие|что|пишут|известно|в|интернете|сети|онлайн|почитать|узнать|посмотреть)|${readings.pattern}""")
    private val readingTopic = Regex("""^(?:(?:по\s+теме|об?|про)\s+)""", RegexOption.IGNORE_CASE)
    private val versions = Regex("""верси\p{L}+|релиз\p{L}*|выпуск\p{L}*""")
    private val polite = setOf("можешь", "можете", "сможешь", "сможете", "надо", "нужно", "пора", "бы", "давай", "давайте")
    private val foundQuestion = setOf("а", "и", "что", "ты", "у", "тебя", "в", "интернете", "сети", "поиске", "уже", "нашел", "нашлось")
    private val linkRequest = setOf("а", "и", "пожалуйста", "ссылки", "мне", "уроборос", "агент")

    private class Form(val text: String) {
        val folded = TextFold.fold(text)
        val words = word.findAll(folded).map { it.value }.toList()
        private val lemmas by lazy {
            LemmaHolder.loaded?.let { dictionary -> words.flatMap(dictionary::lemmas) }.orEmpty()
        }
        private val kind = SentenceKind.of(text).kind
        val question = kind == SentenceKind.Kind.QUESTION ||
            SentenceKind.of(text.replaceFirst(opening, "")).kind == SentenceKind.Kind.QUESTION
        val request = kind == SentenceKind.Kind.REQUEST
        fun has(vararg values: String) = words.any { it in values }
        fun surfaceMatches(pattern: Regex) = words.any(pattern::matches)
        fun matches(pattern: Regex) = surfaceMatches(pattern) || lemmas.any(pattern::matches)
        fun hasPoliteVerb() = words.any { it in polite }
    }

    private fun parts(text: String): List<String>? {
        if (!validSearchPhrase(text) || forbidsSearch(text) || hasLink(text) ||
            text.any { it in "\"«»“”" } || localContext.containsMatchIn(TextFold.fold(text))
        ) return null
        return Sentences.split(text).filterNot { SentenceKind.of(it).kind == SentenceKind.Kind.SOCIAL }
    }

    private fun form(text: String) = parts(text)?.singleOrNull()?.let(::Form)?.takeUnless { it.matches(reported) }

    private fun Form.indexTarget() = matches(index) || matches(sources) || matches(auto) ||
        matches(searchBase) && words.any { it.startsWith("поиск") }

    private fun Form.directRefresh() = surfaceMatches(doRefresh) || surfaceMatches(updateQuestion) ||
        surfaceMatches(infinitive) && hasPoliteVerb() ||
        has("обновим", "освежим", "актуализируем") && (question || has("давай", "давайте"))

    // В коротком продолжении разрешено опустить лишь предмет. Новая цель,
    // время в будущем и изменение расписания требуют отдельной постановки.
    private fun Form.refreshFollowUp() = directRefresh() && !SearchCommand.hasDelay(folded) &&
        words.all { it in conversational || it in polite || it == "его" || it == "ее" || refresh.matches(it) }

    private val staleWords = setOf("давно", "устарел", "устарела", "устарели", "старый", "старая", "старые")

    fun operation(text: String, refreshOffered: Boolean = false): SearchCommand? {
        val parts = parts(text) ?: return null
        if (parts.size == 2) {
            val topic = Form(parts.first())
            val onlyIndex = topic.indexTarget() && topic.words.all {
                index.matches(it) || searchBase.matches(it) || indexWords.matches(it) ||
                    it in staleWords || it in conversational
            }
            return SearchCommand.Refresh.takeIf { onlyIndex && Form(parts.last()).refreshFollowUp() }
        }
        val form = Form(parts.singleOrNull() ?: return null)
        if (form.matches(reported)) return null
        if (refreshOffered && form.refreshFollowUp()) return SearchCommand.Refresh
        if (form.indexTarget() && !form.matches(outsideIndex)) indexOperation(form)?.let { return it }
        val querying = form.question || form.request || form.matches(show)
        if (!querying || form.has("не")) return null
        val searchTopic = form.matches(search)
        if (searchTopic && form.matches(history) ||
            form.question && form.has("что", "какие") && (form.has("искал", "искали", "поискал", "поискали") ||
                form.matches(queries) && form.has("делали", "задавали", "выполняли", "отправляли", "формулировали"))
        ) return SearchCommand.History
        val askingFound = form.question && form.has("что") && form.has("нашел", "нашлось") &&
            form.words.all { it in foundQuestion }
        val resultLinks = form.matches(show) && form.matches(links) &&
            (searchTopic || form.matches(newsWord) || form.has("найденное", "найденных", "источники", "источников") ||
                form.words.all { it in linkRequest || show.matches(it) })
        return SearchCommand.Last.takeIf {
            askingFound || resultLinks || (searchTopic && (form.matches(recent) || form.matches(results)))
        }
    }

    private fun indexOperation(form: Form): SearchCommand? {
        val changing = form.matches(refresh)
        val automatic = form.matches(auto) || form.has("автоматически", "расписанию", "регулярно", "ежедневно") ||
            form.has("каждый") && form.has("день") ||
            form.has("сам", "само", "самостоятельно") && form.has("обновляй", "обновляйте", "обновлять", "обновляется", "обновлялся")
        val negated = form.has("не")
        val imperative = form.surfaceMatches(doRefresh)
        val refreshInfinitive = form.surfaceMatches(infinitive)
        val startRequested = form.surfaceMatches(start) || form.surfaceMatches(startInfinitive) && form.hasPoliteVerb()
        val stopRequested = form.surfaceMatches(stop) || form.surfaceMatches(stopInfinitive) && form.hasPoliteVerb()

        // Если в просьбе есть ещё один предмет или действие, одного соседства
        // с «индексом» мало. Особенно важно при выдаче постоянного согласия.
        val scoped = form.words.all {
            it in conversational || it in polite || it in scheduleWords || indexWords.matches(it) ||
                index.matches(it) || sources.matches(it) || searchBase.matches(it) || refresh.matches(it) ||
                auto.matches(it) || start.matches(it) || stop.matches(it) || startInfinitive.matches(it) ||
                stopInfinitive.matches(it) || it == "больше" || it == "не"
        }
        if (scoped && !SearchCommand.hasDelay(form.folded)) {
            if (automatic && (form.matches(auto) || changing)) {
                if (!negated && stopRequested || stopRepeated.containsMatchIn(form.folded)) {
                    return SearchCommand.AutoRefresh.Disable
                }
                val recurring = form.has("обновляй", "обновляйте") ||
                    form.has("пусть") && form.has("обновляется")
                if (!negated && (startRequested || recurring) && !form.has("разок", "сейчас", "сегодня", "один")) {
                    return SearchCommand.AutoRefresh.Enable
                }
            }
            if (!automatic && !negated && !stopRequested && (form.directRefresh() || startRequested && form.matches(refreshNoun))) {
                return SearchCommand.Refresh
            }
        }
        val question = form.question || form.has("когда", "сколько", "насколько")
        val status = form.has("статус", "состояние", "состоянии") && (!negated || question)
        val topic = (scoped || form.has("например")) && form.surfaceMatches(refreshNoun) && !negated && !startRequested && !stopRequested
        val stale = form.words.any { it in staleWords } && !negated && !form.has("я", "он", "она")
        val info = changing || automatic || form.matches(refreshNoun) || form.matches(freshness) ||
            form.has("страниц", "страницы", "там", "что")
        return SearchCommand.AutoRefresh.Status.takeIf {
            status || stale || topic || question && info && !imperative && !startRequested && !stopRequested &&
                !refreshInfinitive && !form.surfaceMatches(startInfinitive) && !form.surfaceMatches(stopInfinitive)
        }
    }

    private val expandWord = Regex("""шире|расшир(?:ь|ьте|ить)""")
    private val otherWord = Regex("""друг(?:ой|ую|ие|их|им|ими)|ин(?:ой|ую|ые|ых|ым|ыми)|еще""")
    private val sourceWord = Regex("""источник\p{L}*|лента|лент[еуы]|сайт\p{L}*|поиск\p{L}*""")
    private val topicChange = Regex("""(?:^|[\s,])(?:про|об?|по\s+теме)\s+(\p{L}+)""")
    private val localWidening = Regex("""(?:^|[\s,])(?:в|по)\s+(?:(?:своих|наших|моих|твоих)\s+)?(?:заметках|записях|файлах|чатах|памяти)(?=$|[\s,.!?])""")
    private val referenceWords = setOf("что", "пишут", "про", "об", "о", "этом", "это", "нем", "ней", "сейчас", "там")
    private val contextualSubject = setOf("это", "этом", "том", "ней", "нем")
    private val externalTerm = Regex("""[a-z0-9]""")
    private val narrowing = Regex("""суз\p{L}*|огранич\p{L}*|сократ\p{L}*|останов\p{L}*|отмени(?:те)?""")
    private val searchConcept = listOf("искать", "найти", "проверить", "посмотреть")
    private val expansionConcept = listOf("широкий", "расширить")
    private val alternativeConcept = listOf("другой", "дополнительный", "иной", "альтернативный")
    private val sourceConcept = listOf("источник", "сайт", "издание", "газета", "редакция", "лента", "площадка", "поиск",
        "материал", "публикация", "статья", "сведения", "информация")
    private val boundaryConcept = listOf("предел", "рамка", "граница")
    // Объявленный порог первого решения. Действие требует также формы просьбы
    // и отдельного признака смены круга источников.
    private const val CONCEPT_SIMILARITY = 0.50
    private val likelyScope = Regex("""(?:^|[\s,])(?:шире|расшир\p{L}*|друг\p{L}*|ин(?:ой|ую|ые|ых|ым|ыми)|еще|где-нибудь|куда-нибудь|помимо|за)(?=$|[\s,.!?])""")

    /**
     * Просьба расширить предыдущий поиск: форма и независимые признаки смысла.
     * Называя новую тему или конкретный сайт, владелец даёт отдельный запрос.
     */
    fun asksToWiden(
        text: String, semantic: SemanticFeatures? = SemanticFeatures.available(), contextual: Boolean = true,
    ): Boolean {
        val phrase = text.replaceFirst(opening, "")
        val action = form(phrase) ?: return false
        if (!contextual && !likelyScope.containsMatchIn(action.folded)) return false
        if (action.has("не", "ни", "если", "ли", "как", "почему", "зачем", "только") ||
            action.matches(narrowing) || externalTerm.containsMatchIn(action.folded) ||
            localWidening.containsMatchIn(action.folded) || SearchCommand.hasDelay(phrase)
        ) return false
        if (topicChange.findAll(action.folded).any { it.groupValues[1] !in contextualSubject }) return false

        val terms = semantic?.words(action.words).orEmpty()
        // Знак вопроса не снимает повелительную форму глагола.
        val directed = action.request || action.hasPoliteVerb() || terms.any { it.imperative } ||
            action.has("расширь", "расширьте") || action.words.any { searchVerb.matches(it) && !it.endsWith("ть") }
        if (!directed) return false
        fun hasMeaning(anchors: List<String>): Boolean {
            val dictionary = semantic ?: return false
            val concepts = dictionary.words(anchors)
            return terms.any { dictionary.matches(it, concepts, CONCEPT_SIMILARITY) }
        }
        val sourceTerms = semantic?.words(sourceConcept).orEmpty()
        val boundaryTerms = semantic?.words(boundaryConcept).orEmpty()
        if (semantic != null && terms.any { word ->
                word.noun && word.surface !in contextualSubject &&
                    !sourceWord.matches(word.surface) &&
                    !semantic.matches(word, sourceTerms, CONCEPT_SIMILARITY) &&
                    !semantic.matches(word, boundaryTerms, CONCEPT_SIMILARITY)
            }) return false

        val searchAction = action.matches(searchVerb) || hasMeaning(searchConcept)
        val expand = action.matches(expandWord) || hasMeaning(expansionConcept)
        val other = action.matches(otherWord) || hasMeaning(alternativeConcept)
        val source = action.matches(sourceWord) ||
            (semantic != null && terms.any { semantic.matches(it, sourceTerms, CONCEPT_SIMILARITY) })
        val elsewhere = action.has("где", "куда", "нибудь", "угодно", "помимо")
        val beyond = action.has("за") && source &&
            (action.has("рамки", "пределы", "границы") || hasMeaning(boundaryConcept))
        val requestsWider = expand && (searchAction || source) || searchAction && other && (source || elsewhere) ||
            beyond && (searchAction || action.has("выйти", "выйди", "выходи"))
        return requestsWider && SearchRoute.parse(phrase).source == null
    }

    fun forbidsSearch(text: String): Boolean = offline.containsMatchIn(text)
    fun hasLink(text: String): Boolean = link.containsMatchIn(text)

    fun query(text: String, previousQuery: String? = null): String? {
        if (personal.containsMatchIn(text)) return null
        val form = form(text) ?: return null
        val phrase = form.text.replaceFirst(opening, "").trimEnd(' ', '.', '?', '!')
        if (phrase.isBlank()) return null
        val date = temporal.find(phrase)
        val period = date?.groupValues?.get(1)?.let(TextFold::fold)
        // «Об этом» — ссылка на выдачу. Без неё искать по одному местоимению нельзя.
        if (form.has("пишут") && form.has("этом", "это", "нем", "ней")) {
            val words = word.findAll(TextFold.fold(if (date == null) phrase else phrase.removeRange(date.range)))
            if (words.all { it.value in referenceWords }) {
                if (previousQuery == null || !form.has("что")) return null
                val previous = SearchRoute.parse(previousQuery)
                if (previous.publication.subject.isBlank()) return null
                val whenAsked = period ?: if (form.has("сейчас")) "сегодня" else previous.publication.window?.label
                return buildQuery(previous.publication.subject, whenAsked, previous.source, previous.publication.news)
            }
        }
        if (date?.value == phrase && previousQuery != null) {
            val previous = SearchRoute.parse(previousQuery)
            if (previous.publication.news || previous.publication.subject.isNotBlank()) {
                return buildQuery(previous.publication.subject, period, previous.source, previous.publication.news)
            }
        }
        val aboutNews = form.matches(newsWord)
        val aboutEvents = form.has("что") && form.has("нового", "случилось", "произошло")
        if (!form.has("не") && (aboutNews || aboutEvents)) {
            val withoutDate = if (date == null) phrase else phrase.removeRange(date.range)
            val frame = if (aboutNews) newsFrame else eventFrame
            val content = removeFrame(withoutDate, frame)
            val topic = content.replaceFirst(topicOpening, "").trim()
                .takeUnless { SearchRoute.startsWithSource(content) } ?: content
            val requested = form.question || form.request || form.has("что", "какие", "подборка", "подборку", "бы") ||
                PublicationQuery.isNewsRequest(phrase) &&
                (content.isEmpty() || topicMarker.containsMatchIn(content) || SearchRoute.startsWithSource(content))
            if (!requested) return null
            if (topic.isEmpty() && continuation.containsMatchIn(text) && previousQuery != null) {
                val previous = SearchRoute.parse(previousQuery)
                if (previous.publication.news) {
                    return buildQuery(previous.publication.subject, period, previous.source)
                }
            }
            if (topic.isEmpty() && date == null && aboutEvents) return null
            return buildQuery(topic, period)
        }
        if (form.has("не", "если")) return null
        val sourceQuestion = form.has("почитать") && form.has("где", "можно") ||
            form.matches(readings) && (form.has("ли", "где", "какие") || form.question && form.has("есть", "найдутся")) ||
            form.has("что") && (form.has("пишут") || form.has("известно") && webMedium.containsMatchIn(phrase))
        if (sourceQuestion) {
            removeFrame(phrase, readingFrame).replaceFirst(readingTopic, "").takeIf { it.isNotBlank() }?.let { return it }
        }
        val currentLeader = form.has("кто") && form.has("возглавляет", "руководит")
        val currentVersion = form.has("какая", "какой", "какие") && form.matches(versions) &&
            (form.has("сейчас", "новейшая", "новейший") || form.matches(recent) || form.matches(freshness))
        // Вопрос о публичном выпуске или совместимости сам даёт повод сверить источники.
        // В сомнительных случаях оставляем реплику обычному диалогу.
        val publication = form.has("когда", "when") &&
            form.has("вышел", "вышла", "вышло", "выпустили", "released", "анонсировали") ||
            form.has("что") && form.has("изменилось", "добавили") && form.has("версии", "релизе") ||
            form.has("ли") && form.has("поддерживает", "поддерживается", "совместим", "совместима") ||
            form.has("does", "is") && form.has("support", "compatible")
        val publicFact = publication && publicTopic(form, phrase)
        return phrase.takeIf { (currentLeader || currentVersion || publicFact) && form.words.size >= 3 }
    }

    private val privateTopic = Regex(
        """(?iu)\b(?:мо[йяиеё]\p{L}*|наш\p{L}*|ваш\p{L}*|тво\p{L}*|парол\p{L}*|токен\p{L}*|ключ\p{L}*|адрес\p{L}*|номер\p{L}*|секрет\p{L}*|чат\p{L}*|token|key|password|secret|account|private|api[_-]?key)\b"""
    )

    private fun publicTopic(form: Form, phrase: String) = form.question &&
        !form.has("я", "ты", "мы", "мне", "они", "он", "она", "это", "не", "если", "my", "our", "you",
            "we", "it", "without", "offline", "don't", "not") &&
        !privateTopic.containsMatchIn(phrase) && !personal.containsMatchIn(phrase) &&
        phrase.none { it in "@#=/\\`" } && publicProduct.containsMatchIn(phrase)

    /** Только исходный вопрос владельца. Текст модели или воспоминание не образуют поискового запроса. */
    fun afterGap(question: String): String? {
        val form = form(question) ?: return null
        if (!publicTopic(form, question) || !form.has("как", "чем", "почему", "зачем", "что", "какие", "когда",
                "какой", "какая", "what", "why", "how", "when")) return null
        return question.trim().removeSuffix("?").takeIf { validSearchPhrase(it) }
    }

    private fun removeFrame(phrase: String, frame: Regex): String {
        val parts = word.findAll(phrase).toList()
        val first = parts.indexOfFirst { !frame.matches(TextFold.fold(it.value)) }
        if (first < 0) return ""
        val last = parts.indexOfLast { !frame.matches(TextFold.fold(it.value)) }
        val start = parts.getOrNull(first - 1)?.range?.last?.plus(1) ?: 0
        val end = parts.getOrNull(last + 1)?.range?.first ?: phrase.length
        return phrase.substring(start, end).trim(' ', ',', ':', '—', '–')
    }

    // Источник и действие могут стоять в любом порядке перед паузой, отделяющей вопрос.
    fun webQuestion(text: String): Pair<String, String>? {
        if (!webMedium.containsMatchIn(text) || personal.containsMatchIn(text)) return null
        val phrase = form(text)?.text?.replaceFirst(opening, "") ?: return null
        val comma = phrase.indexOf(',')
        if (comma < 0) return null
        val lead = phrase.substring(0, comma)
        val action = Form(lead)
        if (!webMedium.containsMatchIn(lead) || !action.matches(searchVerb) || action.has("не", "ли", "если") ||
            !(action.hasPoliteVerb() || action.request || action.words.any { searchVerb.matches(it) && !it.endsWith("ть") })
        ) return null
        return phrase.substring(comma + 1).trim().takeIf(questionFind::containsMatchIn)?.let { lead to it.trimEnd('?') }
    }

    private fun buildQuery(
        topic: String, period: String?, source: WebFeedSource? = null, news: Boolean = true,
    ): String = listOfNotNull("новости".takeIf { news }, topic.takeIf { it.isNotBlank() },
        source?.let { "из ${it.name}" }, period).joinToString(" ")
}
