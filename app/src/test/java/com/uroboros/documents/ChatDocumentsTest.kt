package com.uroboros.documents

import com.uroboros.gate.TgWords
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ChatDocumentsTest {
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

    @Test fun refusesDoctypeAndOversizedExpansion() {
        fun zip(xml: String): ByteArray = ByteArrayOutputStream().also { buffer ->
            ZipOutputStream(buffer).use {
                it.putNextEntry(ZipEntry("word/document.xml"))
                it.write(xml.toByteArray())
            }
        }.toByteArray()
        for (xml in listOf("<!DOCTYPE x><x/>", "x".repeat(DocumentText.MAX_BYTES * 2 + 1))) {
            assertThrows(Exception::class.java) { DocumentText.read("docx", zip(xml)) }
        }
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
