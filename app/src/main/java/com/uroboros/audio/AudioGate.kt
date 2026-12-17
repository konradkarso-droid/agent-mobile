package com.uroboros.audio

import com.uroboros.safety.SafetyZone

/** Чистое решение, можно ли тратить ресурсы устройства на голос сейчас. */
object AudioGate {

    sealed interface Decision {
        data object Allow : Decision
        data class Refuse(val reason: String) : Decision
    }

    fun of(zone: SafetyZone, speaking: Boolean): Decision {
        if (!speaking || zone == SafetyZone.COMFORT) return Decision.Allow
        val reason = when (zone) {
            SafetyZone.COMFORT -> return Decision.Allow
            SafetyZone.WARNING -> "нагрев"
            SafetyZone.FATIGUE -> "утомление"
            SafetyZone.CRITICAL -> "критическая"
        }
        return Decision.Refuse(reason)
    }
}
