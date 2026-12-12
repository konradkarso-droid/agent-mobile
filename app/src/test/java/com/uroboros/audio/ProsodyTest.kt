package com.uroboros.audio

import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Оси просодии ([Prosody]) на сигналах с известным ответом: пилообразный
 * тон, шум, слогоподобные всплески, тёмный и белый шум.
 */
class ProsodyTest {

    private val sr = 16000

    /** «Гласноподобный» сигнал: сумма первых десяти гармоник — сильная периодичность. */
    private fun buzz(f0Hz: Double, sec: Double, amp: Double): DoubleArray {
        val n = (sec * sr).toInt()
        return DoubleArray(n) { i ->
            var v = 0.0
            for (k in 1..10) v += sin(2 * PI * k * f0Hz * i / sr) / k
            v * amp / 3.0
        }
    }

    /** Всплески тона со скважностью 2: [burstHz] всплесков в секунду. */
    private fun bursts(f0Hz: Double, burstHz: Double, sec: Double, amp: Double): DoubleArray {
        val n = (sec * sr).toInt()
        val cycle = sr / burstHz
        return DoubleArray(n) { i -> if ((i % cycle.toInt()) < cycle / 2) buzz(f0Hz, 1.0, amp)[i % sr] else 0.0 }
    }

    private fun noise(sec: Double, amp: Double, seed: Long = 5): DoubleArray {
        val rnd = Random(seed)
        return DoubleArray((sec * sr).toInt()) { (rnd.nextDouble() * 2 - 1) * amp }
    }

    private fun lowpass(pcm: DoubleArray, window: Int): DoubleArray {
        val out = DoubleArray(pcm.size)
        for (i in out.indices) {
            var s = 0.0
            var c = 0
            for (j in i - window + 1..i) if (j >= 0) { s += pcm[j]; c++ }
            out[i] = s / c
        }
        return out
    }

    @Test
    fun `тон 120 Гц находится автокорреляцией`() {
        val axes = Prosody.of(buzz(120.0, 2.0, 0.4), sr)
        assertNotNull(axes.f0Hz)
        assertTrue("тон ${axes.f0Hz}", axes.f0Hz!! in 110.0..130.0)
    }

    @Test
    fun `шум без периодичности — тона нет`() {
        val axes = Prosody.of(noise(2.0, 0.3), sr)
        assertNull(axes.f0Hz)
    }

    @Test
    fun `слоги считаются по подъёмам огибающей`() {
        val axes = Prosody.of(bursts(120.0, 2.0, 5.0, 0.4), sr)
        assertNotNull(axes.rateSylPerSec)
        assertTrue("темп ${axes.rateSylPerSec}", axes.rateSylPerSec!! in 1.5..2.5)
    }

    @Test
    fun `тёмный шум наклонистее белого`() {
        val white = Prosody.of(noise(2.0, 0.4), sr).tiltDbPerOct!!
        val dark = Prosody.of(lowpass(noise(2.0, 0.4), 32), sr).tiltDbPerOct!!
        assertTrue("белый $white, тёмный $dark", dark < white - 5.0)
    }

    @Test
    fun `паузы между всплесками видны`() {
        val n = (5 * sr).toInt()
        val cycle = sr / 1.0
        val pcm = DoubleArray(n) { i ->
            if ((i % cycle.toInt()) < cycle * 0.25) buzz(120.0, 1.0, 0.4)[i % sr] else 0.0
        }
        val axes = Prosody.of(pcm, sr)
        assertTrue("пауз ${axes.pauseShare}", (axes.pauseShare ?: 0.0) > 0.4)
    }
}
