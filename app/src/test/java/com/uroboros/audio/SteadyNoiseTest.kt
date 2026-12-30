package com.uroboros.audio

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class SteadyNoiseTest {
    private val sr = AudioKind.SAMPLE_RATE
    private fun tone(n: Int) = DoubleArray(n) { 0.2 * sin(2 * PI * 440 * it / sr) }

    @Test
    fun `тишина паузы и выход за бюджет оставляют тот же массив`() {
        val pauses = tone(3 * sr).also { it.fill(0.0, sr, 2 * sr) }
        for (x in listOf(DoubleArray(3 * sr), pauses, tone(sr), DoubleArray(60 * sr + 1) { 0.1 })) {
            assertSame(x, SteadyNoise.prepare(x) { true })
        }
    }

    @Test
    fun `устойчивый фон ослабляется без обрезки краёв и порчи оригинала`() {
        val x = tone(sr * 3 + 73)
        val before = x.copyOf()
        val out = requireNotNull(SteadyNoise.prepare(x) { true })
        assertArrayEquals(before, x, 0.0)
        assertNotSame(x, out)
        assertEquals(x.size, out.size)
        assertTrue(out.all { it.isFinite() && it in -1.0..1.0 })
        assertTrue(Dsp.rms(out) in Dsp.rms(x) * 0.48..Dsp.rms(x) * 0.6)
        assertTrue(Dsp.rms(out.takeLast(64).toDoubleArray()) > 0.01)
    }

    @Test
    fun `при остановке на середине звук не выдаётся`() {
        var count = 0
        assertNull(SteadyNoise.prepare(tone(sr * 4)) { ++count < 12 })
        assertEquals(12, count)
    }
}
