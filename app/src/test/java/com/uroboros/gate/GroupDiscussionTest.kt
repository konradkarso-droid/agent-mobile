package com.uroboros.gate

import org.junit.Assert.*
import org.junit.Test

class GroupDiscussionTest {
    private val group = GroupRoute(14, -321, 9)
    private val first = GateBotApi.Message(-321, false, 1, null, null, false, 1000, null,
        messageId = 80, chatType = "supergroup", threadId = 9, topicMessage = true,
        text = "Опять зависла сборка проекта.")
    private val second = first.copy(fromId = 2L, dateSec = 1020L, messageId = 82, text = "Почему сборка не работает?")
    private val now = 1020000L + GroupDiscussion.QUIET
    private fun read(m: GateBotApi.Message) = GroupDiscussion.signal(group, m, m.messageId, 990000, now)

    @Test fun onlyTwoDifferentVoicesInOneQuietThread() {
        val a = requireNotNull(read(first))
        val b = requireNotNull(read(second))
        assertNull(GroupDiscussion.reason(a, b, now, 0, 0))
        assertFalse(b.topic.question.contains("проекта"))
        assertNotNull(GroupDiscussion.reason(a, b, now - 1, 0, 0))
        assertNotNull(GroupDiscussion.reason(a, b, now + GroupDiscussion.FRESH, 0, 0))
        assertNotNull(GroupDiscussion.reason(a, b, now, now - 10, 0))
        for (sent in listOf(-1L, 83L)) assertNotNull(GroupDiscussion.reason(a, b, now, 0, sent))
        for (bad in listOf(b.copy(route = group.copy(thread = 10)), b.copy(sender = a.sender),
            b.copy(grant = 999998), b.copy(topic = GroupDiscussion.Topic.HEAT)))
            assertNotNull(GroupDiscussion.reason(a, bad, now, 0, 0))
    }

    @Test fun canAskFirstWithoutBeingAskedButDoesNotReopenResolvedIssues() {
        val a = requireNotNull(read(first))
        val b = requireNotNull(read(second.copy(text = "У меня сборка тоже падает.")))
        assertNull(GroupDiscussion.reason(a, b, now, 0, 0))
        for (text in listOf("Ошибок сборки больше нет", "Сборка без ошибок.", "Сборка не падает",
            "Телефон не греется", "Как красиво выглядит Кузница.", "Поиск мне не нужен."))
            assertNull(text, read(second.copy(text = text)))
    }

    @Test fun onlyOriginalPublicMessagesNewerThanGrant() {
        for (m in listOf(first.copy(privateChat = true), first.copy(chatId = 42), first.copy(threadId = 12),
            first.copy(fromIsBot = true), first.copy(fromId = 14), first.copy(topicMessage = false),
            first.copy(edited = true), first.copy(forwarded = true), first.copy(documentCaption = true),
            first.copy(dateSec = 990), first.copy(text = "Почему сборка и поиск не работают?"),
            first.copy(text = "Не пиши, сборка не работает"), first.copy(text = "Сборка заработала, почему?"),
            first.copy(text = "Он сказал «сборка не работает»"), first.copy(replyToMessageId = 73)))
            assertNull(m.toString(), read(m))
    }

    @Test fun attentionFindsTheSameSpeakerBeyondTheWindow() {
        fun line(n: Long, text: String) = ChatFeed.Line(false, "Иван", text, true, n, n * 1000, "A", true)
        val q = line(500, "Почему сломался экспорт проекта?")
        val answer = line(302, "Экспорт проекта пишет данные в архив.")
        val later = line(470, "Экспорт теперь идёт в файл.")
        val irrelevant = (303L..460L).map { line(it, "Смотрим прогноз погоды в Москве.") }
        val before = listOf(answer) + irrelevant + listOf(later, q.copy(sender = "B"),
            q.copy(addressed = false), q.copy(modelReads = false), q.copy(isAgent = true))
        val conditions = ConversationConditions()
        val picked = ChatThread.related(before, q.at, null, q, conditions, null)
        assertEquals(listOf(answer.text, later.text), picked)
        assertTrue(picked.sumOf { it.length } <= 480)
        assertTrue(ChatThread.related(listOf(answer), q.at, 400000, q, conditions, null).isEmpty())
        assertTrue(ChatThread.related(before, q.at + ChatFeed.CONVERSATION_SILENCE_MS + 1,
            null, q, conditions, null).isEmpty())
        assertTrue(ChatThread.related(before, q.at, null, q.copy(addressed = false), conditions, null).isEmpty())
        assertTrue(ChatThread.related(listOf(answer.copy(sender = "B")), q.at, null, q, conditions, null).isEmpty())
        assertTrue(ChatThread.related(listOf(answer), q.at, null, q, ConversationConditions(listOf(answer.text)), null).isEmpty())
    }
}
