package com.uroboros.gate

import com.uroboros.memory.ActionGate
import com.uroboros.memory.ActionProvenance
import com.uroboros.memory.ActionRequest
import com.uroboros.memory.ActionType
import com.uroboros.memory.GateResult
import com.uroboros.memory.StandingConsent
import java.net.URLDecoder
import org.junit.Assert.*
import org.junit.Test

class OwnerFirstTest {
    private val route = OwnerFirst(7, 42, 100)
    private val reply = GateBotApi.Message(7, true, 7, null, null, false, 1, null,
        messageId = 12, chatType = "private", text = "Да", replyToMessageId = 11, replyToFromId = 42)

    @Test fun onlyMarkedOwnerAndSameBot() {
        assertTrue(route.validFor(7, 42))
        assertFalse(route.validFor(8, 42))
        assertFalse(route.validFor(null, 42))
        assertFalse(route.validFor(7, null))
        assertFalse(route.validFor(7, 43))
        assertFalse(route.copy(owner = -1).validFor(-1, 42))
        assertFalse(route.copy(owner = 42).validFor(42, 42))
        assertFalse(route.copy(owner = 0).validFor(0, 42))
    }

    @Test fun revocationOrChangeWhileWritingStopsDelivery() {
        for (now in listOf(null, route.copy(owner = 8), route.copy(bot = 4), route.copy(grantedAt = 101))) {
            assertNotNull(route.refusal(now, 102, "Ответ"))
        }
        assertNotNull(route.refusal(route, 100, "Ответ"))
        assertNull(route.refusal(route, 101, "Ответ"))
    }

    @Test fun oneWholeMessageWithoutReplyOrPreview() {
        val text = "Привет!\nЛичная запись 🦔 & ? = + %\n" + "я".repeat(3000)
        assertNull(route.refusal(route, 101, text))
        val fields = GateBotApi.messageBody(route.owner, text, null, null, disablePreview = true)
            .decodeToString().split('&').associate {
                it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8")
            }
        assertEquals(setOf("chat_id", "text", "link_preview_options"), fields.keys)
        assertEquals("7", fields["chat_id"])
        assertEquals(text, fields["text"])
        assertEquals("{\"is_disabled\":true}", fields["link_preview_options"])
        assertNotNull(route.refusal(route, 101, "   "))
        val full = "я".repeat(GateBotApi.TEXT_LIMIT)
        assertNull(route.refusal(route, 101, full))
        assertNotNull(route.refusal(route, 101, full + "я"))
    }

    @Test fun ordinaryRepliesCannotAuthorizeInitiative() {
        val request = ActionRequest(type = ActionType.SEND_MESSAGE, requestedBy = route.component,
            provenance = ActionProvenance.MODEL_OUTPUT, crossesDeviceBoundary = true, isReversible = false)
        fun result(component: String) = ActionGate.evaluate(request, now = 101,
            consent = StandingConsent.grantedByOwner(ActionType.SEND_MESSAGE, component, "владелец", 100)).result
        assertEquals(GateResult.ALLOW, result(route.component))
        assertEquals(GateResult.DENY, result("ChatLink: ответ в телеграме"))
        assertEquals(GateResult.DENY, result(route.copy(owner = 8).component))
        assertEquals(GateResult.DENY, result(route.copy(bot = 1).component))
    }

    @Test fun onlyDirectResponseToTheExactMessage() {
        assertTrue(route.answeredBy(reply, 42, 11))
        for (other in listOf(
            reply.copy(chatId = -10, privateChat = false, chatType = "supergroup"),
            reply.copy(chatType = "group"), reply.copy(chatId = 8), reply.copy(fromId = 8),
            reply.copy(fromId = 8, chatId = 8), reply.copy(senderChatId = -1),
            reply.copy(fromIsBot = true), reply.copy(forwarded = true), reply.copy(edited = true),
            reply.copy(replyToFromId = 41), reply.copy(replyToMessageId = null),
            reply.copy(replyToMessageId = 10), reply.copy(text = ""), reply.copy(messageId = 11)
        )) assertFalse(route.answeredBy(other, 42, 11))
        assertFalse(route.answeredBy(reply, 41, 11))
        assertFalse(route.answeredBy(reply, 42, 0))
    }

    @Test fun oldAnswerDoesNotUnlockANewTurn() {
        assertEquals(125L, OwnerFirst.replyAt(42, 120, 120, 125))
        assertEquals(140L, OwnerFirst.replyAt(140, 120, 120, 125))
        assertEquals(42L, OwnerFirst.replyAt(42, 130, 120, 125))
        assertEquals(42L, OwnerFirst.replyAt(42, 120, 120, 0))
        assertNull(OwnerFirst.replyAt(null, null, 0, 0))
    }
}
