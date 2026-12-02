package com.uroboros.stand

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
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
}
