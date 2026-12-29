package com.uroboros.stand

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneStandTest {
    private val pin = "A".repeat(64)
    private val key = "t".repeat(32)

    @Test fun stableRequestScopeIgnoresRotatedKey() {
        val first = PhoneStand.pairing("192.168.1.5:8766", pin, key)
        val second = PhoneStand.pairing("192.168.1.5:8766", pin, "n".repeat(32))
        assertEquals(PhoneStand.fingerprint(first, "один"), PhoneStand.fingerprint(second, "один"))
        assertNotEquals(PhoneStand.fingerprint(first, "один"), PhoneStand.fingerprint(first, "два"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun refusesPublicDestination() {
        PhoneStand.pairing("8.8.8.8:8766", pin, key)
    }

    @Test(expected = IllegalArgumentException::class)
    fun refusesOversizeByBytes() {
        val pair = PhoneStand.pairing("192.168.1.5:8766", pin, key)
        PhoneStand.fingerprint(pair, "я".repeat(7000))
    }

    @Test fun receiptCannotCreateOrReplaceAnOrder() {
        var stored: String? = null
        val store = { value: String -> stored = value; true }
        assertThrows(IllegalStateException::class.java) { PhoneStand.requestId(null, true, store) }
        assertEquals(null, stored)
        assertThrows(IllegalStateException::class.java) { PhoneStand.requestId(null, false) { false } }
        val id = PhoneStand.requestId(null, false, store)
        assertEquals(id, stored)
        for (read in listOf(true, false)) {
            assertEquals(id, PhoneStand.requestId(stored, read) { error("Запись не нужна") })
            assertThrows(IllegalArgumentException::class.java) { PhoneStand.requestId("../$id", read, store) }
            assertEquals(id, stored)
        }
    }

    @Test fun changedComputerAndTextHaveDifferentNumbers() {
        val pair = PhoneStand.pairing("192.168.1.5:8766", pin, key)
        val scope = PhoneStand.fingerprint(pair, "ёж 🦔")
        assertNotEquals(scope, PhoneStand.fingerprint(pair.copy(pin = "b".repeat(64)), "ёж 🦔"))
        assertNotEquals(scope, PhoneStand.fingerprint(pair.copy(address = "192.168.1.5:8767"), "ёж 🦔"))
        assertNotEquals(scope, PhoneStand.fingerprint(pair, "ёж"))
    }

    @Test fun onlySuccessfulCompletedTextCanBecomeAnAttachment() {
        val done = JSONObject().put("state", "done").put("text", "ёж 🦔")
        assertEquals("ёж 🦔", PhoneStand.answer(200, done))
        assertThrows(IllegalStateException::class.java) { PhoneStand.answer(404, done) }
        for (state in listOf("absent", "failed", "unknown", "running", "conflict", "budget", "other")) {
            assertThrows(IllegalStateException::class.java) { PhoneStand.answer(200, done.put("state", state)) }
        }
        for (bad in listOf("  ", 42, JSONObject.NULL)) {
            assertThrows(IllegalStateException::class.java) {
                PhoneStand.answer(200, done.put("state", "done").put("text", bad))
            }
        }
        val refusal = assertThrows(IllegalStateException::class.java) { PhoneStand.answer(401, null) }
        assertTrue(refusal.message.orEmpty().contains("Ключ"))
    }
}
