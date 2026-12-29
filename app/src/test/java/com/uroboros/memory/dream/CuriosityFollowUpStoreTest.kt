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
    private fun store(): CuriosityFollowUpStore {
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
        return CuriosityFollowUpStore(prefs as SharedPreferences)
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
