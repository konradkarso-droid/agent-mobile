package com.uroboros.gate

import com.uroboros.llm.ChatLine
import com.uroboros.memory.SentenceKind
import com.uroboros.memory.Sentences
import com.uroboros.memory.nav.AddressSorter
import com.uroboros.memory.nav.AddressSorter.Ring
import com.uroboros.memory.nav.AddressSorter.Sign
import com.uroboros.memory.nav.LemmaDictionary
import com.uroboros.memory.nav.LemmaHolder
import com.uroboros.memory.nav.Meaning
import com.uroboros.memory.nav.PersonKey
import com.uroboros.memory.nav.Place
import com.uroboros.memory.nav.SemanticFeatures
import com.uroboros.memory.nav.WindowMap
import com.uroboros.util.TextFold

/**
 * Адресат в группе. Сначала проверяются ключи канала, затем обмен репликами.
 * Доказательство поправки автора остаётся в самой
 * ленте — исходная реплика, наш служебный переспрос и прямой ответ её автора.
 * Если часть цепочки ушла из окна, возвращаемся к обычной сортировке.
 * Имя из пояснения не создаёт персону и не заменяет ключ из Telegram.
 */
internal object ChatAddress {
    // Пробные границы давности. Окно действует дополнительно к сроку.
    const val WINDOW = 64
    private const val RESPONSE = "Ответ на сообщение №"
    private const val PENDING = "До уточнения только в ленте. "
    private const val ASK = "Уточнение адресата сообщения №"
    private const val CONFIRMED = "Автор подтвердил обращение в ответе на переспрос №"
    private const val CLOSED = "Автор снял переспрос №"
    private const val CORRECTION = "Автор уточнил адресата в ответе на переспрос №"
    private const val DAY = 24 * 60 * 60_000L
    private val other = Regex(
        """(?:(?:не|нет)[, ]+)?(?:это )?(?:не тебе|не к тебе|я (?:не тебе|другому|другой) (?:ответила?|отвечала?|писала?))"""
    )
    private val named = Regex(
        """(?:[Нн]е|[Нн]ет),\s+(?:это )?я [А-ЯЁ][а-яё-]+(?: [А-ЯЁ][а-яё-]+)? (?:ответила?|отвечала?|писала?)"""
    )

    fun askReason(messageId: Long): String? = if (messageId > 0) "$ASK$messageId" else null

    fun responseReason(messageId: Long): String? = if (messageId > 0) "$RESPONSE$messageId" else null
    fun explicitDenial(text: String): Boolean =
        rejects(text) && TextFold.fold(text).contains("тебе") && '?' !in text

    data class Withdrawal(val source: ChatLine, val turn: ChatLine, val response: ChatLine?) {
        // После «Да, тебе» и затем «Не тебе» ранний переспрос остаётся
        // закрыт. Иначе ещё одно «Да» снова запишет исходный текст.
        val reason: String get() = turn.reason?.takeIf { isConfirmation(it) }
            ?.replaceFirst(CONFIRMED, CORRECTION) ?: "Автор уточнил адресата"
    }

    /** Позднее «не тебе» принимаем только от автора в ответ на своё
     * сообщение, для которого ещё видна вся проверенная цепочка. */
    fun withdrawal(w: TgWords.Words, self: AddressSorter.Self, repliedId: Long?,
                   recent: List<ChatLine>): Withdrawal? {
        if (w.place != Place.GROUP || w.senderIsBot || w.message.replyTo != self.key ||
            w.messageId <= 0 || repliedId == null || repliedId <= 0 || !explicitDenial(w.message.text)) return null
        val rows = recent.take(WINDOW).filter {
            it.chat == w.chat.id && it.thread == w.thread && it.place == w.place.name
        }
        val author = w.message.sender.id
        val reply = rows.singleOrNull { it.messageId == repliedId } ?: return null
        if (!reply.isAgent || reply.sender != self.key.id || reply.replyTo != author ||
            w.atMs - reply.at !in -999L..ChatReply.STALE_MS) return null
        val ask = reply.reason?.startsWith(ASK) == true && reply.text == ChatReply.ASK_TEXT
        val turn = if (ask) rows.singleOrNull { it.id > reply.id && it.reason == "$CONFIRMED$repliedId" }
        else {
            val id = reply.reason?.takeIf { it.startsWith(RESPONSE) }?.removePrefix(RESPONSE)?.toLongOrNull() ?: return null
            rows.singleOrNull { it.id < reply.id && it.messageId == id }
        } ?: return null
        if (turn.isAgent || turn.isBot || turn.sender != author || turn.ring != Ring.TO_AGENT.name ||
            turn.messageId <= 0 || turn.at > w.atMs + 999 || turn.taskBot != null) return null
        val source = if (isConfirmation(turn.reason))
            confirmedSource(turn, rows.filter { it.id < turn.id }) ?: return null else turn
        val response = if (!ask) reply else rows.singleOrNull { it.isAgent && it.sender == self.key.id &&
            it.replyTo == author && it.id > turn.id && it.reason == responseReason(turn.messageId) }
        return Withdrawal(source, turn, response)
    }

    private fun accepts(text: String): Boolean =
        TextFold.fold(text.trim().trimEnd('.', '!', '…', ')').trimEnd()) in
            setOf("да", "да, тебе", "да тебе", "тебе", "да, это тебе", "это тебе", "yes", "yes, to you")

    private fun rejects(text: String): Boolean {
        val phrase = text.trim().trimEnd('.', '!', '…', ')').trimEnd()
        val s = TextFold.fold(phrase)
        return s == "нет" || other.matches(s) ||
            (named.matches(phrase) && " тебе " !in s && " вам " !in s)
    }

    // Уточнение с пояснением гасит ответ, но не даёт права отзывать записи
    // из памяти. Для отзыва остаётся строгая проверка explicitDenial.
    private val smile = Regex("""[\p{So}\p{Sk}\uFE0F\u200D]+""")
    private val denial = Regex("""^(?:нет[, ]+)?(?:это )?(?:вопрос )?не (?:к )?тебе(?:$|\s*[.!…)]+|,\s*а\s+)""")
    private val noAnswer = Regex("""(?:^|[.!…\n])\s*(?:от тебя ответа|тебе отвечать) не (?:нужно|надо)$""")
    private val secondPerson = Regex("""\b(?:ты|тебе|тебя|тобой)\b""")

    private enum class Decline { ADDRESS, ANSWER }

    private fun decline(text: String): Decline? {
        if (text.any { it in "?？«»\"<>" }) return null
        val s = smile.replace(TextFold.fold(text), ".").trimStart()
            .trimEnd { it.isWhitespace() || it in ".!…)" }
        if (noAnswer.containsMatchIn(s)) return Decline.ANSWER
        val start = denial.find(s) ?: return null
        val rest = s.substring(start.range.last + 1).trim()
        // «Не тебе. А ты скажи…» открывает новый обмен.
        if (secondPerson.containsMatchIn(rest)) return null
        for (sentence in Sentences.split(rest)) {
            val kind = SentenceKind.of(sentence).kind
            if (kind == SentenceKind.Kind.REQUEST || kind == SentenceKind.Kind.QUESTION) return null
        }
        return Decline.ADDRESS
    }

    // Пробное окно для короткого продолжения. Дальше действуют только признаки самой реплики.
    private const val TURNS = 4
    private const val FOLLOW_MS = 3 * 60_000L
    private val firstWord = Regex("""^\s*([\p{L}-]+)(?=\s|$|[,!.?…])""")
    private val shortQuestion = Regex(
        """(?:(?:а|и|ну|тогда) )?(?:(?:почему|зачем|как)(?: именно| так)?|откуда|что (?:дальше|потом|теперь)|""" +
            """дальше|(?:можно )?подробнее|в смысле|это надолго|что это значит|сколько это (?:стоит|займет)|""" +
            """как это (?:исправить|понять|проверить|сделать|объяснить)|why|how|what next|how so)"""
    )
    private val toGroup = Regex("""^(?:(?:а|ну) )?(?:кто[- ](?:нибудь|то)|кто из вас|ребята|друзья|коллеги|народ|всем|anyone|everyone|guys)\b""")
    private val vocative = Regex("""^(?:[АаИи]\s+)?([\p{L}-]+)\s*[,!]""")
    private val polite = Regex("""\b(?:спасибо|благодарю|thanks|thank you)\b""")
    private val fillers = Regex("""\b(?:все|очень|большое|огромное|ребята|друзья)\b""")
    private val word = Regex("""[\p{L}-]+""")

    private fun closing(text: String): Boolean {
        if ('?' in text || !polite.containsMatchIn(text)) return false
        val rest = fillers.replace(text, " ").replace("thank you", "спасибо").replace("thanks", "спасибо")
        return SentenceKind.of(rest).kind == SentenceKind.Kind.SOCIAL
    }

    /** Другого человека может звать и автор, которому мы только что ответили.
     * Имя даёт повод уступить, но не присвоить кому-либо ключ или разрешения. */
    private fun callsAnother(text: String, rows: List<ChatLine>, dictionary: LemmaDictionary?): Boolean {
        if (toGroup.containsMatchIn(TextFold.fold(text))) return true
        val lead = vocative.find(text)?.groupValues?.get(1) ?: return false
        val name = TextFold.fold(lead)
        return rows.any { !it.isAgent && nameOf(it.name) == name } ||
            (lead.first().isUpperCase() && !dictionary?.nameForms(name).isNullOrEmpty())
    }

    private val acknowledgement = Regex("""(?:да|нет|верно|точно|согласен|согласна|yes|no)""")

    private fun nameOf(name: String?) = name?.let { firstWord.find(it)?.groupValues?.get(1) }?.let(TextFold::fold)

    /** Две формы, объявленные владельцем, конфликтуют лишь на уровне букв.
     * Используем это только при ответе конкретному человеку с известным именем.
     * Самому человеку никаких дополнительных имён не присваиваем. */
    private fun matchesRecipient(form: String, name: String?, self: AddressSorter.Self): Boolean {
        val first = nameOf(name) ?: return false
        return first == form || self.names.any { TextFold.fold(it.trim()) == first }
    }

    /** Только координаты текущей ветки. Порядок задаёт лента, не время телефона собеседника. */
    suspend fun resolve(
        w: TgWords.Words, self: AddressSorter.Self, repliedId: Long?, conversation: Boolean,
        dictionary: LemmaDictionary? = LemmaHolder.loaded, meaning: SemanticFeatures? = SemanticFeatures.available(),
        recent: suspend (Int) -> List<ChatLine>,
    ): AddressSorter.Route {
        val m = w.message
        if (m.place != Place.GROUP || m.sender == self.key) return AddressSorter.sort(m, self)
        val explicit = m.replyTo != null || m.mentions.isNotEmpty() || m.textMentions.isNotEmpty() ||
            m.commands.isNotEmpty()
        if (explicit) {
            val route = AddressSorter.sort(m, self)
            // Упоминание учётной записи агента и ответ ему имеют приоритет.
            val named = nameOf(w.namedPeer)
            if (named != null && Sign.MENTION !in route.channel && Sign.REPLY_TO_ME !in route.channel &&
                named == AddressSorter.singleAddress(m.text, self.names))
                return route.copy(ring = Ring.GENERAL, reason = "имя в сообщении привязано к другому участнику")
            return refine(w, self, repliedId, route) { recent(WINDOW) }
        }

        val rows = recent(TURNS).take(TURNS).takeWhile {
            it.chat == w.chat.id && it.thread == w.thread && it.place == Place.GROUP.name &&
                w.atMs > 0 && it.at > 0 && w.atMs - it.at in -999L..FOLLOW_MS
        }
        val last = rows.firstOrNull() ?: return AddressSorter.sort(m, self)
        val prior = AddressSorter.Prior(PersonKey(last.sender),
            Ring.entries.firstOrNull { it.name == last.ring }, last.replyTo?.let(::PersonKey))
        val route = AddressSorter.sort(m, self, prior)
        if (!conversation || w.senderIsBot) return route
        return continueTalk(w, self, route, rows, dictionary, meaning)
    }

    /** Первая доска проверяет связь с предыдущим ответом, вторая ищет конкурирующую
     * реплику. Перехват возможен только по словам и участникам этой ветки.
     * Знак вопроса или совпадение темы сами по себе не назначают собеседника. */
    private fun continueTalk(
        w: TgWords.Words, self: AddressSorter.Self, route: AddressSorter.Route, rows: List<ChatLine>,
        dictionary: LemmaDictionary?, meaning: SemanticFeatures?,
    ): AddressSorter.Route {
        val m = w.message
        val last = rows.first()
        val author = m.sender.id
        val text = m.text.trim()
        val phrase = TextFold.fold(text).trimEnd('!', '?', '.', '…').trim()
        val mine = last.isAgent && last.sender == self.key.id && last.replyTo == author
        fun quiet(why: String) = route.copy(ring = Ring.GENERAL, reason = why)
        fun answer(why: String) = route.copy(ring = Ring.TO_AGENT, reason = why)
        if (mine && last.text == ChatReply.ASK_TEXT && last.reason?.startsWith(ASK) == true) {
            // Отказ без прямого ответа гасит переспрос, но не учит на будущее.
            if (rejects(text) || decline(text) != null) return quiet("$CLOSED${last.messageId}")
            if (accepts(text)) {
                // «Да» в общей ленте может относиться к другой теме. Без ответа
                // Telegram принимаем только явное «тебе» сразу за переспросом.
                if (phrase !in setOf("да", "yes") && last.messageId > 0 && w.messageId > 0 &&
                    original(last, rows) != null)
                    return answer("$CONFIRMED${last.messageId}")
                return quiet("нет привязки ответа к переспросу")
            }
            return if (route.ring == Ring.DOUBTFUL) quiet("не повторяю только что заданный переспрос") else route
        }
        if (route.ring == Ring.ABOUT_AGENT || text.isEmpty() || text.any { it in "«»\"@<>`" }) return route
        if (AddressSorter.Guess.NAME_ADDRESS in route.text) {
            if (last.isAgent || last.isBot || last.sender == author || last.replyTo != author) return route
            val form = AddressSorter.singleAddress(text, self.names) ?: return route
            if (nameOf(last.name) != form) return route
            val rest = word.replace(TextFold.fold(text)) { if (it.value == form) " " else it.value }
            return if (closing(rest) || sameTopic(rest, last.text, dictionary, meaning, self.names))
                quiet("продолжение ответа участника с тем же именем") else route
        }
        if (!mine && route.ring == Ring.GENERAL && !text.endsWith('?')) return route
        if (callsAnother(text, rows, dictionary)) return quiet("обращение к другому человеку или ко всей группе")
        if (mine && closing(TextFold.fold(text))) return quiet("благодарность после моего ответа")
        if (mine && '?' !in text && acknowledgement.matches(phrase) && last.text.trimEnd().endsWith('?'))
            return answer("короткий ответ на мой вопрос этому собеседнику")
        if (route.ring == Ring.TO_AGENT) return route
        val question = SentenceKind.of(text).isSureQuestion
        if (mine && shortQuestion.matches(phrase) && (question || phrase.startsWith("а ")))
            return answer("короткое продолжение моего ответа этому собеседнику")
        // Пробный предел длины вопроса, для которого ищем продолжение по теме.
        if (!question || text.length > 300) return route
        // Через чужие реплики связь восстанавливается лишь при явном продолжении темы.
        val index = rows.indexOfFirst { it.isAgent || it.sender == author || it.replyTo == author }
        if (index < 0) return route
        val anchor = rows[index]
        if (!anchor.isAgent || anchor.sender != self.key.id || anchor.replyTo != author ||
            anchor.text == ChatReply.ASK_TEXT) return route
        if (index > 0 && !phrase.startsWith("а ") && !phrase.startsWith("тогда ")) return route
        if (!sameTopic(text, anchor.text, dictionary, meaning, self.names)) return route
        if (rows.take(index).any { sameTopic(text, it.text, dictionary, meaning, self.names) })
            return quiet("вопрос подходит и к более свежей чужой реплике")
        return answer("продолжение темы моего ответа тому же собеседнику")
    }

    // Пробные пределы цены. Словарь и векторы берём лишь из уже загруженных.
    private fun sameTopic(
        question: String, reply: String, dictionary: LemmaDictionary?, meaning: SemanticFeatures?, names: List<String>,
    ): Boolean {
        val skip = names.map(TextFold::fold).toSet() + SentenceKind.QUESTION_WORDS
        fun terms(s: String) = WindowMap.topicWords(s.take(600), dictionary)
            .mapNotNull { it.singleOrNull() }.filterNot { it in skip }.take(12)
        val left = terms(question)
        if (left.isEmpty()) return false
        val right = terms(reply)
        if (left.any { it in right }) return true
        if (meaning == null || right.isEmpty()) return false
        val candidates = meaning.words(right).filter { it.noun }
        return meaning.words(left).any { it.noun && meaning.matches(it, candidates, Meaning.NOUN_CLOSE) }
    }

    /** В старых строках мог остаться адрес ссылки, который в память не идёт.
     * Помечаем только строки, прошедшие обычную очистку входа. */
    fun pending(line: ChatLine, plain: String): ChatLine =
        if (line.ring == Ring.DOUBTFUL.name)
            line.copy(reason = PENDING + line.reason.orEmpty(), text = plain)
        else line

    fun isConfirmation(reason: String?): Boolean = reason?.startsWith(CONFIRMED) == true

    /** Номер берётся только из служебной причины, которую записал код отправки.
     * Порядок проверяется по строкам ленты. Время Telegram округлено до секунды. */
    private fun original(ask: ChatLine, lines: List<ChatLine>): ChatLine? {
        val id = ask.reason?.takeIf { it.startsWith(ASK) }?.removePrefix(ASK)?.toLongOrNull() ?: return null
        if (id <= 0 || !ask.isAgent || ask.text != ChatReply.ASK_TEXT || ask.at <= 0) return null
        return lines.singleOrNull { it.messageId == id }?.takeIf {
            !it.isAgent && it.sender == ask.replyTo && it.ring == Ring.DOUBTFUL.name &&
                it.reason?.startsWith(PENDING) == true && it.text.isNotBlank() &&
                it.id < ask.id && it.at > 0 && ask.at - it.at in -999L..ChatReply.STALE_MS
        }
    }

    /** Одна и та же цепочка для записи и для ответа после перезапуска.
     * В ленте сохраняется само «да». Текст исходной реплики берём по связи
     * на время хода, без второй копии и без повторного запуска поручений. */
    fun confirmedSource(note: ChatLine, recent: List<ChatLine>): ChatLine? {
        val askId = note.reason?.takeIf { it.startsWith(CONFIRMED) }
            ?.removePrefix(CONFIRMED)?.toLongOrNull() ?: return null
        if (askId <= 0 || note.place != Place.GROUP.name || note.isAgent ||
            note.ring != Ring.TO_AGENT.name || !accepts(note.text)) return null
        val rows = recent.take(WINDOW).filter {
            it.chat == note.chat && it.thread == note.thread && it.place == note.place
        }
        val ask = rows.singleOrNull { it.messageId == askId } ?: return null
        if (ask.replyTo != note.sender || ask.id >= note.id ||
            note.at - ask.at !in -999L..ChatReply.STALE_MS) return null
        if (note.replyTo != null) {
            if (ask.sender != note.replyTo) return null
        } else if (rows.firstOrNull() != ask || note.at - ask.at > FOLLOW_MS) return null
        return original(ask, rows)
    }

    /** Длинное окно нужно только при конфликте имени с каналом или при уточнении. */
    suspend fun refine(
        w: TgWords.Words, self: AddressSorter.Self, repliedId: Long?, route: AddressSorter.Route,
        recent: suspend () -> List<ChatLine>,
    ): AddressSorter.Route {
        val m = w.message
        val recipient = m.replyTo ?: return route
        if (m.place != Place.GROUP || m.sender == self.key || m.commands.isNotEmpty()) return route
        // В пояснении может быть @имя другого участника. Явный вызов
        // нашей учётной записи остаётся сильнее догадки по тексту.
        val toMe = route.channel == listOf(Sign.REPLY_TO_ME)
        val declined = if (toMe && !w.senderIsBot) decline(m.text) else null
        if (declined == null && (m.mentions.isNotEmpty() || m.textMentions.isNotEmpty())) return route
        fun quiet(why: String) = route.copy(ring = Ring.GENERAL, reason = why)
        // «Не тебе» требует привязки к переспросу. Явное «от тебя ответа
        // не нужно» действует и после заглушки, которой в ленте нет.
        val fallback = if (declined == Decline.ANSWER) quiet("автор указал, что ответ не нужен") else route
        val clarification = toMe && repliedId != null && repliedId > 0 &&
            (declined != null || rejects(m.text) || accepts(m.text))
        val conflict = route.ring == Ring.DOUBTFUL && route.channel == listOf(Sign.REPLY_TO_OTHER) &&
            AddressSorter.Guess.NAME_ADDRESS in route.text
        if (!clarification && !conflict) return fallback
        val address = if (conflict) AddressSorter.singleAddress(m.text, self.names) ?: return route else null
        // Имя проверяется только у получателя с ключом, указанным Telegram.
        val exactReply = repliedId != null && repliedId > 0 && recipient != m.sender
        fun toPeer() = route.copy(ring = Ring.GENERAL, reason = "ответ участнику с тем же именем")
        if (exactReply && address != null && matchesRecipient(address, w.recipientName, self)) return toPeer()
        val lines = recent().take(WINDOW).filter {
            it.chat == w.chat.id && it.thread == w.thread && it.place == Place.GROUP.name
        }
        fun question(id: Long) = lines.singleOrNull {
            it.messageId == id && it.isAgent && it.sender == self.key.id && it.replyTo == m.sender.id &&
                it.text == ChatReply.ASK_TEXT && it.reason?.startsWith(ASK) == true
        }
        if (clarification) {
            val ask = lines.singleOrNull { it.messageId == repliedId } ?: return fallback
            if (!ask.isAgent || ask.sender != self.key.id || ask.text != ChatReply.ASK_TEXT ||
                ask.reason?.startsWith(ASK) != true) return fallback
            if (ask.replyTo != m.sender.id) return quiet("переспрос был другому участнику")
            if (w.atMs - ask.at !in -999L..ChatReply.STALE_MS)
                return quiet("срок переспроса истёк")
            if (lines.any { it.id > ask.id && !it.isAgent && it.sender == m.sender.id &&
                    (it.reason == "$CORRECTION$repliedId" || it.reason == "$CLOSED$repliedId" ||
                        it.reason == "$CONFIRMED$repliedId") })
                return quiet("этот переспрос уже закрыт")
            if (rejects(m.text)) return quiet("$CORRECTION$repliedId")
            if (declined != null) return quiet("$CLOSED$repliedId")
            if (w.messageId <= 0 || original(ask, lines) == null)
                return quiet("нет исходной реплики в окне уточнения")
            return route.copy(reason = "$CONFIRMED$repliedId")
        }

        val form = address ?: return route
        if (exactReply && w.recipientName == null) {
            val peer = lines.singleOrNull { it.messageId == repliedId && it.sender == recipient.id &&
                !it.isAgent && !it.isBot }
            if (matchesRecipient(form, peer?.name, self)) return toPeer()
        }
        for (note in lines) {
            if (note.isAgent || note.sender != m.sender.id || note.replyTo != self.key.id ||
                note.ring != Ring.GENERAL.name || w.atMs - note.at !in 0..DAY) continue
            val askId = note.reason?.takeIf { it.startsWith(CORRECTION) }
                ?.removePrefix(CORRECTION)?.toLongOrNull() ?: continue
            val ask = question(askId) ?: continue
            val originalId = ask.reason?.removePrefix(ASK)?.toLongOrNull() ?: continue
            val original = lines.singleOrNull { !it.isAgent && it.messageId == originalId &&
                it.sender == m.sender.id && it.replyTo == recipient.id && it.ring == Ring.DOUBTFUL.name } ?: continue
            if (original.id < ask.id && ask.id < note.id &&
                AddressSorter.singleAddress(original.text, self.names) == form)
                return route.copy(ring = Ring.GENERAL, reason = "Тот же автор так обращался к другому участнику в этой ветке")
        }
        return route
    }
}
