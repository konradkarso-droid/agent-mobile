package com.uroboros.initiative

import com.uroboros.initiative.DeskInitiative.Kind
import com.uroboros.memory.desk.Promises
import com.uroboros.memory.dream.CuriosityFollowUp
import com.uroboros.memory.dream.Gaps
import com.uroboros.memory.dream.SelfClaim
import org.junit.Assert.*
import org.junit.Test

class DeskInitiativeTest {
    private val now = 5 * Promises.TERM_MS
    private val promise = Promises.Promise("Проверю колодку рубанка.", "Проверь колодку рубанка.",
        now - CuriosityFollowUp.MIN_AGE_MS, false)
    private val turn = Gaps.Turn("Из какого дерева сделана колодка моего рубанка?",
        "Не могу сказать, из какого дерева колодка рубанка.", 1)
    private val reply = DeskInitiative.Reply(turn, emptyList(), true)

    @Test fun oneNewGapCanOfferALocalLookup() {
        val offer = DeskInitiative.choose(reply, listOf(promise), "night", now)!!
        assertEquals(Kind.GAP, offer.kind)
        assertEquals(turn.question, offer.query)
        assertNull(offer.promise)
        assertEquals(offer.identity, DeskInitiative.choose(reply.copy(before = Gaps.of(listOf(turn))),
            emptyList(), null, now)!!.identity)
    }

    @Test fun pastAnswerTakesPriorityAndCannotTriggerASearch() {
        val answer = "Колодка рубанка не деревянная."
        val history = Gaps.of(listOf(turn, Gaps.Turn(answer, "Спасибо.", 1)))
        val offer = DeskInitiative.choose(reply.copy(before = history), listOf(promise), "night", now)!!
        assertEquals(Kind.RECALL, offer.kind)
        assertTrue(answer in offer.detail)
        assertTrue(turn.answer in offer.detail)
        assertNull(offer.query)
    }

    @Test fun noLookupForAPersonARefusalAnAskedQuestionOrAnUnreadArchive() {
        val asked = turn.copy(answer = turn.answer + " А из чего колодка рубанка?")
        val personal = Gaps.Turn("Что знаешь обо мне?", "В моих записях нет информации о вас.", 1)
        for (case in listOf(reply.copy(before = null), reply.copy(searchAllowed = false),
            reply.copy(turn = personal), reply.copy(turn = asked), reply.copy(before = Gaps.of(listOf(asked))),
            reply.copy(turn = turn.copy(answer = "Не знаю.")))) {
            assertNull(DeskInitiative.choose(case, emptyList(), null, now))
        }
    }

    @Test fun unsupportedStatementIsPresentedForReviewOnly() {
        val claim = SelfClaim.Claim("Мне снился рубанок.", SelfClaim.Kind.DREAM, setOf("рубанок"))
        val found = SelfClaim.Unsupported(claim, listOf("рубанок"))
        val offer = DeskInitiative.choose(reply.copy(unsupported = found), listOf(promise), "night", now)!!
        assertEquals(Kind.CLAIM, offer.kind)
        assertTrue(claim.sentence in offer.detail)
        assertNull(offer.query)
    }

    @Test fun onlyPersonalMatureScreenPromiseIsEligible() {
        val chat = Promises.To("ему", "с ним", "группа", "chat:123")
        for (p in listOf(promise.copy(to = chat), promise.copy(together = true), promise.copy(asked = null),
            promise.copy(at = now - Promises.TERM_MS - 1), promise.copy(at = promise.at + 1), promise.copy(at = now + 1))) {
            assertNull(DeskInitiative.choose(null, listOf(p), null, now))
        }
        val offer = DeskInitiative.choose(null, listOf(promise), "night", now)!!
        assertEquals(Kind.PROMISE, offer.kind)
        assertEquals(promise, offer.promise)
        assertNull(offer.query)
    }

    @Test fun seenPromiseDoesNotHideCuriosityOrDrainBacklog() {
        val list = listOf(promise, promise.copy(at = promise.at - 1))
        val next = DeskInitiative.choose(null, list, "42/7,8", now) { it == promise }
        assertEquals(Kind.CURIOSITY, next?.kind)
        assertNull(DeskInitiative.choose(null, list, null, now) { it == promise })
    }

    @Test fun curiosityRequiresAReadySourceAndDoesNotCarryTheRecords() {
        assertNull(DeskInitiative.choose(null, emptyList(), null, now))
        val first = DeskInitiative.choose(null, emptyList(), "42/7,8", now)!!
        assertEquals(Kind.CURIOSITY, first.kind)
        assertFalse("42/7,8" in first.detail)
        assertNull(first.query)
        assertNotEquals(first.identity, DeskInitiative.choose(null, emptyList(), "43/7,8", now)!!.identity)
    }
}
