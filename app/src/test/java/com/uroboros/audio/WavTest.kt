package com.uroboros.audio

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Тиски стенда ([Wav]): круг «записал → прочитал» не теряет ни отсчёта,
 * чужие байты честно не читаются.
 */
class WavTest {

    private val sr = 16000
    private val sine = DoubleArray(sr) { i -> 0.5 * sin(2 * PI * 220.0 * i / sr) }

    @Test
    fun `круг записи-чтения сохраняет сигнал`() {
        val back = Wav.read(Wav.write(sine, sr))!!
        assertEquals(sr, back.second)
        assertEquals(sine.size, back.first.size)
        for (i in sine.indices) assertEquals(sine[i], back.first[i], 1.0 / 32767.0)
    }

    @Test
    fun `выход за шкалу обрезается, а не заворачивается`() {
        val clipped = Wav.read(Wav.write(doubleArrayOf(2.0, -2.0, 0.5), sr))!!
        assertEquals(1.0, clipped.first[0], 0.001)
        assertEquals(-1.0, clipped.first[1], 0.001)
    }

    @Test
    fun `чужие байты — null`() {
        assertNull(Wav.read(ByteArray(100) { 1 }))
        assertNull(Wav.read(ByteArray(0)))
        val stereo = Wav.write(sine, sr).also { it[22] = 2.toByte() } // каналы = 2
        assertNull(Wav.read(stereo))
    }

    @Test
    fun `записанный WAV начинается с RIFF WAVE`() {
        val bytes = Wav.write(sine, sr)
        assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(bytes, 8, 4, Charsets.US_ASCII))
        assertTrue(bytes.size > 44)
    }
}
