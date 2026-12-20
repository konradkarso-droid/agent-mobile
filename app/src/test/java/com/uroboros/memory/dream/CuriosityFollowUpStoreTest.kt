package com.uroboros.memory.dream

import android.content.SharedPreferences
import com.uroboros.initiative.DeskInitiative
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
}
