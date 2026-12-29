package com.uroboros.gate

import java.net.URLEncoder

/**
 * Bot API телеграма — всё, что не ходит в сеть: адреса, разбор ответов,
 * тело отправки файла, чистка токена из текста. Сеть — в `gate.link.TgHttp`.
 *
 * ОДИН АДРЕС. Канал Telegram ходит только к [HOST], и адрес собирается только
 * здесь ([methodUrl], [fileUrl]). Это граница кода, а не системы: разрешение
 * Android на интернет даёт любой адрес, и запретить другие оно не умеет.
 *
 * ТОКЕН В АДРЕСЕ. Bot API требует токен в пути запроса (`/bot<токен>/…`), а
 * текст ошибки сети в Java часто несёт адрес целиком. Поэтому любой текст,
 * который идёт на экран из сети, проходит [scrub]: токен — это весь бот, и
 * строка прибора, показанная или снятая с экрана, унесла бы его.
 *
 * ЧЕГО НЕ УМЕЕТ: не проверяет, что ответил именно телеграм, — это делает
 * HTTPS; из обновлений берёт только сообщения и их правку (`allowed_updates`
 * в [updatesUrl]); из сообщения — то, что нужно вратам и словам чата
 * ([TgWords]): текст, сущности, ответ на чьё, ветку, пересылку как признак;
 * читает подписи к документам.
 *
 * Чистый объект: ни сети, ни базы, ни Android.
 */
object GateBotApi {

    const val HOST = "api.telegram.org"

    /** Сколько сервер держит опрос без новостей, с. Объявленное число, не подобранное. */
    const val POLL_SECONDS = 50

    /** Пауза после обычного сбоя связи. Сервер может запросить более долгую. */
    const val PAUSE_FIRST_MS = 30_000L

    fun methodUrl(token: String, method: String) = "https://$HOST/bot$token/$method"

    fun fileUrl(token: String, path: String) = "https://$HOST/file/bot$token/$path"

    /** Опрос со сдвигом [offset]: только новые сообщения и их правки. */
    fun updatesUrl(token: String, offset: Long?): String {
        val allowed = URLEncoder.encode("[\"message\",\"edited_message\"]", "UTF-8")
        return methodUrl(token, "getUpdates") + "?timeout=$POLL_SECONDS&allowed_updates=$allowed" +
            (offset?.let { "&offset=$it" } ?: "")
    }

    fun getFileUrl(token: String, fileId: String) = methodUrl(token, "getFile") + "?file_id=" + URLEncoder.encode(fileId, "UTF-8")

    /** Вид токена у @BotFather: номер, двоеточие, хвост. Проверка от опечатки, не от подделки. */
    private val TOKEN = Regex("^[0-9]{5,}:[A-Za-z0-9_-]{30,}$")

    fun looksLikeToken(s: String) = TOKEN.matches(s)

    private val TOKEN_ANYWHERE = Regex("[0-9]{5,}:[A-Za-z0-9_-]{30,}")

    /** Текст без токена: и этого [token], и всего, что похоже на токен. */
    fun scrub(text: String, token: String?): String {
        var s = text
        if (!token.isNullOrEmpty()) s = s.replace(token, "‹токен›")
        return TOKEN_ANYWHERE.replace(s, "‹токен›")
    }

    // --- Ответы ---

    sealed class Reply {
        class Ok(val result: Any?) : Reply()

        /** [code] — `error_code` телеграма (409 — опрашивает кто-то ещё, 401 — токен не принят). */
        data class Error(val code: Int, val description: String, val retryAfterSeconds: Long? = null) : Reply() {
            val pauseMs: Long get() = maxOf(PAUSE_FIRST_MS, (retryAfterSeconds ?: 0L).coerceIn(0L, Long.MAX_VALUE / 1000) * 1000)
        }
    }

    /** Ответ телеграма целиком; не разобрался — ошибка с кодом HTTP [httpCode]. */
    fun reply(text: String, httpCode: Int): Reply {
        val o = try {
            TgJson.obj(TgJson.parse(text))
        } catch (e: TgJson.Malformed) {
            null
        } ?: return Reply.Error(httpCode, "ответ не JSON (HTTP $httpCode)")
        if (TgJson.bool(o["ok"]) == true) return Reply.Ok(o["result"])
        val code = TgJson.long(o["error_code"])?.toInt() ?: httpCode
        val retryAfter = TgJson.long(TgJson.obj(o["parameters"])?.get("retry_after"))
        return Reply.Error(code, TgJson.str(o["description"]) ?: "без описания", retryAfter)
    }

    /**
     * Кто я: номер бота, имя пользователя и видит ли он все сообщения групп
     * (`can_read_all_group_messages` — приватность выключена; null — телеграм не
     * сказал).
     */
    data class Me(val id: Long, val username: String?, val readsAllGroupMessages: Boolean? = null)

    fun me(result: Any?): Me? {
        val o = TgJson.obj(result) ?: return null
        val id = TgJson.long(o["id"]) ?: return null
        return Me(id, TgJson.str(o["username"]), TgJson.bool(o["can_read_all_group_messages"]))
    }

    /** Файл в сообщении: как скачать и какого он размера (null — телеграм не сказал). */
    data class Doc(val fileId: String, val size: Long?, val name: String? = null)

    /** Сущность текста (`entities`): вид и место в единицах UTF-16; [userId] — у `text_mention`, [url] — у `text_link`. */
    data class Entity(val type: String, val offset: Int, val length: Int, val userId: Long? = null, val url: String? = null)

    /**
     * Сообщение из обновления — то, что нужно вратам (до скачивания файла) и
     * словам чата ([TgWords]). Поля слов — с умолчаниями: вратам они не нужны.
     *
     * [replyToTopicRoot] — сообщение, на которое «ответ», — служебное создание
     * ветки форума (`forum_topic_created`): так телеграм помечает каждое
     * сообщение ветки, и ответом оно не является (см. [TgWords]).
     *
     * ВЛОЖЕНИЯ ЗВУКА. Голосовое ([voice]) и аудио ([audio]) — не документы:
     * телеграм присылает их отдельными полями, у голосового нет имени файла.
     * В врата (пакеты) они не идут — [needsFile] остаётся про документы; их
     * скачивает и меряет гейт отдельно (gate.link.GateLink + audio.Heard).
     */
    data class Message(
        val chatId: Long,
        val privateChat: Boolean,
        val fromId: Long?,
        val fromUsername: String?,
        val senderChatId: Long?,
        val edited: Boolean,
        val dateSec: Long,
        val doc: Doc?,
        val voice: Doc? = null,
        val audio: Doc? = null,
        val messageId: Long = 0,
        val chatType: String? = null,
        val chatTitle: String? = null,
        val threadId: Long? = null,
        val topicMessage: Boolean = false,
        val fromIsBot: Boolean = false,
        val fromFirstName: String? = null,
        val fromLastName: String? = null,
        val text: String? = null,
        val entities: List<Entity> = emptyList(),
        val replyToFromId: Long? = null,
        val replyToMessageId: Long? = null,
        val replyToTopicRoot: Boolean = false,
        val forwarded: Boolean = false,
        val replyToDocument: Boolean = false,
        val documentCaption: Boolean = false,
        // Только для сопоставления с обращением в этой конкретной реплике.
        val replyToFirstName: String? = null,
    ) {
        fun toTg(file: ByteArray?) = TgMessage(chatId, privateChat, fromId, senderChatId, edited, dateSec, file)
    }

    /** Обновление: номер (для сдвига опроса) и сообщение, если это оно. */
    data class Update(val id: Long, val message: Message?)

    fun updates(result: Any?): List<Update> = TgJson.list(result).orEmpty().mapNotNull { item ->
        val u = TgJson.obj(item) ?: return@mapNotNull null
        val id = TgJson.long(u["update_id"]) ?: return@mapNotNull null
        val edited = u["message"] == null && u["edited_message"] != null
        Update(id, message(TgJson.obj(u["message"] ?: u["edited_message"]), edited))
    }

    private fun message(m: Map<String, Any?>?, edited: Boolean): Message? {
        if (m == null) return null
        val chat = TgJson.obj(m["chat"]) ?: return null
        val chatId = TgJson.long(chat["id"]) ?: return null
        val from = TgJson.obj(m["from"])
        val doc = TgJson.obj(m["document"])?.let { d -> TgJson.str(d["file_id"])?.let { Doc(it, TgJson.long(d["file_size"]), TgJson.str(d["file_name"])) } }
        // Голосовое и аудио: поля телеграма (file_id/размер); длительность в
        // JSON телеграма объявлена, а не измерена — в строку ленты идёт своя
        // мера приборов (audio.Heard), это поле не читается.
        val voice = TgJson.obj(m["voice"])?.let { v -> TgJson.str(v["file_id"])?.let { Doc(it, TgJson.long(v["file_size"])) } }
        val audio = TgJson.obj(m["audio"])?.let { a -> TgJson.str(a["file_id"])?.let { Doc(it, TgJson.long(a["file_size"])) } }
        val reply = TgJson.obj(m["reply_to_message"])
        val recipient = reply?.let { TgJson.obj(it["from"]) }
        return Message(
            chatId = chatId,
            privateChat = TgJson.str(chat["type"]) == "private",
            fromId = from?.let { TgJson.long(it["id"]) },
            fromUsername = from?.let { TgJson.str(it["username"]) },
            senderChatId = TgJson.obj(m["sender_chat"])?.let { TgJson.long(it["id"]) },
            edited = edited,
            dateSec = TgJson.long(m["date"]) ?: 0L,
            doc = doc,
            voice = voice,
            audio = audio,
            messageId = TgJson.long(m["message_id"]) ?: 0L,
            chatType = TgJson.str(chat["type"]),
            chatTitle = TgJson.str(chat["title"]),
            threadId = TgJson.long(m["message_thread_id"]),
            topicMessage = TgJson.bool(m["is_topic_message"]) == true,
            fromIsBot = from?.let { TgJson.bool(it["is_bot"]) } == true,
            fromFirstName = from?.let { TgJson.str(it["first_name"]) },
            fromLastName = from?.let { TgJson.str(it["last_name"]) },
            // Подпись (caption) — слова человека при любом вложении: документ,
            // голосовое, аудио. Без подписи текста нет — строку ленты соберёт
            // гейт по вложению (gate.link.GateLink).
            text = TgJson.str(m["text"]) ?: (doc ?: voice ?: audio)?.let { TgJson.str(m["caption"]) },
            entities = TgJson.list(m["entities"] ?: m["caption_entities"]).orEmpty().mapNotNull { e -> entity(TgJson.obj(e)) },
            replyToFromId = recipient?.let { TgJson.long(it["id"]) },
            replyToFirstName = recipient?.takeIf {
                reply["sender_chat"] == null && TgJson.bool(it["is_bot"]) == false
            }?.let { TgJson.str(it["first_name"]) },
            replyToMessageId = reply?.let { TgJson.long(it["message_id"]) },
            replyToTopicRoot = reply?.containsKey("forum_topic_created") == true,
            replyToDocument = reply?.get("document") != null,
            documentCaption = doc != null && m["caption"] != null,
            forwarded = m["forward_origin"] != null || m["forward_from"] != null || m["forward_date"] != null,
        )
    }

    private fun entity(e: Map<String, Any?>?): Entity? {
        if (e == null) return null
        val type = TgJson.str(e["type"]) ?: return null
        val offset = TgJson.long(e["offset"])?.toInt() ?: return null
        val length = TgJson.long(e["length"])?.toInt() ?: return null
        return Entity(type, offset, length, TgJson.obj(e["user"])?.let { TgJson.long(it["id"]) }, TgJson.str(e["url"]))
    }

    /** Адресат вопроса определяется только по заголовку, без упоминаний в примере. */
    fun questionHeader(m: Message, header: String): Message {
        require(m.text.orEmpty().startsWith(header))
        return m.copy(doc = null, text = header, entities = m.entities.filter {
            it.offset >= 0 && it.length > 0 && it.offset <= header.length - it.length
        })
    }

    /**
     * Допуск обычных документов и звука до getFile. Служебный путь [needsFile] отделён.
     * Для чтения вложения нужны координаты Telegram. Имя в разговоре,
     * прежняя переписка и подпись пересылки из другой группы их не заменяют.
     */
    fun attachmentRefusal(m: Message, me: Me, ownerId: Long?): String? {
        val sender = m.fromId
        if (m.edited) return "правка сообщения"
        if (sender == null || sender <= 0 || sender == me.id || m.fromIsBot || m.senderChatId != null)
            return "нет личного отправителя"
        if (m.privateChat || m.chatType == "private") {
            return if (m.privateChat && m.chatType == "private" && m.chatId == sender && sender == ownerId)
                null else "в личке принимаю вложения только от владельца"
        }
        if (m.chatType != "group" && m.chatType != "supergroup") return "неизвестный вид чата"
        if (m.forwarded) return "пересланное сообщение в группе"
        val reply = m.replyToMessageId
        if (m.replyToFromId == me.id && reply != null && reply > 0 && !m.replyToTopicRoot &&
            !(m.topicMessage && reply == m.threadId)) return null
        val text = m.text.orEmpty()
        val mentioned = m.entities.any { e ->
            if (e.offset < 0 || e.length <= 0 || e.offset > text.length - e.length) return@any false
            when (e.type) {
                "text_mention" -> e.userId == me.id
                "mention" -> !me.username.isNullOrBlank() &&
                    text.substring(e.offset, e.offset + e.length).equals("@${me.username}", ignoreCase = true)
                else -> false
            }
        }
        return if (mentioned) null else "нет прямого ответа или упоминания бота в группе"
    }

    /**
     * Только закрытая от чата ветка протокола (docs/protokol, §1). Первое
     * знакомство не требует известного ключа. Имя файла произвольно.
     * При неизвестном размере поток всё равно ограничен пределом конверта.
     */
    fun needsFile(m: Message, limits: GateIntake.Limits = GateIntake.Limits.DECLARED): Boolean =
        m.privateChat && m.chatType == "private" && m.fromIsBot && m.chatId > 0 && m.chatId == m.fromId &&
            !m.edited && !m.forwarded && m.senderChatId == null && m.voice == null && m.audio == null &&
            m.doc != null && (m.doc.size == null || m.doc.size in 1..maxOf(limits.maxBytes, limits.maxKonvertBytes))

    /** Путь файла из ответа `getFile`. */
    fun filePath(result: Any?): String? = TgJson.obj(result)?.let { TgJson.str(it["file_path"]) }

    /** Номер чата, куда ушло сообщение, из ответа `sendDocument`. */
    fun sentChatId(result: Any?): Long? = TgJson.obj(result)?.let { TgJson.obj(it["chat"]) }?.let { TgJson.long(it["id"]) }

    /** Номер ушедшего сообщения из ответа `sendMessage`/`sendVoice`; null — телеграм не сказал. */
    fun sentMessageId(result: Any?): Long? = TgJson.obj(result)?.let { TgJson.long(it["message_id"]) }

    // --- Отправка текста ---

    /**
     * Предел текста одного сообщения у телеграма — 4096 знаков (помню, FAQ и
     * описание `sendMessage`). Длиннее отправка отказывает целиком, поэтому
     * режет зовущий ([TgWords.cut]).
     */
    const val TEXT_LIMIT = 4096

    data class ResultText(val text: String, val quoteStart: Int? = null)

    /** Короткую реплику выбирает общий код ленты. Здесь только укладка
     * в одно сообщение. Адреса берём из результата чтения, не из кода
     * или ответа модели. У каждого адреса сохраняется якорь на строки. */
    fun resultText(full: String, lead: String?, sources: List<String> = emptyList()): ResultText {
        val body = full.trimEnd()
        if (!lead.isNullOrBlank() && lead.length < TEXT_LIMIT) {
            val details = if (body == lead || body.startsWith("$lead\n")) body.removePrefix(lead).trimStart() else body
            if (details.isEmpty()) return ResultText(lead)
            val prefix = "$lead\n\n"
            if (prefix.length + details.length <= TEXT_LIMIT)
                return ResultText(prefix + details, prefix.length)
        } else if (body.length <= TEXT_LIMIT) return ResultText(body)

        if (sources.isNotEmpty()) {
            val summary = lead?.takeIf { it.isNotBlank() && it.length <= 200 }
                ?.substringBefore(" Подробности можно раскрыть.")
                ?: body.lineSequence().first().takeIf { it.length <= 200 && "://" !in it }
                ?: "Получил результат."
            val links = sources.distinct().filter { it.startsWith("https://") && it.none(Char::isWhitespace) }
            val heading = "$summary\nПолный отчёт не помещается в сообщение."
            val result = StringBuilder(heading)
            val omitted = "\nЧасть адресов не поместилась."
            for ((i, link) in links.withIndex()) {
                val row = "\n[${i + 1}] $link"
                if (result.length + row.length + (if (i == links.lastIndex) 0 else omitted.length) > TEXT_LIMIT) {
                    result.append(omitted)
                    break
                }
                result.append(row)
            }
            return ResultText(result.toString())
        }
        // Для текста без адресов сохраняем видимое начало и явно отмечаем предел.
        if (body.length <= TEXT_LIMIT) return ResultText(body)
        val suffix = "\n… Продолжение не помещается в сообщение."
        return ResultText(body.take(TEXT_LIMIT - suffix.length).trimEnd { it.isHighSurrogate() || it.isWhitespace() } + suffix)
    }

    /**
     * Тело `sendMessage` — форма `application/x-www-form-urlencoded`: текст
     * идёт как есть, без разметки (`parse_mode` не ставится — знаки `*` и `_`
     * из ответа модели остаются знаками). [replyTo] — ответом на это сообщение
     * (если оно исчезло — всё равно уходит); [thread] — в эту ветку форума.
     */
    fun messageBody(
        chatId: Long, text: String, replyTo: Long?, thread: Long?, disablePreview: Boolean = false,
        quoteStart: Int? = null,
    ): ByteArray {
        require(text.isNotEmpty() && text.length <= TEXT_LIMIT) { "текст пустой или длиннее $TEXT_LIMIT" }
        fun enc(v: String) = URLEncoder.encode(v, "UTF-8")
        val parts = ArrayList<String>(4)
        parts += "chat_id=$chatId"
        parts += "text=" + enc(text)
        if (quoteStart != null) {
            // Telegram считает смещения в единицах UTF-16, как String.length.
            // Чужой текст никогда не интерпретируется как HTML или Markdown.
            require(quoteStart in 1 until text.length && text[quoteStart - 1] == '\n')
            val length = text.length - quoteStart
            parts += "entities=" + enc("""[{"type":"expandable_blockquote","offset":$quoteStart,"length":$length}]""")
        }
        if (disablePreview) parts += "link_preview_options=" + enc("{\"is_disabled\":true}")
        if (thread != null) parts += "message_thread_id=$thread"
        if (replyTo != null && replyTo > 0) parts += "reply_parameters=" + enc("{\"message_id\":$replyTo,\"allow_sending_without_reply\":true}")
        return parts.joinToString("&").toByteArray(Charsets.UTF_8)
    }

    // --- Отправка файла ---

    /**
     * Тело `sendDocument`: `multipart/form-data` с полем `chat_id` и файлом
     * `document`. [boundary] — разделитель, которого нет в файле (у форм врат
     * случайной строки из 32 знаков hex там быть не может, но проверяется).
     */
    fun documentBody(chatId: String, fileName: String, bytes: ByteArray, boundary: String, replyTo: Long? = null, thread: Long? = null): ByteArray {
        require(!String(bytes, Charsets.ISO_8859_1).contains(boundary)) { "разделитель встретился в файле" }
        require(fileName.all { it.isLetterOrDigit() || it in "._-" }) { "имя файла — только буквы, цифры, «._-»" }
        fun field(name: String, value: String?) = value?.let { "--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$it\r\n" }.orEmpty()
        val type = if (fileName.endsWith(".docx")) "application/vnd.openxmlformats-officedocument.wordprocessingml.document" else "text/plain"
        val head = "--$boundary\r\n" +
            "Content-Disposition: form-data; name=\"chat_id\"\r\n\r\n$chatId\r\n" +
            field("reply_parameters", replyTo?.let { "{\"message_id\":$it}" }) + field("message_thread_id", thread?.toString()) + "--$boundary\r\n" +
            "Content-Disposition: form-data; name=\"document\"; filename=\"$fileName\"\r\n" +
            "Content-Type: $type\r\n\r\n"
        return head.toByteArray(Charsets.UTF_8) + bytes + "\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8)
    }

    /** Тело `sendVoice`: multipart Ogg/Opus с ответом на сообщение и веткой форума. */
    fun voiceBody(chatId: String, bytes: ByteArray, boundary: String, replyTo: Long? = null, thread: Long? = null): ByteArray {
        require(!String(bytes, Charsets.ISO_8859_1).contains(boundary)) { "разделитель встретился в файле" }
        fun field(name: String, value: String?) =
            value?.let { "--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$it\r\n" }.orEmpty()
        val head = "--$boundary\r\n" +
            "Content-Disposition: form-data; name=\"chat_id\"\r\n\r\n$chatId\r\n" +
            field("reply_parameters", replyTo?.let { "{\"message_id\":$it}" }) +
            field("message_thread_id", thread?.toString()) +
            "--$boundary\r\n" +
            "Content-Disposition: form-data; name=\"voice\"; filename=\"voice.ogg\"\r\n" +
            "Content-Type: audio/ogg\r\n\r\n"
        return head.toByteArray(Charsets.UTF_8) + bytes + "\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8)
    }

    /** Имя файла для формы: по знаку шапки («trafaret.txt», «konvert.txt»). */
    fun fileNameOf(form: ByteArray): String = (GateWire.formOf(form)?.magic ?: "vrata") + ".txt"
}
