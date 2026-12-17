package com.uroboros.audio

import com.uroboros.safety.SafetyZone
import org.junit.Assert.assertEquals
import org.junit.Test

class AudioGateTest {

    @Test
    fun `voice allowed only in comfort zone`() {
        assertEquals(AudioGate.Decision.Allow, AudioGate.of(SafetyZone.COMFORT, speaking = true))
        assertEquals(AudioGate.Decision.Refuse("нагрев"), AudioGate.of(SafetyZone.WARNING, speaking = true))
        assertEquals(AudioGate.Decision.Refuse("утомление"), AudioGate.of(SafetyZone.FATIGUE, speaking = true))
        assertEquals(AudioGate.Decision.Refuse("критическая"), AudioGate.of(SafetyZone.CRITICAL, speaking = true))
    }

    @Test
    fun `idle voice never refuses`() {
        SafetyZone.values().forEach { zone ->
            assertEquals(AudioGate.Decision.Allow, AudioGate.of(zone, speaking = false))
        }
    }
}
