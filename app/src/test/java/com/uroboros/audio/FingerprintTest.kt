package com.uroboros.audio

import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Отпечаток ([Fingerprint]) на синтетике: та же последовательность нот с
 * шумом — совпадение, другая последовательность — различение, короткая —
 * отказ.
 */
class FingerprintTest {

    private val sr = 16000

    /** Две последовательности двухголосных интервалов со сменой каждые 0.4 с. */
    private fun track(seq: List<Pair<Double, Double>>, sec: Double, seed: Long = 5): DoubleArray {
        val rnd = Random(seed)
        val out = DoubleArray((sec * sr).toInt())
        val frame = (0.4 * sr).toInt()
        for (i in out.indices) {
            val (a, b) = seq[(i / frame) % seq.size]
            out[i] = 0.4 * (sin(2 * PI * a * i / sr) + sin(2 * PI * b * i / sr))
        }
        return out
    }

    private fun withNoise(pcm: DoubleArray, amp: Double, seed: Long = 9): DoubleArray {
        val rnd = Random(seed)
        return DoubleArray(pcm.size) { i -> pcm[i] + (rnd.nextDouble() * 2 - 1) * amp }
    }

    private val trackA = track(listOf(261.63 to 329.63, 392.0 to 493.88), 5.0)

    @Test
    fun `та же запись с шумом — тот же отпечаток`() {
        val clean = Fingerprint.of(trackA, sr)
        val noisy = Fingerprint.of(withNoise(trackA, 0.01), sr)
        assertTrue("чистый пуст", clean.isNotBlank())
        assertTrue("шумный пуст", noisy.isNotBlank())
        val o = Fingerprint.overlap(clean, noisy)
        assertTrue("перекрытие $o", o >= Fingerprint.SAME)
    }

    @Test
    fun `другая последовательность — другой отпечаток`() {
        val other = Fingerprint.of(track(listOf(293.66 to 369.99, 440.0 to 554.37), 5.0), sr)
        val o = Fingerprint.overlap(Fingerprint.of(trackA, sr), other)
        assertTrue("перекрытие $o", o < 0.5)
    }

    @Test
    fun `короче нормы — отпечатка нет, и это не ошибка`() {
        assertEquals("", Fingerprint.of(trackA.copyOf((1.0 * sr).toInt()), sr))
        assertEquals(0.0, Fingerprint.overlap("", ""), 0.0)
    }

    @Test
    fun `громкость не меняет отпечаток`() {
        val loud = Fingerprint.of(DoubleArray(trackA.size) { trackA[it] * 0.5 }, sr)
        val o = Fingerprint.overlap(Fingerprint.of(trackA, sr), loud)
        assertTrue("перекрытие $o", o >= Fingerprint.SAME)
    }
}
