package com.uroboros.documents

import com.uroboros.gate.TgWords
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ChatDocumentsTest {
    private fun wordPackage(xml: ByteArray): ByteArray = ByteArrayOutputStream().also { buffer ->
        ZipOutputStream(buffer).use {
            it.putNextEntry(ZipEntry("word/document.xml"))
            it.write(xml)
        }
    }.toByteArray()

    @Test fun textSurvivesWordAndTxtWithCyrillicAndBlankLines() {
        val body = "  Срок <30> & дата\n\nЦена 15 €\tза лист\n"
        for (ext in listOf("docx", "txt")) {
            assertEquals(body, DocumentText.read(ext, DocumentText.write(ext, body)))
        }
    }

    @Test fun refusesMalformedUtf8AndUnboundedInput() {
        assertThrows(Exception::class.java) { DocumentText.read("txt", byteArrayOf(-1)) }
        assertThrows(Exception::class.java) { DocumentText.bounded(ByteArray(11).inputStream(), 10) }
    }

    @Test fun readsWordXmlWithByteOrderMarks() {
        val xml = """<?xml version="1.0"?><w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body><w:p><w:r><w:t>Документ Word</w:t></w:r></w:p></w:body></w:document>"""
        for (source in listOf(("\uFEFF" + xml).toByteArray(), xml.toByteArray(Charsets.UTF_16))) {
            val document = ChatDocuments.read("Отчёт.DOCX", wordPackage(source))
            assertEquals("Документ Word", document.text)
            assertEquals("Отчёт.DOCX", ChatDocuments.attachmentName(document.promptBlock(newAttachment = true)))
            assertNull(ChatDocuments.attachmentName(document.promptBlock(newAttachment = false)))
        }
    }

    @Test fun refusesDoctypeAndOversizedExpansion() {
        val prohibited = "<!DOCTYPE x><x/>"
        for (xml in listOf(prohibited.toByteArray(), prohibited.toByteArray(Charsets.UTF_16),
            "x".repeat(DocumentText.MAX_BYTES * 2 + 1).toByteArray())) {
            assertThrows(Exception::class.java) { DocumentText.read("docx", wordPackage(xml)) }
        }
    }

    @Test fun appOnlyCreatesFilesForExplicitOutputOrEditRequests() {
        for (question in listOf("прочти вложенный документ и скажи, о чём он",
            "Ты файл текстовый видишь?", "Напиши краткий пересказ документа",
            "Расскажи, как сохранить документ в Word", "Прочти и не сохраняй файл")) {
            assertFalse(question, ChatDocuments.requestsAppFile(question))
        }
        for (request in listOf("Создай новый файл TXT с текстом «Готово»",
            "Напиши краткий пересказ документа в TXT", "Прочти и сохрани итог в Word",
            "Можешь сохранить документ как TXT?", "Замени «завтра» на «сегодня» в документе")) {
            assertTrue(request, ChatDocuments.requestsAppFile(request))
        }
        assertTrue(ChatDocuments.refersToDocument("О чём он?"))
        assertFalse(ChatDocuments.refersToDocument("Расскажи про погоду"))
        assertFalse(ChatDocuments.refersToDocument("Создай новый файл Word"))
        assertEquals("txt", ChatDocuments.formatFor("Сохрани этот документ из Word в TXT", null, appRequest = true))
    }

    @Test fun aFileSentWithoutTextIsAvailableForTheNextQuestion() {
        val file = ChatDocuments.Attachment("График.docx", "docx", "Проверка в пятницу")
        val sent = ChatDocuments.SentAttachment(file, awaitingQuestion = true)
        assertEquals(file, sent.forQuestion("Когда проверка?"))
        assertNull(sent.forQuestion("Создай новый документ в Word"))
        assertNull(sent.copy(awaitingQuestion = false).forQuestion("Какая погода?"))
        assertEquals(file, sent.copy(awaitingQuestion = false).forQuestion("Ты файл текстовый видишь?"))
    }

    @Test fun requestComesFromPersonAndOperationsAreLocal() {
        val source = JSONObject().put("text", "Оплата завтра\nДоставка сегодня")
        assertFalse(ChatDocuments.requested("Не отправляй документ"))
        assertFalse(ChatDocuments.requested("В архиве лежал документ"))
        assertTrue(ChatDocuments.requested("Замени «завтра» на «сегодня» в документе"))
        assertEquals("Оплата сегодня\nДоставка сегодня", ChatDocuments.local("Замени «завтра» на «сегодня» в документе", source))
        assertEquals("Доставка сегодня", ChatDocuments.local("Найди в документе абзац про доставка", source))
        assertThrows(Exception::class.java) { ChatDocuments.local("Замени «ошибка» на «правка»", source) }
    }

    @Test fun freeRetellRequestIsHeardOnlyWithAttachment() {
        val source = JSONObject().put("text", "Первый абзац.\nВторой абзац.")
        assertTrue(ChatDocuments.requested("Прочитай", attached = true))
        assertTrue(ChatDocuments.requested("перескажи", attached = true))
        assertTrue(ChatDocuments.requested("Что там?", attached = true))
        assertTrue(ChatDocuments.requested("О чём этот файл", attached = true))
        // Без вложения свободная просьба не поручение: пересказывать нечего.
        assertFalse(ChatDocuments.requested("Прочитай"))
        assertFalse(ChatDocuments.requested("Что там?"))
        assertFalse(ChatDocuments.requested("Не пересказывай", attached = true))
    }

    @Test fun freeRetellReturnsTheDocumentTextCut() {
        val source = JSONObject().put("text", "Слово. " + "а".repeat(4000))
        assertEquals(TgWords.cut(source.getString("text"), 3000), ChatDocuments.local("Прочитай", source))
        assertEquals(TgWords.cut(source.getString("text"), 3000), ChatDocuments.local("Что там в документе", source))
        assertTrue("срез не длиннее предела", ChatDocuments.local("перескажи", source)!!.length <= 3000)
        // Без источника пересказа нет: место документа пусто, не текст.
        assertNull(ChatDocuments.local("Прочитай", null))
    }

    @Test fun hardTemplatesWinOverFreeRetell() {
        val source = JSONObject().put("text", "Оплата завтра\nДоставка сегодня")
        assertEquals("Доставка сегодня", ChatDocuments.local("Найди в документе абзац про доставка", source))
        assertEquals("Оплата сегодня\nДоставка сегодня", ChatDocuments.local("Замени «завтра» на «сегодня»", source))
    }
}
