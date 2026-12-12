package com.uroboros.audio

import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ядро [Dsp] на сигналах, где ответ известен заранее: синус — тон в своём
 * классе, шум — ровный спектр. Всё на 16 кГц, как у приборов.
 */
class DspTest {

    private val sr = 16000

    private fun sine(hz: Double, sec: Double, amp: Double = 0.5): DoubleArray {
        val n = (sec * sr).toInt()
        return DoubleArray(n) { i -> amp * sin(2 * PI * hz * i / sr) }
    }

    private fun noise(sec: Double, amp: Double, seed: Long = 7): DoubleArray {
        val rnd = Random(seed)
        return DoubleArray((sec * sr).toInt()) { (rnd.nextDouble() * 2 - 1) * amp }
    }

    private fun frame(pcm: DoubleArray): DoubleArray = pcm.copyOf(Dsp.FRAME)

    @Test
    fun `синус даёт пик спектра в своём бине`() {
        val mag = Dsp.magnitudes(frame(sine(440.0, 1.0)), Dsp.hann(Dsp.FRAME))
        var top = 0
        for (k in mag.indices) if (mag[k] > mag[top]) top = k
        // 440 Гц · 2048 / 16000 = 56.32 — бин 56
        assertEquals(56, top)
        assertEquals(437.5, top * sr / (2.0 * mag.size), 1.0)
    }

    @Test
    fun `ля первой октавы попадает в девятый класс хромы`() {
        val chroma = Dsp.chroma(Dsp.magnitudes(frame(sine(440.0, 1.0)), Dsp.hann(Dsp.FRAME)), sr)
        var top = 0
        for (c in 1 until 12) if (chroma[c] > chroma[top]) top = c
        assertEquals(9, top)
        assertTrue("доля класса ${chroma[top]}", chroma[top] > 0.9)
    }

    @Test
    fun `шум размазан по классам — сильнейший не выделяется`() {
        val chroma = Dsp.chroma(Dsp.magnitudes(frame(noise(1.0, 0.5)), Dsp.hann(Dsp.FRAME)), sr)
        assertTrue(chroma.max() < 0.2)
    }

    @Test
    fun `тон плоский, шум ровный — flatness их различает`() {
        val flatSine = Dsp.flatness(Dsp.magnitudes(frame(sine(440.0, 1.0)), Dsp.hann(Dsp.FRAME)))
        val flatNoise = Dsp.flatness(Dsp.magnitudes(frame(noise(1.0, 0.5)), Dsp.hann(Dsp.FRAME)))
        assertTrue("тон $flatSine", flatSine < 0.05)
        assertTrue("шум $flatNoise", flatNoise > 0.3)
    }

    @Test
    fun `flux нулевой на ровном тоне и растёт на смене ноты`() {
        val w = Dsp.hann(Dsp.FRAME)
        val steady = sine(440.0, 0.3)
        val prev = Dsp.magnitudes(steady.copyOfRange(0, Dsp.FRAME), w)
        val same = Dsp.magnitudes(steady.copyOfRange(Dsp.FRAME, 2 * Dsp.FRAME), w)
        val changed = Dsp.magnitudes(frame(sine(1320.0, 1.0)), w)
        assertTrue(Dsp.flux(same, prev) < Dsp.flux(changed, prev))
        assertEquals(0.0, Dsp.flux(prev, null), 0.0)
    }

    @Test
    fun `zcr тона мал, шума — около половины`() {
        assertTrue(Dsp.zcr(frame(sine(440.0, 1.0))) < 0.1)
        assertTrue(Dsp.zcr(frame(noise(1.0, 0.5))) > 0.35)
        assertEquals(0.0, Dsp.rms(DoubleArray(Dsp.FRAME)), 0.0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `не степень двойки — require`() {
        Dsp.fft(DoubleArray(1000), DoubleArray(1000))
    }
}
