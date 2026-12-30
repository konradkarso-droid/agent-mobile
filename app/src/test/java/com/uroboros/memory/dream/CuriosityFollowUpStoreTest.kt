package com.uroboros.memory.dream

import android.content.SharedPreferences
import com.uroboros.initiative.DeskInitiative
import com.uroboros.initiative.StudyProbe
import com.uroboros.memory.desk.Promises
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy

class CuriosityFollowUpStoreTest {
    private val saved = mutableMapOf<String, Long>()
    private val now = 5 * Promises.TERM_MS

    // Два экземпляра читают одни и те же настройки, без Android и записи на диск.
    private val observations = mutableMapOf<String, Long>()
    private fun store() = CuriosityFollowUpStore(prefs(saved), prefs(observations))
    private fun prefs(saved: MutableMap<String, Long>): SharedPreferences {
        val editor = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences.Editor::class.java)) { self, method, args ->
            when (method.name) {
                "putLong" -> self.also { saved[args[0] as String] = args[1] as Long }
                "remove" -> self.also { saved.remove(args[0]) }
                "apply" -> null
                else -> error(method.name)
            }
        }
        val prefs = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java)) { _, method, args ->
            when (method.name) {
                "edit" -> editor
                "getAll" -> saved.toMap()
                "getLong" -> saved[args[0]] ?: args[1]
                "contains" -> saved.containsKey(args[0])
                else -> error(method.name)
            }
        }
        return prefs as SharedPreferences
    }

    @Test fun forecastBeforeShowingDoesNotClosePromisesAndOnlyCountsAnActualReplyOnce() {
        fun ask(n: Int): Promises.Promise {
            val p = Promises.Promise("Проверю рубанок.", "Проверь рубанок.", now - CuriosityFollowUp.MIN_AGE_MS - n, false)
            assertTrue(store().claim(DeskInitiative.choose(null, listOf(p), null, now)!!, now + 10 * n))
            assertFalse(store().closed(p))
            return p
        }
        for (n in 0..1) assertNotNull(store().resolve(ask(n), "Ты уже проверил", now + n * 10 + 1))
        val next = ask(2)
        assertTrue(observations.any { (key, at) -> key.endsWith("/true/WAIT") && at == now + 20 })
        assertNull(store().resolve(next, " ", now + 21))
        assertTrue(store().mirrorLine(now + 21).contains("жду ответа 1"))
        assertNull(store().resolve(next, "Может быть", now + 22))
        assertFalse(store().closed(next))
        val confirmed = ask(3)
        assertNotNull(store().resolve(confirmed, "Ты уже проверил", now + 31))
        assertNull(store().resolve(confirmed, "Больше не надо", now + 32))
        val cancelled = ask(4)
        assertNotNull(store().resolve(cancelled, "Больше не надо", now + 41))
        val line = store().mirrorLine(now + 42)
        for (part in listOf("неясно 1", "владельца 3", "снято 1", "совпало 1", "промахов 1", "без прогноза 2"))
            assertTrue(line, line.contains(part))
        ask(5)
        assertTrue(observations.any { (key, at) -> key.endsWith("/null/WAIT") && at == now + 50 })
        for (n in 6..14) ask(n)
        assertEquals(8, observations.size)
        assertTrue(store().closed(confirmed))
        assertTrue(observations.keys.all { it.matches(Regex("[a-f0-9]{64}/(null|true|false)/[A-Z]+")) })
        assertTrue(store().mirrorLine(now + 200 + Promises.TERM_MS).contains("пока нет"))
    }

    @Test fun ordinaryMarksTelegramAndSharedPromisesAreOutsideTheForecast() {
        val p = Promises.Promise("Проверю рубанок.", "Проверь рубанок.", now - CuriosityFollowUp.MIN_AGE_MS, false)
        val chat = Promises.To("ему", "с ним", "группа", "chat:123")
        store().note("other", p, now)
        store().note(CuriosityFollowUp.SCREEN, p, now)
        for (other in listOf(p.copy(to = chat), p.copy(together = true))) {
            assertNull(store().resolve(other, "Ты уже проверил", now + 1))
        }
        assertTrue(observations.isEmpty())
    }

    @Test fun sharingTheScreenMarkDoesNotConsumeAnotherChannel() {
        val promise = Promises.Promise("Проверю рубанок.", "Проверь рубанок.", now - CuriosityFollowUp.MIN_AGE_MS, false)
        val offer = DeskInitiative.choose(null, listOf(promise), null, now)!!
        assertTrue(store().claim(offer, now))
        assertFalse(store().claim(offer, now + 1))
        assertTrue(store().offered(CuriosityFollowUp.SCREEN, promise))
        assertFalse(store().offered("other", promise))
        val next = promise.copy(at = promise.at - 1)
        store().note(CuriosityFollowUp.SCREEN, next, now)
        assertFalse(store().claim(DeskInitiative.choose(null, listOf(next), null, now)!!, now))
        assertTrue(saved.keys.all { it.matches(Regex("[a-f0-9]{64}")) })
    }

    @Test fun differentEventsStaySeparateAndOldMarksExpire() {
        val offer = DeskInitiative.Offer(DeskInitiative.Kind.GAP, "рубанок", "пример")
        assertTrue(store().claim(offer, now))
        assertFalse(store().claim(offer.copy(detail = "другая подпись"), now))
        assertTrue(store().claim(offer.copy(kind = DeskInitiative.Kind.RECALL), now))
        assertTrue(store().claim(offer, now + Promises.TERM_MS + 1))
        assertEquals(1, saved.size)
    }

    @Test fun anOfferIsNotFulfilmentAndOnlyExplicitFeedbackClosesIt() {
        val p = Promises.Promise("Проверю рубанок.", "Проверь рубанок.", now - CuriosityFollowUp.MIN_AGE_MS, false)
        val chat = Promises.To("ему", "с ним", "группа", "chat:123")
        assertNull(store().resolve(p, "Ты уже проверил", now))
        assertTrue(store().claim(DeskInitiative.choose(null, listOf(p), null, now)!!, now))
        for (reply in listOf("да", "нет", "Ты уже проверил?", "Ты ещё не проверил",
            "Ты уже сделал другое", "Он сказал, что ты уже сделал", "Мне ещё нужно", "Я сам сделал")) {
            assertNull(reply, store().resolve(p, reply, now))
        }
        assertFalse(store().closed(p))
        assertNull(store().resolve(p.copy(to = chat), "Ты уже проверил", now))
        assertTrue(store().resolve(p, "Спасибо, ты уже это сделал!", now)!!.contains("по твоим словам"))
        assertTrue(store().closed(p))
        assertFalse(store().closed(p.copy(asked = "Другая просьба")))
        assertFalse(store().closed(p.copy(to = chat)))
        assertNull(store().resolve(p, "Больше не надо", now))
        val next = p.copy(at = p.at - 1)
        store().note(CuriosityFollowUp.SCREEN, next, now)
        assertTrue(store().resolve(next, "Мне это уже не нужно.", now)!!.contains("Снимаю"))
        assertTrue(store().closed(next))
        assertTrue(saved.keys.all { it.matches(Regex("[a-f0-9]{64}")) })
    }

    @Test fun onlyAnUnsettledReplySwitchesToAnotherDetailOnTheSameTopic() {
        val p = Promises.Promise("Проверю колодку рубанка.", "Проверь колодку рубанка.",
            now - CuriosityFollowUp.MIN_AGE_MS, false)
        val copy = p.copy(at = p.at - 1)
        val other = Promises.Promise("Проверю лезвие рубанка.", "Проверь лезвие рубанка.", p.at - 2, false)
        val board = listOf(p, copy, other)
        val text = "Колодка и лезвие рубанка опять люфтят."
        fun next(line: String = text, rows: List<Promises.Promise> = board) =
            CuriosityFollowUp.screenPromise(line, null, rows, now + 10, semantic = null) {
                store().screenMark(it, now + 10)
            }
        assertEquals(p, next().promise)
        assertTrue(store().claim(DeskInitiative.choose(null, board, null, now)!!, now))
        assertNull(store().resolve(p, " ", now + 1))
        assertFalse(next().changed)
        assertEquals(copy, next().promise)
        assertNull(store().resolve(p, "Ты ещё не проверил", now + 2))
        assertEquals(other, next().promise)
        assertTrue(next().changed)
        assertNotNull(next().reason)
        assertTrue(board.none { store().closed(it) })
        assertFalse(store().offered(CuriosityFollowUp.SCREEN, copy))
        assertTrue(saved.keys.all { it.matches(Regex("[a-f0-9]{64}")) })
        assertNull(next("Колодка рубанка опять люфтит.").promise)
        assertNull(next("Колодка и лезвие рубанка люфтят?").promise)
        assertNull(next(rows = listOf(p, other.copy(asked = p.asked))).promise)
        assertNull(next(rows = listOf(p, other.copy(together = true))).promise)
        assertNull(next(rows = listOf(p, other.copy(to = Promises.To("ему", "с ним", "чат", "42")))).promise)
        val fresh = p.copy(at = p.at + 1)
        assertEquals(fresh, next(rows = listOf(fresh) + board).promise)
        assertEquals(copy, next(rows = listOf(p.copy(asked = "Другая просьба."), copy)).promise)
        assertFalse(next(rows = listOf(p.copy(asked = "Другая просьба."), copy)).changed)
        // На входе без новой реплики доска не перебирает старые записи.
        assertNull(DeskInitiative.choose(null, board, null, now + 10) {
            store().offered(CuriosityFollowUp.SCREEN, it)
        })
    }

    @Test fun closedOrOnlySuggestedPromisesDoNotTeachTheFallback() {
        val p = Promises.Promise("Проверю колодку рубанка.", "Проверь колодку рубанка.",
            now - CuriosityFollowUp.MIN_AGE_MS, false)
        val next = p.copy(at = p.at - 1)
        store().note(CuriosityFollowUp.SCREEN, p, now)
        assertEquals(CuriosityFollowUp.PromiseMark.SEEN, store().screenMark(p, now))
        assertTrue(store().claim(DeskInitiative.choose(null, listOf(next), null, now)!!, now))
        assertNotNull(store().resolve(next, "Ты уже проверил", now + 1))
        assertEquals(CuriosityFollowUp.PromiseMark.SEEN, store().screenMark(next, now + 2))
        assertFalse(store().closed(p))
    }

    @Test fun evidenceChangesNextDecisionWithoutCastingAVoteForTheOwner() {
        val topic = CuriosityFollowUp.Check.REPAIR
        fun next(at: Long) = CuriosityFollowUp.interest("Кузница застряла на ремонте кода.", null,
            emptyList()) { store().weight(it, at) }
        assertNull(next(now))
        store().measured(topic, StudyProbe.Outcome.MISMATCH, now)
        assertEquals(topic, next(now + 1))
        store().measured(topic, StudyProbe.Outcome.UNKNOWN, now + 2)
        assertEquals(topic, next(now + 3))
        assertEquals(0, store().weight(CuriosityFollowUp.Check.QUOTE, now + 3))
        store().measured(topic, StudyProbe.Outcome.MATCH, now + 4)
        assertNull(next(now + 5))
        val card = DeskInitiative.Offer(DeskInitiative.Kind.TEST_CHANGE, "proof1", "Детали", check = topic)
        assertTrue(store().claim(card, now + 6))
        assertTrue(store().rate(card, false, now + 7))
        store().measured(topic, StudyProbe.Outcome.MISMATCH, now + 8)
        assertEquals(-1, store().weight(topic, now + 9))
        assertEquals(0, store().weight(topic, now + 9 + Promises.TERM_MS))
        assertTrue(saved.keys.all { it.length == 64 })
    }

    @Test fun ownerRatingChangesPriorityForThatSkillAndItExpires() {
        val topic = CuriosityFollowUp.Check.REPAIR
        val offer = DeskInitiative.Offer(DeskInitiative.Kind.TEST_CHANGE, "proof1", "Детали", check = topic)
        assertFalse(store().rate(offer, true, now))
        assertTrue(store().claim(offer, now))
        assertEquals(0, store().weight(topic, now))
        assertTrue(store().rate(offer, true, now + 1))
        assertFalse(store().rate(offer, false, now + 2))
        assertEquals(1, store().weight(topic, now + 3))
        assertEquals(0, store().weight(CuriosityFollowUp.Check.SPEAKER, now + 3))
        assertFalse(store().claim(offer, now + 4))
        val changed = offer.copy(identity = "proof2")
        assertTrue(store().claim(changed, now + 5))
        assertTrue(store().rate(changed, false, now + 6))
        assertEquals(-1, store().weight(topic, now + 7))
        assertEquals(0, store().weight(topic, now + 7 + Promises.TERM_MS))
        assertTrue(saved.keys.all { it.matches(Regex("[a-f0-9]{64}")) })
    }

    @Test fun observationsAndOwnerRatingsAreIndependent() {
        val tool = com.uroboros.initiative.LocalTools.Tool.BODY
        val offer = DeskInitiative.Offer(DeskInitiative.Kind.LOCAL, "local/$tool", "Проверка", tool = tool)
        store().observed(tool, false, now)
        assertTrue(store().missed(tool, now))
        assertFalse(store().alreadyShown(tool, now))
        store().observed(tool, true, now + 1)
        assertFalse(store().missed(tool, now + 1))
        assertEquals(0, store().preference(tool, now + 1))
        assertTrue(store().claim(offer, now + 2))
        assertTrue(store().alreadyShown(tool, now + 2))
        assertTrue(store().rate(offer, true, now + 3))
        assertFalse(store().rate(offer, false, now + 4))
        assertEquals(1, store().preference(tool, now + 4))
        assertEquals(0, store().preference(tool, now + 4 + Promises.TERM_MS))
        assertTrue(saved.keys.all { it.length == 64 })
    }
}
