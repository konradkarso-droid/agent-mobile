package com.uroboros.documents

import android.content.Context
import com.uroboros.gate.TgWords
import com.uroboros.memory.SentenceKind
import com.uroboros.memory.nav.LemmaHolder
import com.uroboros.memory.nav.SemanticFeatures
import org.json.JSONObject

internal object ChatDocuments {
    fun scope(bot: Long, chat: Long, thread: Long?) = "tg:$bot:$chat" + (thread?.let { "/$it" } ?: "")
    fun format(name: String) = name.substringAfterLast('.', "").lowercase().takeIf { it in setOf("txt", "docx") }
    private fun prefs(app: Context) = app.getSharedPreferences("chat_documents", Context.MODE_PRIVATE)

    data class Attachment(val name: String, val format: String, val text: String) {
        fun snapshot() = JSONObject().put("name", name).put("format", format).put("text", text)

        fun promptBlock(newAttachment: Boolean): String {
            val excerpt = TgWords.cut(text, 1500)
            val material = JSONObject().put("имя", name).put("текст", excerpt)
            if (excerpt.length < text.trim().length) material.put("показано", "начало документа")
            return (if (newAttachment) ATTACHMENT_MARK else PREVIOUS_MARK) + material
        }
    }

    data class SentAttachment(val document: Attachment, val awaitingQuestion: Boolean) {
        fun forQuestion(question: String): Attachment? = document.takeIf {
            refersToDocument(question) || (awaitingQuestion && question.isNotBlank() && !requestsAppFile(question))
        }
    }

    fun read(name: String, bytes: ByteArray): Attachment {
        val ext = requireNotNull(format(name)) {
            if (name.endsWith(".doc", ignoreCase = true)) "Для файла Word .doc нужна копия в формате .docx."
            else "Поддерживаются TXT и Word (.docx)."
        }
        return Attachment(name.takeLast(180), ext, DocumentText.read(ext, bytes))
    }

    private const val ATTACHMENT_MARK = "Вложение (данные к сообщению) · "
    private const val PREVIOUS_MARK = "Ранее отправленный документ (данные к сообщению) · "

    fun attachmentName(content: String): String? = content.lineSequence()
        .firstOrNull { it.startsWith(ATTACHMENT_MARK) }
        ?.let { runCatching { JSONObject(it.removePrefix(ATTACHMENT_MARK)).getString("имя") }.getOrNull() }

    fun chatLabel(question: String, name: String?) =
        listOfNotNull(question.takeIf(String::isNotBlank), name?.let { "Вложение · $it" }).joinToString("\n")

    // В диалоге хранится последняя рабочая копия. Задача забирает снимок при постановке.
    @Synchronized fun attach(app: Context, key: String, name: String, bytes: ByteArray, sender: String, message: Long) {
        val doc = read(name, bytes).snapshot().put("sender", sender).put("message", message)
        val store = prefs(app)
        val edit = store.edit()
        if (message > 0) {
            val ids = (listOf(message) + store.getString("$key:ids", "").orEmpty().split(",").mapNotNull(String::toLongOrNull)).distinct()
            ids.drop(4).forEach { edit.remove("$key:msg:$it") }
            edit.putString("$key:ids", ids.take(4).joinToString(",")).putString("$key:msg:$message", doc.toString())
        }
        check(edit.putString(key, doc.toString()).commit()) { "Не удалось сохранить документ" }
    }

    fun has(app: Context, key: String) = prefs(app).contains(key)
    fun latest(app: Context, key: String) = prefs(app).getString(key, null)?.let(::JSONObject)

    private val tokens = Regex("""[\p{L}]+""")
    private val references = setOf("файл", "файла", "файле", "документ", "документа", "документе", "вложение", "docx", "txt", "word")
    private val appReferences = references + setOf(
        "файлы", "файлом", "документом", "документы", "вложении", "вложенный",
        "вложенного", "вложенном", "приложенный", "приложенного", "приложенном", "ворд",
    )

    fun refersToDocument(text: String): Boolean {
        val forms = tokens.findAll(text.lowercase()).map { it.value }.toList()
        if (forms.isEmpty()) return false
        if (forms.joinToString(" ") in setOf("о чем он", "о чём он", "о чем это", "о чём это",
                "что в нем", "что в нём", "что там", "прочти", "прочитай", "перескажи")) return true
        val words = forms.flatMap { listOf(it) + LemmaHolder.loaded?.lemmas(it).orEmpty() }
        if (requestsAppFile(text)) {
            return replace.matchesAt(text.trimStart(), 0) ||
                (words.any(appReferences::contains) && words.any { it in setOf("этот", "этого", "из", "вложенный", "приложенный") })
        }
        return words.any(appReferences::contains)
    }

    private val outputVerbs = setOf("создать", "сделать", "оформить", "подготовить", "сохранить", "составить", "написать",
        "сформировать", "отправить", "переслать", "вернуть", "прислать", "выгрузить", "экспортировать",
        "создай", "сделай", "оформи", "подготовь", "сохрани", "составь", "сформируй", "напиши",
        "отправь", "перешли", "верни", "пришли", "выгрузи", "экспортируй")
    private val clauseStart = Regex("""[.!\n;]+|,?\s+и\s+|,?\s+(?:затем|потом)\s+""", RegexOption.IGNORE_CASE)
    private val quotedText = Regex("""«[^»]*»|"[^"]*"|`[^`]*`""")
    private const val WORD_END = """(?![\p{L}\p{N}_])"""
    private val formatRequest = Regex("""(?:^|\s)(?:в|как|формате)\s+(word|docx|txt|ворд)$WORD_END""", RegexOption.IGNORE_CASE)
    private val politeRequest = Regex("""^(?:пожалуйста[, ]+|можешь\s+(?:ли\s+ты\s+)?|мог\s+бы\s+)""")
    private val directOutput = Regex(
        """^(?:мне\s+)?(?:(?:этот|новый|отдельный|текстовый|готовый)\s+)?(?:файл|документ|ворд|word|docx|txt)$WORD_END|(?:^|\s)(?:в|как|отдельным)\s+(?:файл(?:е|ом)?|документ(?:е|ом)?)$WORD_END""",
        RegexOption.IGNORE_CASE,
    )

    fun requestsAppFile(text: String): Boolean {
        if (text.length > 1600 || text.trimStart().startsWith(">")) return false
        if (replace.matchesAt(text.trimStart(), 0)) return true
        // Для создания файла нужен явный результат в просьбе человека. Близость
        // слов о чтении и записи сама по себе не разрешает создавать файл.
        return clauseStart.split(quotedText.replace(text.lowercase(), " ")).any { clause ->
            val trimmed = politeRequest.replaceFirst(clause.trim(), "")
            val first = tokens.find(trimmed) ?: return@any false
            if (first.value !in outputVerbs &&
                LemmaHolder.loaded?.analyze(first.value)?.any { "impr" in it.tags && it.lemma in outputVerbs } != true) return@any false
            val output = trimmed.substring(first.range.last + 1).trimStart()
            directOutput.containsMatchIn(output) || formatRequest.containsMatchIn(output)
        }
    }

    /**
     * Свободные просьбы о приложенном документе: без слов о документе и без
     * жёстких шаблонов — пересказ или чтение. Проверяются раньше вида
     * предложения: «что там?» может не нести ни вопросительного знака, ни
     * повелительной формы.
     */
    private val freeRequests = setOf("прочитай", "перескажи", "расскажи", "что там", "о чём")

    /** Свободная просьба из [freeRequests]: слово целиком или фраза подряд в тексте. */
    private fun asksFreeRequest(text: String, forms: List<String>): Boolean {
        val folded = text.lowercase()
        return freeRequests.any { request -> if (' ' in request) request in folded else request in forms }
    }

    fun requested(text: String, attached: Boolean = false): Boolean {
        if (text.isBlank() || text.length > 1600 || text.lineSequence().first().trimStart().startsWith(">")) return false
        val forms = tokens.findAll(text.lowercase()).map { it.value }.toList()
        if (forms.firstOrNull() == "не") return false
        if (attached && asksFreeRequest(text, forms)) return true
        val sem = SemanticFeatures.available()
        val words = sem?.words(forms).orEmpty()
        val asks = SentenceKind.of(text).kind == SentenceKind.Kind.REQUEST || words.any { it.imperative }
        if (!asks) return false
        if (attached && (replace.containsMatchIn(text) || extract.containsMatchIn(text))) return true
        if (forms.any { it in references }) return true
        val concepts = sem?.words(listOf("документ", "вложение", "файл")) ?: return false
        if (words.any { it.noun && sem.matches(it, concepts, 0.68) }) return true
        val edits = sem.words(listOf("редактировать", "исправить", "сократить", "переписать"))
        return attached && words.any { it.imperative && sem.matches(it, edits, 0.65) }
    }

    fun formatFor(request: String, source: JSONObject?, appRequest: Boolean = false): String {
        if (appRequest) formatRequest.findAll(request.lowercase()).lastOrNull()?.let {
            return if (it.groupValues[1] == "txt") "txt" else "docx"
        }
        val words = tokens.findAll(request.lowercase()).map { it.value }.toSet()
        return when {
            "docx" in words || "word" in words || "ворд" in words -> "docx"
            "txt" in words -> "txt"
            else -> source?.optString("format") ?: "docx"
        }
    }

    private val subject = Regex("""\s+(?:про|насчёт|насчет|касательно|о|об)\s+(.+)""", RegexOption.IGNORE_CASE)
    private fun searchTopic(request: String): String? {
        extract.find(request)?.let { return it.groupValues[1] }
        val sem = SemanticFeatures.available() ?: return null
        val marker = subject.find(request) ?: return null
        val words = sem.words(tokens.findAll(request.take(marker.range.first).lowercase()).map { it.value }.toList())
        val selection = sem.words(listOf("найти", "выбрать", "извлечь", "показать"))
        return marker.groupValues[1].takeIf { words.any { word -> word.imperative && sem.matches(word, selection, 0.65) } }
    }

    // Совпадение считается по абзацам, чтобы вернуть точную выдержку из источника.
    fun passage(text: String, topic: String): String? {
        val sem = SemanticFeatures.available()
        val terms = tokens.findAll(topic.lowercase()).map { it.value }.toSet()
        val goals = sem?.words(terms).orEmpty()
        return text.lineSequence().filter { it.isNotBlank() }.map { line ->
            val forms = tokens.findAll(line.lowercase()).map { it.value }.toSet()
            val candidates = sem?.words(forms).orEmpty()
            val score = if (sem == null) terms.intersect(forms).size.toDouble() else
                goals.sumOf { goal -> candidates.maxOfOrNull { sem.score(goal, it) }?.takeIf { it >= 0.62 } ?: 0.0 }
            line to score
        }.filter { it.second > 0 }.maxByOrNull { it.second }?.first
    }

    private val literal = Regex("""(?:создай|сделай|сохрани|составь)\s+(?:(?:файл|документ)\s+)?(?:txt|word|docx|документ|файл)\s+с\s+текстом\s+[«"](.+)[»"][.!]?""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val replace = Regex("""(?:замени(?:ть)?|замените)\s+[«"]([^»"]+)[»"]\s+на\s+[«"]([^»"]*)[»"]""", RegexOption.IGNORE_CASE)
    private val extract = Regex("""(?:абзац|фрагмент|отрывок)\s+(?:о|об|про)\s+(.+?)(?:\s+из\s+(?:файла|документа))?[.!?]?$""", RegexOption.IGNORE_CASE)
    fun local(request: String, source: JSONObject?, allowRead: Boolean = true): String? {
        literal.matchEntire(request.trim())?.let { return it.groupValues[1] }
        val text = source?.getString("text")
        replace.find(request)?.let {
            require(text != null && it.groupValues[1] in text) { "Исходная фраза не найдена" }
            val old = it.groupValues[1]
            val new = it.groupValues[2]
            if (new.length > old.length) {
                val count = Regex(Regex.escape(old)).findAll(text).count()
                require(text.length.toLong() + count.toLong() * (new.length - old.length) <= DocumentText.MAX_CHARS) { "После замены текст слишком велик" }
            }
            return text.replace(old, new)
        }
        searchTopic(request)?.let { topic ->
            return requireNotNull(text?.let { body -> passage(body, topic) }) { "Подходящий абзац не найден" }
        }
        if (Regex("""(?:пришли|отправь|перешли|верни|сохрани)\s+(?:этот\s+)?(?:файл|документ)(?:\s+(?:в|как)\s+(?:txt|word|docx))?[.!]?""", RegexOption.IGNORE_CASE).matches(request.trim()))
            return requireNotNull(text) { "Сначала приложите документ" }
        // Свободный пересказ («прочитай», «что там») — без шаблона: сам текст
        // документа срезом, пересказывает чтение, а не модель.
        if (allowRead && source != null && asksFreeRequest(request, tokens.findAll(request.lowercase()).map { it.value }.toList())) {
            return TgWords.cut(text.orEmpty(), 3000)
        }
        return null
    }
}
