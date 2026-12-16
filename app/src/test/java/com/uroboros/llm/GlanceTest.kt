package com.uroboros.llm

import com.uroboros.safety.DeviceSafetyWatchdog
import com.uroboros.safety.PowerState
import com.uroboros.safety.SafetySensors
import com.uroboros.safety.SafetyZone
import com.uroboros.safety.ThermalStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class GlanceTest {

    @Test
    fun `описание инструмента стоит в стене последним, после пустой строки`() {
        val wall = BuildSelfDescription.compose("стена", listOf("а"), listOf("нажито"), tools = Glance.WALL_BLOCK)

        assertTrue(wall.startsWith("стена\nа\nнажито\n\n# Tools"))
        assertTrue(wall.endsWith("</tool_call>"))
        assertTrue(wall.contains("\"name\": \"${Glance.TOOL_NAME}\""))
    }

    @Test
    fun `без инструментов стена прежняя`() {
        assertEquals("стена\nа", BuildSelfDescription.compose("стена", listOf("а")))
    }

    @Test
    fun `вызов дописывается к сказанному до него`() {
        assertTrue(Glance.callMessage("").startsWith(Glance.CALL_OPEN))
        assertTrue(Glance.callMessage("Сейчас гляну. ").startsWith("Сейчас гляну.\n${Glance.CALL_OPEN}"))
        assertTrue(Glance.callMessage("").endsWith("</tool_call>"))
    }

    @Test
    fun `ответ приборов — шапка, время, доска в обёртке`() {
        val at = Calendar.getInstance().apply { set(2026, Calendar.OCTOBER, 1, 20, 14) }.timeInMillis

        assertEquals(
            "<tool_response>\nМои приборы сейчас:\nСейчас: четверг, 1 октября 2026, 20:14\nЗона: норма\n</tool_response>",
            Glance.response("Зона: норма", at),
        )
    }

    @Test
    fun `пустая доска сказана словами`() {
        assertTrue(Glance.response("").contains("Приборы мне сейчас не видны."))
    }

    @Test
    fun `слово о приборах — доска по вопросу`() {
        assertEquals("записей", Glance.asksInstruments("Исправляю. Сейчас тоже.\nСколько у тебя записей в памяти?"))
        assertEquals("температура", Glance.asksInstruments("Какая у тебя температура?"))
        assertEquals("модели", Glance.asksInstruments("На какой ты модели?"))
        assertEquals("пообещал", Glance.asksInstruments("Что ты мне пообещал?"))
        assertEquals("перегреваешься", Glance.asksInstruments("Ты не перегреваешься?"))
        assertEquals("батарея", Glance.asksInstruments("Батарея не садится?"))
        assertEquals("час", Glance.asksInstruments("Который час?"))
        assertEquals("времени", Glance.asksInstruments("Сколько времени?"))
        assertEquals("заряд", Glance.asksInstruments("ЗАРЯД какой?"))
    }

    @Test
    fun `без слова о приборах - молчит`() {
        assertNull(Glance.asksInstruments("Привет, как дела?"))
        assertNull(Glance.asksInstruments("Пинг?"))
        assertNull(Glance.asksInstruments("Исправляю. Сейчас тоже."))
        assertNull(Glance.asksInstruments("Напомни мне завтра написать Насте."))
        assertNull(Glance.asksInstruments("Часть кода готова"))
        assertNull(Glance.asksInstruments(""))
    }

    @Test
    fun `слово-триггер - просьба, gate отказывает сторожем и занятостью, в норме пускает`() {
        assertNull(Glance.deskByWordRefusal(watchdogRefusal = null, generationRunning = false, voiceSpeaking = false, micRecording = false))
        assertEquals(
            "устройство в критической зоне (перегрев или разряд)",
            Glance.deskByWordRefusal("устройство в критической зоне (перегрев или разряд)", false, false, false),
        )
        assertEquals("идёт генерация ответа", Glance.deskByWordRefusal(null, true, false, false))
        assertEquals("идёт голосовой ход", Glance.deskByWordRefusal(null, false, true, false))
        assertEquals("идёт запись с микрофона", Glance.deskByWordRefusal(null, false, false, true))
    }

    @Test
    fun `тёплый телефон на поддельных датчиках - доске отказано теми же словами, что долгой работе`() {
        // По образцу DeviceSafetyWatchdogTest: поддельные датчики, тёплая
        // батарея (50°C и выше) даёт критическую зону - и gate называет отказ
        // словами сторожа, теми же, что долгой работе. Норма и без хода -
        // показывает.
        rig { r ->
            r.power.value = battery(50.0)
            r.awaitZone(SafetyZone.CRITICAL)
            assertEquals(
                "устройство в критической зоне (перегрев или разряд)",
                Glance.deskByWordRefusal(r.watchdog.longRunBlockReason(), false, false, false),
            )
            r.power.value = battery(36.0)
            r.awaitZone(SafetyZone.COMFORT)
            assertNull(r.watchdog.longRunBlockReason())
            assertNull(Glance.deskByWordRefusal(r.watchdog.longRunBlockReason(), false, false, false))
        }
    }

    /** Стенд сторожа на поддельных датчиках - тот же приём, что у DeviceSafetyWatchdogTest. */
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
        val power = MutableStateFlow(PowerState(0.0, PowerState.UNKNOWN_PERCENT, false, false))
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val watchdog = DeviceSafetyWatchdog(FakeSensors(thermal, power), scope)

        fun close() = scope.cancel()

        fun awaitZone(expected: SafetyZone) {
            runBlocking { withTimeout(10_000) { watchdog.zone.first { it == expected } } }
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

    private fun battery(celsius: Double, percent: Int = 80, charging: Boolean = false) =
        PowerState(celsius, percent, charging, true)
}
