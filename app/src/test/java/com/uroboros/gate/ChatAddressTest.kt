package com.uroboros.gate

import com.uroboros.llm.ChatLine
import com.uroboros.memory.nav.AddressSorter
import com.uroboros.memory.nav.AddressSorter.Message
import com.uroboros.memory.nav.AddressSorter.Ring
import com.uroboros.memory.nav.PersonKey
import com.uroboros.memory.nav.Place
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ChatAddressTest {
    private val bot = PersonKey("tg:user:21")
    private val author = PersonKey("tg:user:22")
    private val other = PersonKey("tg:user:23")
    private val peer = PersonKey("tg:user:24")
    private val self = AddressSorter.Self(bot, setOf("test_bot"), listOf("Астра", "Астрочка"))
    private val call = Message(Place.GROUP, author, "Астра, как дела?", other)
    private val reply = Message(Place.GROUP, author, "Не, это я Астре Садовой ответил...", bot)

    private fun line(id: Long, sender: PersonKey, recipient: PersonKey, text: String, ring: Ring?, why: String?) =
        ChatLine(id, "chat", 3L, id * 10, sender.id, "тест", "", false, sender == bot, text,
            ring?.name, why, recipient.id, id * 1000, Place.GROUP.name)

    private val original = line(1, author, other, call.text, Ring.DOUBTFUL, null)
    private val ask = line(2, bot, author, ChatReply.ASK_TEXT, null, ChatAddress.askReason(10))
    private val prior = listOf(ask, original)

    private suspend fun route(m: Message, rows: List<ChatLine>, id: Long? = 20, at: Long = 4000,
                              chat: String = "chat", thread: Long? = 3L): AddressSorter.Route {
        val w = TgWords.Words(m, PersonKey(chat), thread, 40, "", "", false, at, null)
        return ChatAddress.refine(w, self, id, AddressSorter.sort(m, self)) { rows }
    }

    private suspend fun corrected(): List<ChatLine> {
        val correction = route(reply, prior)
        assertEquals(Ring.GENERAL, correction.ring)
        return listOf(line(3, author, bot, reply.text, correction.ring, correction.reason)) + prior
    }

    @Test fun onlyRepeatedConflictInTheSameConversationGoesQuiet() = runBlocking {
        assertEquals(Ring.DOUBTFUL, route(call, emptyList()).ring)
        val rows = corrected()
        val repeated = route(call.copy(text = "Астра, привет!"), rows)
        assertEquals(AddressSorter.Answer.SILENT, AddressSorter.answer(repeated.ring))
        assertEquals(AddressSorter.Memory.NONE, AddressSorter.memory(repeated.ring))
        assertFalse(AddressSorter.judged(repeated.ring))
        for (different in listOf(call.copy(sender = peer), call.copy(replyTo = peer),
            call.copy(text = "Астрочка, привет!"), call.copy(text = "Астра, привет! Астрочка, ты здесь?")))
            assertEquals(Ring.DOUBTFUL, route(different, rows).ring)
        assertEquals(Ring.DOUBTFUL, route(call, rows, thread = null).ring)
        assertEquals(Ring.DOUBTFUL, route(call, rows, chat = "other").ring)
        assertEquals(Ring.DOUBTFUL, route(call, rows, at = 90_000_000L).ring)
        assertEquals(Ring.DOUBTFUL, route(call, rows.dropLast(1)).ring)
        assertEquals(Ring.DOUBTFUL, route(call, rows - ask).ring)
        val newer = List(ChatAddress.WINDOW) { original.copy(id = it + 50L, messageId = it + 80L) }
        assertEquals(Ring.DOUBTFUL, route(call, newer + rows).ring)
        for (direct in listOf(call.copy(replyTo = bot), call.copy(replyTo = null),
            call.copy(place = Place.DIRECT), call.copy(mentions = listOf("test_bot")),
            call.copy(textMentions = listOf(bot)), call.copy(commands = listOf("/start@test_bot"))))
            assertEquals(Ring.TO_AGENT, route(direct, rows).ring)
    }

    @Test fun verifyQuestionAndSenderBeforeInterpretingADenial() = runBlocking {
        assertEquals(Ring.GENERAL, route(reply.copy(text = "Нет, не тебе."), prior).ring)
        assertEquals(Ring.GENERAL, route(reply.copy(text = "Нет"), prior, at = 1999).ring)
        for (message in listOf("Да", "Нет?", "Нет, я уже ответил.", "Нет, я тебе писал", "Нет, я Вам ответил", "Нет, не тебе. А ты что думаешь?",
            "«Нет, не тебе»", "Нет, я не ответил", "Астра, это тебе!"))
            assertEquals(message, Ring.TO_AGENT, route(reply.copy(text = message), prior).ring)
        assertEquals(Ring.TO_AGENT, route(reply, prior, id = 21).ring)
        assertEquals(Ring.TO_AGENT, route(reply, prior, at = 1_000_000L).ring)
        assertEquals(Ring.TO_AGENT, route(reply.copy(sender = peer), prior).ring)
        assertEquals(Ring.TO_AGENT, route(reply, listOf(ask.copy(reason = null), original)).ring)
        assertEquals(Ring.TO_AGENT, route(reply, listOf(ask.copy(sender = peer.id), original)).ring)
        assertEquals(Ring.TO_AGENT, route(reply.copy(textMentions = listOf(bot)), prior).ring)
    }
}
