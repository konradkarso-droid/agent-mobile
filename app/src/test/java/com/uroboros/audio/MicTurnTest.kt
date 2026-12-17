package com.uroboros.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MicTurnTest {

    private val sampleRate = AudioKind.SAMPLE_RATE

    private fun speechPcm(seconds: Double = 3.0): DoubleArray {
        val random = kotlin.random.Random(5)
        val count = (seconds * sampleRate).toInt()
        val pcm = DoubleArray(count)
        var t = 0.0
        while (t < seconds) {
            val block = minOf(0.25, seconds - t)
            val from = (t * sampleRate).toInt()
            val to = ((t + block) * sampleRate).toInt()
            for (i in from until to) pcm[i] = (random.nextDouble() * 2 - 1) * 0.8
            t += 0.5
        }
        return pcm
    }

    private fun musicPcm(seconds: Double = 3.0): DoubleArray =
        DoubleArray((seconds * sampleRate).toInt()) { i ->
            kotlin.math.sin(2.0 * kotlin.math.PI * 440.0 * i / sampleRate) * 0.5
        }

    private fun metered(pcm: DoubleArray) = AudioKind.meter(pcm, sampleRate)

    private fun words(text: String?, reason: String? = null) =
        text?.let { Engines.AsrText.of(it, "стенд", 1) }
            ?: Engines.AsrText(null, reason, "стенд", 0)

    @Test
    fun `вопрос в наушниках становится репликой`() {
        assertEquals(
            MicTurn.Read.Turn("привет мир"),
            MicTurn.of(metered(speechPcm()), words(" привет \n мир "), headphones = true),
        )
    }

    @Test
    fun `без наушников речь не становится репликой`() {
        assertEquals(
            MicTurn.Read.NotTurn("без наушников"),
            MicTurn.of(metered(speechPcm()), words("привет"), headphones = false),
        )
    }

    @Test
    fun `музыка остаётся строкой прибора`() {
        assertEquals(
            MicTurn.Read.NotTurn("музыка"),
            MicTurn.of(metered(musicPcm()), words("выдуманные слова"), headphones = true),
        )
    }

    @Test
    fun `тишина остаётся строкой прибора`() {
        assertEquals(
            MicTurn.Read.NotTurn("тишина"),
            MicTurn.of(metered(DoubleArray(3 * sampleRate) { 1e-4 }), null, headphones = true),
        )
    }

    @Test
    fun `короче секунды прибор не считает репликой`() {
        assertEquals(
            MicTurn.Read.NotTurn("короче секунды, не сужу"),
            MicTurn.of(metered(DoubleArray((0.3 * sampleRate).toInt()) { 1e-2 }), null, headphones = true),
        )
    }

    @Test
    fun `неясно не становится репликой`() {
        val random = kotlin.random.Random(9)
        val pcm = DoubleArray(3 * sampleRate) { (random.nextDouble() * 2 - 1) * 0.8 }
        assertEquals(
            MicTurn.Read.NotTurn("неясно: сплошной звук без пауз"),
            MicTurn.of(metered(pcm), words("какие-то слова"), headphones = true),
        )
    }

    @Test
    fun `молчание движка не становится пустой репликой`() {
        val result = MicTurn.of(metered(speechPcm()), words(null, "модель не загружена"), headphones = true)
        assertTrue(result is MicTurn.Read.NotTurn)
        assertEquals("движок молчит: модель не загружена", (result as MicTurn.Read.NotTurn).why)
    }
}
