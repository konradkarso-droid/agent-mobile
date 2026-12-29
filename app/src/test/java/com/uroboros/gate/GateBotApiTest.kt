package com.uroboros.gate

import com.uroboros.project.ProjectInquiry
import java.net.URLDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class GateBotApiTest {
    private val me = GateBotApi.Me(42, "Alex_bot")
    private val file = GateBotApi.Doc("id", 100, "test.docx")
    private val direct = GateBotApi.Message(7, true, 7, "ivan", null, false, 1, file, chatType = "private")
    private val group = direct.copy(chatId = -12, privateChat = false, chatType = "supergroup")
    private fun allowed(m: GateBotApi.Message, owner: Long? = 7L) =
        GateBotApi.attachmentRefusal(m, me, owner) == null

    @Test fun mentionInsideCodeDoesNotAddressTheBot() {
        val header = "Кто вызывает Box.value?"
        val text = "$header\n// @Alex_bot"
        val body = group.copy(text = text, entities = listOf(GateBotApi.Entity("mention", text.indexOf('@'), 9)))
        assertTrue(allowed(body))
        assertFalse(allowed(GateBotApi.questionHeader(body, header)))
        val addressed = body.copy(text = "@Alex_bot $text", entities = listOf(GateBotApi.Entity("mention", 0, 9)))
        val question = GateBotApi.questionHeader(addressed, "@Alex_bot $header")
        assertTrue(allowed(question))
        assertNull(question.doc)
        assertFalse(question.text!!.contains("//"))
    }

    @Test fun pythonUsesTheHeaderAndTheSameAttachmentRules() {
        val raw = "Разбери скрипт\nprint('@Alex_bot')"
        val body = group.copy(text = raw, doc = null, entities = listOf(GateBotApi.Entity("mention", raw.indexOf('@'), 9)))
        val inquiry = ProjectInquiry.inline(raw)!!
        assertFalse(allowed(GateBotApi.questionHeader(body, inquiry.header)))
        val py = file.copy(name = "calc.PY")
        val caption = "Кто вызывает read?"
        assertEquals("py", ProjectInquiry.sourceExtension(py.name))
        assertTrue(allowed(direct.copy(doc = py, text = caption)))
        assertFalse(allowed(direct.copy(doc = py, text = caption), 8))
        val reply = group.copy(doc = py, text = caption, replyToFromId = me.id, replyToMessageId = 3)
        assertTrue(allowed(reply))
        assertFalse(allowed(reply.copy(forwarded = true)))
        assertNull(ProjectInquiry.attachment("", py.name!!, "def read(): pass"))
    }

    @Test fun onlyOwnerCanSendPrivateAttachmentsIncludingSmallPackets() {
        for (m in listOf(direct, direct.copy(doc = file.copy(name = null)), direct.copy(doc = null, voice = file),
            direct.copy(doc = null, audio = file))) {
            assertTrue(allowed(m))
            assertFalse(allowed(m, null))
            assertFalse(allowed(m.copy(replyToFromId = me.id, replyToMessageId = 8), 8))
            assertFalse(allowed(m.copy(fromId = 8)))
            assertFalse(allowed(m.copy(chatId = 8)))
            assertFalse(allowed(m.copy(fromIsBot = true)))
        }
    }

    @Test fun groupNeedsCurrentReplyEvenForOwnerAndNotTopicRoot() {
        for (m in listOf(group, group.copy(chatType = "group", doc = null, voice = file),
            group.copy(doc = null, audio = file))) {
            assertFalse(allowed(m))
            assertFalse(allowed(m.copy(text = "Саша, посмотри @Alex_bot")))
            val reply = m.copy(fromId = 9, replyToFromId = me.id, replyToMessageId = 3)
            assertTrue(allowed(reply))
            assertFalse(allowed(reply.copy(replyToFromId = 9)))
            assertFalse(allowed(reply.copy(replyToTopicRoot = true)))
            assertFalse(allowed(reply.copy(topicMessage = true, threadId = 3)))
            assertFalse(allowed(reply.copy(edited = true)))
            assertFalse(allowed(reply.copy(forwarded = true)))
            assertFalse(allowed(reply.copy(senderChatId = -12)))
            assertFalse(allowed(reply.copy(chatType = "channel")))
            assertFalse(allowed(reply.copy(fromId = null)))
        }
    }

    @Test fun parsedCaptionMustMentionThisAccountWithValidOffsets() {
        val raw = """[{"update_id":1,"message":{"chat":{"id":-1,"type":"group"},"from":{"id":9},
            "caption":"📎 @ALEX_BOT посмотри","caption_entities":[{"type":"mention","offset":3,"length":9}],
            "document":{"file_id":"x","file_name":"a.txt"}}}]"""
        val m = GateBotApi.updates(TgJson.parse(raw)).single().message!!
        assertTrue(allowed(m))
        assertFalse(allowed(m.copy(text = "📎 @ALEK_BOT посмотри")))
        assertFalse(allowed(m.copy(entities = listOf(GateBotApi.Entity("mention", 3, Int.MAX_VALUE)))))
        assertFalse(allowed(m.copy(entities = listOf(GateBotApi.Entity("mention", -1, 9)))))
        val linked = m.copy(text = "Саша", entities = listOf(GateBotApi.Entity("text_mention", 0, 4, me.id)))
        assertTrue(allowed(linked))
        assertFalse(allowed(linked.copy(entities = listOf(GateBotApi.Entity("text_mention", 0, 4, 9)))))
    }


    @Test fun firstBotContactDoesNotDependOnFilenameOrOrdinaryChatPermission() {
        val packet = direct.copy(fromIsBot = true, doc = file.copy(name = "unknown.bin"))
        assertTrue(GateBotApi.needsFile(packet))
        assertFalse(allowed(packet))
        assertTrue(GateBotApi.needsFile(packet.copy(doc = file.copy(name = null, size = null))))
        assertTrue(GateBotApi.needsFile(packet.copy(doc = file.copy(size = 12288))))
        assertFalse(GateBotApi.needsFile(packet.copy(doc = file.copy(size = 12289))))
        assertFalse(GateBotApi.needsFile(packet.copy(doc = file.copy(size = 1820084))))
        assertFalse(GateBotApi.needsFile(packet.copy(forwarded = true)))
        assertFalse(GateBotApi.needsFile(packet.copy(chatId = 8)))
        assertFalse(GateBotApi.needsFile(group.copy(fromIsBot = true)))
        assertFalse(GateBotApi.needsFile(direct.copy(doc = file.copy(name = "kartochka.txt"))))
        assertTrue(GateTelegram.incoming(packet.toTg("обычный текст".toByteArray())) is GateTelegram.Incoming.NotGate)
    }

    private val token = "123456789:AAH-abcdefghijklmnopqrstuvwxyz_0123"

    @Test
    fun searchRepliesDisableLinkPreviews() {
        val text = "Выдержка https://example.com/"
        val ordinary = GateBotApi.messageBody(1, text, 2, null).decodeToString()
        val search = GateBotApi.messageBody(1, text, 2, null, disablePreview = true).decodeToString()
        assertFalse(ordinary.contains("link_preview_options"))
        assertTrue(URLDecoder.decode(search, "UTF-8").contains("link_preview_options={\"is_disabled\":true}"))
    }

    @Test
    fun `адреса — только телеграм, токен в пути`() {
        assertEquals("https://api.telegram.org/bot$token/getMe", GateBotApi.methodUrl(token, "getMe"))
        assertEquals("https://api.telegram.org/file/bot$token/documents/f.txt", GateBotApi.fileUrl(token, "documents/f.txt"))
        val u = GateBotApi.updatesUrl(token, 77)
        assertTrue(u.startsWith("https://api.telegram.org/bot$token/getUpdates?timeout=50&allowed_updates="))
        assertTrue(u.endsWith("&offset=77"))
        assertFalse(GateBotApi.updatesUrl(token, null).contains("offset"))
    }

    @Test
    fun `токена нет ни в одной строке после чистки`() {
        val err = "FileNotFoundException: https://api.telegram.org/bot$token/getUpdates?timeout=50"
        val s = GateBotApi.scrub(err, token)
        assertFalse(s.contains(token))
        assertFalse(s.contains("AAH-abc"))
        assertFalse("и чужой похожий токен", GateBotApi.scrub("bot987654321:${"x".repeat(35)}/x", null).contains("x".repeat(35)))
        assertEquals("молчит, когда токена нет", "нет связи", GateBotApi.scrub("нет связи", token))
    }

    @Test
    fun `вид токена — от опечатки`() {
        assertTrue(GateBotApi.looksLikeToken(token))
        assertFalse(GateBotApi.looksLikeToken("123456789"))
        assertFalse(GateBotApi.looksLikeToken("$token "))
        assertFalse(GateBotApi.looksLikeToken("@my_bot"))
    }

    @Test
    fun `обычный сбой и ограничение сервера`() {
        assertEquals(30_000L, GateBotApi.Reply.Error(503, "").pauseMs)
        val error = GateBotApi.reply("""{"ok":false,"error_code":429,"parameters":{"retry_after":720}}""", 429)
        assertEquals(720_000L, (error as GateBotApi.Reply.Error).pauseMs)
    }

    @Test
    fun `ответ — ok и ошибки 409 и 401, не JSON — ошибка с кодом HTTP`() {
        assertTrue(GateBotApi.reply("""{"ok":true,"result":[]}""", 200) is GateBotApi.Reply.Ok)
        assertEquals(
            GateBotApi.Reply.Error(409, "Conflict: terminated by other getUpdates request"),
            GateBotApi.reply("""{"ok":false,"error_code":409,"description":"Conflict: terminated by other getUpdates request"}""", 409),
        )
        assertEquals(401, (GateBotApi.reply("""{"ok":false,"error_code":401,"description":"Unauthorized"}""", 401) as GateBotApi.Reply.Error).code)
        assertEquals(502, (GateBotApi.reply("<html>Bad Gateway</html>", 502) as GateBotApi.Reply.Error).code)
    }

    private val updates = """
        {"ok":true,"result":[
          {"update_id":10,"message":{"message_id":1,"from":{"id":222,"is_bot":true,"first_name":"Kate","username":"kate_ai_bot"},
            "chat":{"id":222,"first_name":"Kate","username":"kate_ai_bot","type":"private"},"date":1760947200,
            "document":{"file_name":"trafaret.txt","mime_type":"text/plain","file_id":"BQAC","file_unique_id":"u","file_size":512}}},
          {"update_id":11,"edited_message":{"message_id":1,"from":{"id":222,"is_bot":true},"chat":{"id":222,"type":"private"},"date":1760947201,"edit_date":1760947300,
            "document":{"file_id":"BQAD","file_size":512}}},
          {"update_id":12,"message":{"message_id":2,"from":{"id":1087968824,"is_bot":true},"sender_chat":{"id":-100777,"type":"supergroup"},
            "chat":{"id":-100777,"type":"supergroup"},"date":1760947202,"text":"hi"}},
          {"update_id":13,"message":{"message_id":3,"from":{"id":333},"chat":{"id":333,"type":"private"},"date":1760947203,
            "location":{"latitude":55.7558,"longitude":37.6173,"horizontal_accuracy":null}}},
          {"update_id":14,"message":{"message_id":4,"from":{"id":222},"chat":{"id":222,"type":"private"},"date":1760947204,
            "document":{"file_id":"BIG","file_size":99999}}},
          {"update_id":15,"my_chat_member":{"chat":{"id":5}}}
        ]}
    """.trimIndent()

    @Test fun documentCaptionAndDeliveryStayInThread() {
        val raw = """[{"update_id":1,"message":{"chat":{"id":-1,"type":"supergroup"},"caption":"Замени срок","message_thread_id":8,"is_topic_message":true,"document":{"file_id":"x","file_name":"условия.docx"}}}]"""
        val message = GateBotApi.updates(TgJson.parse(raw)).single().message!!
        assertTrue(message.documentCaption)
        assertEquals("Замени срок", message.text)
        assertEquals("условия.docx", message.doc?.name)
        val body = GateBotApi.documentBody("-1", "result.docx", byteArrayOf(1), "separator", 17, 8).decodeToString()
        assertTrue(body.contains("name=\"reply_parameters\"\r\n\r\n{\"message_id\":17}"))
        assertTrue(body.contains("name=\"message_thread_id\"\r\n\r\n8"))
    }

    private fun parsed() = GateBotApi.updates((GateBotApi.reply(updates, 200) as GateBotApi.Reply.Ok).result)

    @Test
    fun `обновления разбираются при дробных, null и глубине больше четырёх`() {
        val u = parsed()
        assertEquals(listOf(10L, 11L, 12L, 13L, 14L, 15L), u.map { it.id })
        val m = u[0].message!!
        assertEquals(222L, m.chatId)
        assertTrue(m.privateChat)
        assertEquals("kate_ai_bot", m.fromUsername)
        assertEquals(GateBotApi.Doc("BQAC", 512, "trafaret.txt"), m.doc)
        assertFalse(m.edited)
        assertTrue(u[1].message!!.edited)
        assertEquals(-100777L, u[2].message!!.senderChatId)
        assertNull("не сообщение — без сообщения", u[5].message)
    }

    @Test
    fun `скачивается только то, что может пойти во врата`() {
        val u = parsed()
        assertTrue(GateBotApi.needsFile(u[0].message!!))
        assertFalse("правка", GateBotApi.needsFile(u[1].message!!))
        assertFalse("от имени чата, не личка", GateBotApi.needsFile(u[2].message!!))
        assertFalse("не файл", GateBotApi.needsFile(u[3].message!!))
        assertFalse("больше предела конверта", GateBotApi.needsFile(u[4].message!!))
    }

    @Test
    fun `правка и от имени чата не доходят до врат`() {
        val u = parsed()
        assertTrue(GateTelegram.incoming(u[1].message!!.toTg(ByteArray(0))) is GateTelegram.Incoming.NotGate)
        assertTrue(GateTelegram.incoming(u[2].message!!.toTg(null)) is GateTelegram.Incoming.NotGate)
    }

    @Test
    fun `кто я и куда ушло`() {
        assertEquals(GateBotApi.Me(42, "hope_bot"), GateBotApi.me(TgJson.parse("""{"id":42,"is_bot":true,"username":"hope_bot"}""")))
        assertNull(GateBotApi.me(TgJson.parse("""{"is_bot":true}""")))
        assertEquals(222L, GateBotApi.sentChatId(TgJson.parse("""{"message_id":9,"chat":{"id":222,"type":"private"}}""")))
        assertEquals("documents/file_1.txt", GateBotApi.filePath(TgJson.parse("""{"file_id":"x","file_path":"documents/file_1.txt"}""")))
    }

    @Test
    fun `тело отправки файла — поле чата и файл байт в байт`() {
        val file = "trafaret 3 2 00000000 sig\n{}".toByteArray()
        val body = GateBotApi.documentBody("@kate_ai_bot", "trafaret.txt", file, "b0b0")
        val text = String(body, Charsets.UTF_8)
        assertTrue(text.contains("name=\"chat_id\"\r\n\r\n@kate_ai_bot\r\n"))
        assertTrue(text.contains("filename=\"trafaret.txt\""))
        assertTrue(text.contains("\r\n\r\n" + String(file) + "\r\n--b0b0--\r\n"))
        try {
            GateBotApi.documentBody("1", "f.txt", "xx b0b0 xx".toByteArray(), "b0b0")
            fail("разделитель в файле")
        } catch (e: IllegalArgumentException) {
        }
        assertEquals("konvert.txt", GateBotApi.fileNameOf("konvert 1 0 00000000\n".toByteArray()))
    }

    @Test
    fun `тело голосового — Ogg как voice с ответом и веткой`() {
        val file = byteArrayOf(0, 1, 2, 3)
        val body = GateBotApi.voiceBody("-100", file, "b0b0", replyTo = 17, thread = 8)
        val text = String(body, Charsets.ISO_8859_1)
        assertTrue(text.contains("name=\"chat_id\"\r\n\r\n-100\r\n"))
        assertTrue(text.contains("name=\"reply_parameters\"\r\n\r\n{\"message_id\":17}\r\n"))
        assertTrue(text.contains("name=\"message_thread_id\"\r\n\r\n8\r\n"))
        assertTrue(text.contains("name=\"voice\"; filename=\"voice.ogg\""))
        assertTrue(text.contains("Content-Type: audio/ogg\r\n\r\n"))
        val fileAt = body.indexOfSubArray(file)
        assertTrue(fileAt >= 0)
        assertTrue(body.copyOfRange(fileAt, fileAt + file.size).contentEquals(file))
        assertTrue(text.endsWith("\r\n--b0b0--\r\n"))
    }

    @Test
    fun `разделитель в Ogg — честный отказ`() {
        try {
            GateBotApi.voiceBody("1", "xx b0b0 xx".toByteArray(), "b0b0")
            fail("разделитель в файле")
        } catch (_: IllegalArgumentException) {
        }
    }

    private fun ByteArray.indexOfSubArray(needle: ByteArray): Int {
        for (start in 0..size - needle.size) {
            if (needle.indices.all { this[start + it] == needle[it] }) return start
        }
        return -1
    }

    @Test
    fun `нестрогий JSON — испорченное всё равно отказ`() {
        for (bad in listOf("{", """{"a":}""", "[1,]", """{"a":1} x""", "nul")) {
            try {
                TgJson.parse(bad)
                fail(bad)
            } catch (e: TgJson.Malformed) {
            }
        }
        assertEquals(1.5, TgJson.parse("1.5"))
        assertNull(TgJson.parse("null"))
    }

    @Test
    fun `номер из ключа — только у ключа аккаунта`() {
        assertEquals(222L, GateTelegram.userId(GateTelegram.userKey(222)))
        assertNull(GateTelegram.userId(GateTelegram.chatKey(222)))
    }

    @Test
    fun `голосовое разбирается - file_id и размер, в врата не идёт`() {
        val raw = """[{"update_id":21,"message":{"message_id":9,"from":{"id":333},"chat":{"id":333,"type":"private"},"date":1760947210,
            "voice":{"duration":12,"mime_type":"audio/ogg","file_id":"VQ1","file_unique_id":"u","file_size":20480}}}]"""
        val m = GateBotApi.updates(TgJson.parse(raw)).single().message!!
        assertEquals(GateBotApi.Doc("VQ1", 20480), m.voice)
        assertNull("голосовое — не документ", m.doc)
        assertNull(m.audio)
        assertNull("без подписи текста нет — строку ленты соберут приборы", m.text)
        assertFalse("голосовое — не пакет врат, needsFile про документы", GateBotApi.needsFile(m))
    }

    @Test
    fun `голосовое с подписью несёт слова человека`() {
        val raw = """[{"update_id":22,"message":{"message_id":10,"from":{"id":333},"chat":{"id":333,"type":"private"},"date":1760947211,
            "caption":"Послушай, что было утром","voice":{"duration":5,"file_id":"VQ2","file_size":8192}}}]"""
        val m = GateBotApi.updates(TgJson.parse(raw)).single().message!!
        assertEquals("Послушай, что было утром", m.text)
        assertEquals("VQ2", m.voice?.fileId)
    }

    @Test
    fun `аудио разбирается - performer и title телеграма не читаются, теги снимет прибор`() {
        val raw = """[{"update_id":23,"message":{"message_id":11,"from":{"id":333},"chat":{"id":333,"type":"private"},"date":1760947212,
            "audio":{"duration":214,"performer":"Татьяна","title":"Боярд","mime_type":"audio/mpeg","file_id":"AQ1","file_size":8571528}}}]"""
        val m = GateBotApi.updates(TgJson.parse(raw)).single().message!!
        assertEquals(GateBotApi.Doc("AQ1", 8571528), m.audio)
        assertNull(m.voice)
        assertNull(m.doc)
        assertFalse(GateBotApi.needsFile(m))
    }

    @Test
    fun `сообщение без звука не притворяется звуком`() {
        val u = parsed() // фикстура: документ, правка, группа, локация, большой файл
        assertTrue(u.all { it.message?.voice == null && it.message?.audio == null })
    }
    @Test fun resultUsesTheSameLeadAndOneLiteralQuoteAfterEmoji() {
        val lead = "🔎 Просмотрел 4 из 1154 файлов. Ответ модели недоступен — истёк срок."
        val code = "75 | class Test<T> { /* * & _ ` : 🔎 */ }"
        val source = "https://github.com/x/y/blob/123/File.kt#L75-L83"
        val report = "GitHub · x/y\n\n" + code.repeat(6) + "\n[1] $source"
        val preview = com.uroboros.llm.resultPreview(report, lead)
        val message = GateBotApi.resultText(report, preview, listOf(source))
        val form = GateBotApi.messageBody(-3, message.text, 28, 4, true, message.quoteStart)
            .decodeToString().split("&").associate {
                it.substringBefore("=") to URLDecoder.decode(it.substringAfter("="), "UTF-8")
            }
        assertEquals("$lead\n\n$report", form["text"])
        val entities = org.json.JSONArray(form.getValue("entities"))
        assertEquals(1, entities.length())
        val entity = entities.getJSONObject(0)
        assertEquals("expandable_blockquote", entity.getString("type"))
        val start = entity.getInt("offset")
        assertEquals(lead.length + 2, start)
        assertEquals(report, message.text.substring(start, start + entity.getInt("length")))
        assertEquals("4", form["message_thread_id"])
        assertTrue("28" in form.getValue("reply_parameters"))
        assertTrue("link_preview_options" in form)
        assertFalse("parse_mode" in form)
    }

    @Test fun longCodeGivesWholeNumberedSourcesWithoutPartialUrls() {
        val urls = (1..3).map { "https://github.com/user/repo/blob/abc/src/F$it.kt#L14-L20" }
        val text = "Код".repeat(1500)
        val result = GateBotApi.resultText(text, "Нашёл объявления.", urls)
        assertNull(result.quoteStart)
        assertTrue(result.text.startsWith("Нашёл объявления."))
        assertTrue("не помещается" in result.text)
        urls.forEachIndexed { i, url -> assertTrue("[${i + 1}] $url" in result.text) }
        val large = GateBotApi.resultText(text, "Нашёл объявления.", urls + ("https://github.com/" + "a".repeat(4100)))
        assertTrue(large.text.length <= GateBotApi.TEXT_LIMIT)
        assertTrue("Часть адресов" in large.text)
        assertFalse("aaaa" in large.text)
    }

    @Test fun shortMessagesAndPendingDecisionsStayVisible() {
        val question = "Подтвердить заказ?"
        val body = "Условия\n".repeat(12) + question
        assertNull(com.uroboros.llm.resultPreview(body, question))
        assertNull(com.uroboros.llm.resultPreview("Готово", "Готово"))
        assertEquals(body, GateBotApi.resultText(body, null).text)
        assertFalse("entities" in GateBotApi.messageBody(1, body, null, null).decodeToString())
        assertTrue(runCatching { GateBotApi.messageBody(1, body, null, null, quoteStart = 2) }.isFailure)
        val exact = GateBotApi.resultText("a".repeat(4093), "я")
        assertEquals(4096, exact.text.length)
        assertEquals(3, exact.quoteStart)
        val long = GateBotApi.resultText("🙂".repeat(3000), null)
        assertTrue(long.text.length <= GateBotApi.TEXT_LIMIT)
        assertEquals(long.text, long.text.toByteArray().decodeToString())
    }

}
