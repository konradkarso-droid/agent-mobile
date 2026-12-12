package com.uroboros.audio

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Участки речи ([VoicedParts]) на всплесках с паузами: где открылся, где
 * закрылся, что отброшено как щелчок.
 */
class VoicedPartsTest {

    private val sr = 16000

    private fun burst(sec: Double, loudAmp: Double = 0.3): DoubleArray {
        val rnd = Random(11)
        val n = (sec * sr).toInt()
        return DoubleArray(n) { i ->
            val inBurst = (i % (2 * sr)) < sr // секунду шума, секунду тишины
            if (inBurst) (rnd.nextDouble() * 2 - 1) * loudAmp else 0.0
        }
    }

    @Test
    fun `всплески чередуются с паузами — участки по числу всплесков`() {
        val segs = VoicedParts.segments(burst(6.0), sr)
        assertEquals(3, segs.size)
        assertEquals(0.0, segs[0].startSec, 0.1)
        assertEquals(1.0, segs[0].endSec, 0.15) // закрытие после выдержки
        assertEquals(2.0, segs[1].startSec, 0.1)
        assertEquals(4.0, segs[2].startSec, 0.1)
    }

    @Test
    fun `тишина — участков нет, и это не ошибка`() {
        assertTrue(VoicedParts.segments(DoubleArray(sr * 4), sr).isEmpty())
    }

    @Test
    fun `щелчок короче нормы — не участок`() {
        val pcm = DoubleArray(sr * 2)
        val rnd = Random(3)
        for (i in 0 until sr / 20) pcm[i] = (rnd.nextDouble() * 2 - 1) * 0.5 // 50 мс
        assertTrue(VoicedParts.segments(pcm, sr).isEmpty())
    }

    @Test
    fun `запас по краям не выходит за запись`() {
        val seg = VoicedParts.Segment(0.05, 0.9)
        val padded = VoicedParts.padded(seg, totalSec = 1.0)
        assertEquals(0.0, padded.startSec, 0.0)
        assertEquals(1.0, padded.endSec, 0.0)
    }

    @Test
    fun `строка прибора называет участки или их отсутствие`() {
        val with = VoicedParts.segments(burst(2.5), sr)
        assertTrue(VoicedParts.line(with, 2.5, 3).contains("участк"))
        val empty = VoicedParts.line(emptyList(), 4.0, 1)
        assertTrue(empty.contains("тишина"))
    }
}
