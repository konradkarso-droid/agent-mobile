package com.uroboros.audio

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Прибор «настроение» ([MoodMeter]) на синтетике: ровная база судит ровную
 * реплику «ровно», поднявшийся голос — «подъём», уставший — «спад», без базы
 * и без голоса — честный отказ.
 */
class MoodMeterTest {

    private val sr = 16000

    private fun buzz(f0Hz: Double, n: Int): DoubleArray =
        DoubleArray(n) { i ->
            var v = 0.0
            for (k in 1..10) v += sin(2 * PI * k * f0Hz * i / sr) / k
            v / 3.0
        }

    /** Реплика: [bursts] слогоподобных всплесков в секунду, тон [f0], громкость [amp]. */
    private fun utter(f0: Double, bursts: Double, amp: Double, sec: Double = 4.0): DoubleArray {
        val n = (sec * sr).toInt()
        val cycle = sr / bursts
        val tone = buzz(f0, sr)
        return DoubleArray(n) { i ->
            if ((i % cycle.toInt()) < cycle / 2) tone[i % sr] * amp else 0.0
        }
    }

    private fun axes(f0: Double, bursts: Double, amp: Double): Prosody.Axes =
        Prosody.of(utter(f0, bursts, amp), sr)

    @Test
    fun `базы мало — прибор не судит`() {
        val base = MoodMeter.Baseline()
        val v = base.judge(axes(120.0, 1.5, 0.3))
        assertEquals(MoodMeter.Word.NO_BASE, v.word)
        assertTrue(MoodMeter.line(v).contains("не сужу"))
    }

    @Test
    fun `ровная реплика к ровной базе — ровно`() {
        val base = MoodMeter.Baseline()
        repeat(4) { base.absorb(axes(120.0, 1.5, 0.3)) }
        val v = base.judge(axes(120.0, 1.5, 0.3))
        assertEquals(MoodMeter.Word.EVEN, v.word)
        assertTrue(MoodMeter.line(v).contains("ровно к базе"))
    }

    @Test
    fun `громко быстро высоко — подъём, уверенно`() {
        val base = MoodMeter.Baseline()
        repeat(4) { base.absorb(axes(120.0, 1.5, 0.3)) }
        val v = base.judge(axes(180.0, 3.0, 0.5))
        assertEquals(MoodMeter.Word.RISE, v.word)
        assertTrue(v.certain)
        assertTrue(v.zF0!! > MoodMeter.Z_STEP)
        assertTrue(v.zRate!! > MoodMeter.Z_STEP)
        assertTrue(MoodMeter.line(v).contains("подъём"))
        assertTrue(MoodMeter.line(v).contains("база 4 реплик"))
    }

    @Test
    fun `тихо медленно низко — спад`() {
        val base = MoodMeter.Baseline()
        repeat(4) { base.absorb(axes(120.0, 1.5, 0.3)) }
        val v = base.judge(axes(90.0, 0.8, 0.15))
        assertEquals(MoodMeter.Word.FALL, v.word)
        assertTrue(v.zF0!! < -MoodMeter.Z_STEP)
        assertTrue(MoodMeter.line(v).contains("спад"))
    }

    @Test
    fun `одинаково ровная база не гасит отличие — десятая доля разброса`() {
        val base = MoodMeter.Baseline()
        repeat(4) { base.absorb(axes(120.0, 1.5, 0.3)) }
        val v = base.judge(axes(180.0, 3.0, 0.5))
        // σ базы нулевая, но вердикт всё равно подъём — страховка разброса
        assertFalse(v.word == MoodMeter.Word.EVEN)
    }

    @Test
    fun `голоса нет — не сужу`() {
        val base = MoodMeter.Baseline()
        repeat(4) { base.absorb(axes(120.0, 1.5, 0.3)) }
        val v = base.judge(Prosody.of(DoubleArray(sr * 4), sr))
        assertEquals(MoodMeter.Word.NO_VOICE, v.word)
        assertTrue(MoodMeter.line(v).contains("голоса нет"))
    }
}
