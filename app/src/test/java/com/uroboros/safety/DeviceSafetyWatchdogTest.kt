package com.uroboros.safety

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Пороги сторожа и сводка зоны, на поддельных датчиках ([SafetySensors]):
 * телефон не нужен. Числа здесь — нынешние пороги сторожа; меняя порог,
 * меняют и этот тест, иначе он красный.
 *
 * Чтобы доказать, что показание дошло до зоны, а не зона просто осталась
 * прежней, каждый случай, кроме критического, начинается с заведомо
 * критического показания: сначала ждём критическую зону, потом подаём
 * проверяемое показание и ждём ожидаемую.
 */
class DeviceSafetyWatchdogTest {

    private class FakeSensors(
        private val thermal: Flow<Int>,
        private val power: Flow<PowerState>,
    ) : SafetySensors {
        override fun thermalStatus(): Flow<Int> = thermal
        override fun powerState(): Flow<PowerState> = power
        override val headroomReadable: Boolean = false
        override fun headroom(): Float = Float.NaN
        override fun headroomThresholdsText(): String = ""
        override fun pollThermalStatus(): Int? = null
        override fun pollPowerState(): PowerState? = null
    }

    private class Rig {
        val thermal = MutableStateFlow(ThermalStatus.NONE)
        val power = MutableStateFlow(UNREAD)
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val watchdog = DeviceSafetyWatchdog(FakeSensors(thermal, power), scope)

        fun close() = scope.cancel()

        fun awaitZone(expected: SafetyZone) {
            runBlocking { withTimeout(WAIT_MS) { watchdog.zone.first { it == expected } } }
        }

        fun awaitPercent(percent: Int) {
            runBlocking { withTimeout(WAIT_MS) { watchdog.power.first { it.percent == percent } } }
        }

        /** Подать показание и дождаться зоны; см. описание класса про заведомо критическое. */
        fun feed(state: PowerState, expected: SafetyZone) {
            if (expected != SafetyZone.CRITICAL) {
                power.value = battery(60.0)
                awaitZone(SafetyZone.CRITICAL)
            }
            power.value = state
            awaitZone(expected)
        }
    }

    private fun <T> rig(block: (Rig) -> T): T {
        val r = Rig()
        try {
            return block(r)
        } finally {
            r.close()
        }
    }

    @Test
    fun `температура батареи даёт зону по порогам 40, 45 и 50 градусов`() {
        val cases = listOf(
            39.9 to SafetyZone.COMFORT,
            40.0 to SafetyZone.WARNING,
            44.9 to SafetyZone.WARNING,
            45.0 to SafetyZone.FATIGUE,
            49.9 to SafetyZone.FATIGUE,
            50.0 to SafetyZone.CRITICAL,
        )
        for ((celsius, expected) in cases) {
            rig { it.feed(battery(celsius), expected) }
        }
    }

    @Test
    fun `заряд ниже 15 процентов без зарядки критический, с зарядкой нет`() {
        rig { it.feed(battery(30.0, percent = 14), SafetyZone.CRITICAL) }
        rig { it.feed(battery(30.0, percent = 15), SafetyZone.COMFORT) }
        rig { it.feed(battery(30.0, percent = 5, charging = true), SafetyZone.COMFORT) }
    }

    @Test
    fun `берётся строже из оценки системы и оценки батареи`() = rig { r ->
        r.thermal.value = ThermalStatus.SEVERE
        r.power.value = battery(30.0)
        r.awaitZone(SafetyZone.FATIGUE)

        r.power.value = battery(50.0)
        r.awaitZone(SafetyZone.CRITICAL)

        r.thermal.value = ThermalStatus.NONE
        r.power.value = battery(41.0)
        r.awaitZone(SafetyZone.WARNING)
    }

    @Test
    fun `непрочитанные температура и заряд зону не поднимают`() {
        rig { it.feed(UNREAD, SafetyZone.COMFORT) }
    }

    @Test
    fun `долгая работа разрешена от 30 процентов без зарядки`() = rig { r ->
        r.power.value = battery(30.0, percent = 29)
        r.awaitPercent(29)
        assertFalse(r.watchdog.canStartLongRun)
        assertEquals("заряд 29% без зарядки, нужно от 30%", r.watchdog.longRunBlockReason())

        r.power.value = battery(30.0, percent = 30)
        r.awaitPercent(30)
        assertTrue(r.watchdog.canStartLongRun)
        assertNull(r.watchdog.longRunBlockReason())
    }

    @Test
    fun `с зарядкой долгая работа разрешена при любом заряде`() = rig { r ->
        r.power.value = battery(30.0, percent = 5, charging = true)
        r.awaitPercent(5)
        assertTrue(r.watchdog.canStartLongRun)
        assertNull(r.watchdog.longRunBlockReason())
    }

    @Test
    fun `в критической зоне долгая работа запрещена`() = rig { r ->
        r.power.value = battery(50.0)
        r.awaitZone(SafetyZone.CRITICAL)
        assertFalse(r.watchdog.canStartLongRun)
        assertEquals("устройство в критической зоне (перегрев или разряд)", r.watchdog.longRunBlockReason())
    }

    /**
     * Закрепляет известную слабость, а не достоинство: если источник молчит,
     * зона остаётся «норма», и долгая работа разрешена. Отличить молчание от
     * «не жарко» можно только по метке наблюдения. Тест нужен, чтобы эту
     * границу нельзя было изменить молча.
     */
    @Test
    fun `датчики молчат - зона норма, а метка показаний батареи пуста`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val silent = DeviceSafetyWatchdog(FakeSensors(MutableStateFlow(ThermalStatus.NONE), emptyFlow()), scope)
            assertEquals(SafetyZone.COMFORT, silent.zone.value)
            assertTrue(silent.canStartLongRun)
            assertNull(silent.zoneObservation().powerLastAtMs)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `показание батареи оставляет метку времени`() = rig { r ->
        r.power.value = battery(30.0, percent = 77)
        r.awaitPercent(77)
        assertNotNull(r.watchdog.zoneObservation().powerLastAtMs)
    }

    private companion object {
        const val WAIT_MS = 5_000L

        val UNREAD = PowerState(
            temperatureCelsius = 0.0,
            percent = PowerState.UNKNOWN_PERCENT,
            charging = false,
            temperatureKnown = false,
        )

        fun battery(celsius: Double, percent: Int = 80, charging: Boolean = false) = PowerState(
            temperatureCelsius = celsius,
            percent = percent,
            charging = charging,
            temperatureKnown = true,
        )
    }
}
