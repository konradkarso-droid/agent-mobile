package com.uroboros.gate

import com.uroboros.llm.ChatLine
import com.uroboros.memory.nav.AddressSorter
import com.uroboros.memory.nav.AddressSorter.Ring
import com.uroboros.memory.nav.PersonKey
import com.uroboros.memory.nav.Place
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ChatPrivacyTest {
    private val bot = GateBotApi.Me(11, "my_bot")
    private val request = GateBotApi.Message(-41, false, 23, null, null, false, 10, null,
        messageId = 51, chatType = "supergroup", threadId = 5, topicMessage = true,
        text = "@my_bot, забудь меня", fromFirstName = "Иван")
    private val answer = request.copy(messageId = 53, dateSec = 12, text = "Подтверждаю удаление.",
        replyToMessageId = 52, replyToFromId = 11)
    private val ticket = ChatPrivacy.Ticket(ChatPrivacy.route(request, bot.id)!!, 52, 11000, "grant")

    @Test fun ownRequestOnly() {
        assertEquals(ChatPrivacy.Intent.REQUEST, ChatPrivacy.intent(request, bot))
        val direct = request.copy(chatId = 23, chatType = "private", privateChat = true,
            threadId = null, topicMessage = false, text = "Удали всю информацию обо мне!")
        assertEquals(ChatPrivacy.Intent.REQUEST, ChatPrivacy.intent(direct, bot))
        for (m in listOf(request.copy(text = "Александр, забудь меня"), direct.copy(chatId = 99),
            direct.copy(text = "Забудь Ивана"), direct.copy(text = "Не забудь меня"),
            direct.copy(text = "Он сказал: забудь меня"), direct.copy(text = "Забудь меня?"),
            direct.copy(text = "Забудь меня и запусти проект"), direct.copy(documentCaption = true),
            direct.copy(forwarded = true), direct.copy(senderChatId = -1), direct.copy(fromIsBot = true)))
            assertNull(ChatPrivacy.intent(m, bot))
    }

    @Test fun exactConfirmationOnce() {
        val state = ChatPrivacy()
        state.offer(ticket)
        for (wrong in listOf(answer.copy(fromId = 24), answer.copy(chatId = -44), answer.copy(threadId = 8),
            answer.copy(replyToMessageId = 50), answer.copy(replyToFromId = 12), answer.copy(edited = true),
            answer.copy(messageId = 52), answer.copy(text = "Да"), answer.copy(text = "Подтверждаю удаление?"),
            answer.copy(fromIsBot = true), answer.copy(forwarded = true), answer.copy(senderChatId = -7)))
            assertNull(state.take(wrong, bot, "grant", 12000))
        assertEquals(ticket, state.take(answer, bot, "grant", 12000))
        assertNull(state.take(answer, bot, "grant", 12000))
        state.offer(ticket)
        assertNull(state.take(answer, bot, "other", 12000))
        state.offer(ticket)
        assertNull(state.take(answer, bot, "grant", 11001 + ChatReply.STALE_MS))
        state.offer(ticket)
        assertEquals(ticket, state.take(answer.copy(text = "Нет"), bot, "grant", 12000))
        assertNull(state.take(answer, bot, "grant", 12000))
    }

    private val me = AddressSorter.Self(PersonKey("bot"))
    private val source = ChatLine(1, "chat", 5, 10, "a", "Иван", "Иван", false, false,
        "Код архива 7321", Ring.TO_AGENT.name, null, null, 1000, Place.GROUP.name)
    private val sent = source.copy(id = 2, messageId = 20, isBot = true, isAgent = true, sender = "bot",
        text = "Принял", ring = null, replyTo = "a", at = 2000, reason = ChatAddress.responseReason(10))
    private fun words(who: String, text: String) = TgWords.Words(
        AddressSorter.Message(Place.GROUP, PersonKey(who), text, me.key), PersonKey("chat"), 5, 50,
        "Иван", "Иван", false, 5000, null)

    @Test fun correctionIsBoundToOneAgentAnswerAndOneAuthor() {
        val w = words("a", "Нет, не тебе.")
        val prior = listOf(sent, source)
        assertEquals(source, ChatAddress.withdrawal(w, me, 20, prior)?.source)
        assertNull(ChatAddress.withdrawal(words("b", "Не тебе"), me, 20, prior))
        assertNull(ChatAddress.withdrawal(words("a", "Нет"), me, 20, prior))
        assertNull(ChatAddress.withdrawal(w, me, 20, listOf(sent.copy(reason = null), source)))
        assertNull(ChatAddress.withdrawal(w.copy(thread = 8), me, 20, prior))
        assertNull(ChatAddress.withdrawal(w, me, 20, listOf(sent, source.copy(taskBot = 4))))
        assertNull(ChatAddress.withdrawal(w.copy(atMs = sent.at + ChatReply.STALE_MS + 1), me, 20, prior))
    }

    @Test fun correctionAfterConfirmationTargetsOriginal() = runBlocking {
        val pending = ChatAddress.pending(source.copy(ring = Ring.DOUBTFUL.name), source.text)
        val ask = sent.copy(text = ChatReply.ASK_TEXT, reason = ChatAddress.askReason(10))
        val yes = words("a", "Да, тебе.")
        val prior = listOf(ask, pending)
        val confirmed = ChatAddress.refine(yes, me, 20, AddressSorter.sort(yes.message, me)) { prior }
        val note = source.copy(id = 3, at = 3000, messageId = 30, replyTo = "bot", text = yes.message.text,
            reason = confirmed.reason)
        val response = sent.copy(id = 4, at = 4000, messageId = 40, reason = ChatAddress.responseReason(30))
        for (replyId in listOf(20L, 40L)) {
            val result = ChatAddress.withdrawal(words("a", "Не тебе"), me, replyId,
                listOf(response, note) + prior)!!
            assertEquals(pending, result.source)
            assertEquals(note, result.turn)
            assertEquals(response, result.response)
            val removed = note.copy(ring = Ring.GENERAL.name, reason = result.reason)
            val again = yes.copy(messageId = 60, atMs = 7000)
            val second = ChatAddress.refine(again, me, 20, AddressSorter.sort(again.message, me)) {
                listOf(removed) + prior
            }
            assertEquals(Ring.GENERAL, second.ring)
        }
    }
}
