package com.uroboros.gate

import com.uroboros.llm.ConversationJournal
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ScreenRequestTest {
    private val now = 1_000_000_000_000L
    private val speech = "Прошу сохранить исходный файл и проверить полученную копию. ".repeat(19)

    private fun used() = ConversationJournal().apply {
        appendTurn("секрет документа", "Ответ", "Без сети.", listOf("запись"), at = now - 1000)
        notePromptTokens(7415)
    }

    private fun prepare(j: ConversationJournal, words: String, recall: String? = null) =
        TaskConversation.prepareScreen(j, j.history(), now, recall) { note ->
            j.composeUserContent(words, previousConditions = note)
        }

    @Test fun exactLimitAndOneMoreIncludingRecall() {
        val j = used()
        assertTrue(j.roomLeft(8192, 512) > 0)
        val text = "а".repeat(390)
        assertNull(prepare(j, text, "б".repeat(7)).page)
        val next = prepare(j, text, "б".repeat(8))
        assertEquals(ConversationJournal.Shortage(398, 397), j.shortage(next.page!!.originalContent, "б".repeat(8)))
        val request = prepare(j, "а".repeat(544))
        assertNotNull(request.page)
        assertNull(ConversationJournal().shortage(request.content, null))
        assertEquals(7415, j.lastPromptTokens)
    }

    @Test fun longSpeechStaysWholeAcrossArchiveAndInterruptedSend() = runBlocking {
        val j = used()
        assertTrue(speech.length > 1000)
        val request = prepare(j, speech, "записи памяти")
        val page = checkNotNull(request.page)
        assertEquals(speech, page.originalContent)
        assertTrue(request.content.endsWith(speech))
        assertTrue("Без сети." in request.content)
        assertFalse("секрет документа" in request.content)
        assertNull(ConversationJournal().shortage(request.content, "записи памяти"))
        assertTrue(j.turnPage(page.expected, page.carry) { true })
        val retry = prepare(j, speech, "записи памяти")
        assertNull(retry.page)
        assertEquals(request.content, retry.content)
        assertFalse(j.turnPage(page.expected, page.carry) { error("второй архив") })
    }

    @Test fun fullEvenAfterMovingDoesNotChangeHistoryOrTrimQuestion() {
        val j = used()
        val before = j.history()
        val text = "а".repeat(11520)
        val request = prepare(j, text)
        assertTrue(request.content.endsWith(text))
        assertTrue(ConversationJournal().shortage(request.content, null)!!.limit == 11520)
        assertEquals(before, j.history())
        assertNull(j.carry)
        val empty = ConversationJournal()
        assertNull(prepare(empty, text + "я").page)
        assertNotNull(empty.shortage(text + "я", null))
    }

    @Test fun failedOrStaleArchiveLeavesConversationInPlace() = runBlocking {
        val j = used()
        val page = checkNotNull(prepare(j, speech).page)
        assertFalse(j.turnPage(page.expected, page.carry) { false })
        assertEquals(page.expected, j.history())
        j.appendTurn("Новая реплика", "Ответ", "Новая реплика", emptyList())
        assertFalse(j.turnPage(page.expected, page.carry) { error("устаревший снимок") })
        assertEquals(2, j.history().size)
    }
}
