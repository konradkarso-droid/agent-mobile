package com.uroboros.audio

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Движки-заглушки ([Engines]): несобранный ASR и отсутствующий плеер
 * обязаны назвать причину, а не промолчать — так же, как офлайновые строки
 * у прибора «смысл» (Meaning.offLine).
 */
class EnginesTest {

    @Test
    fun `несобранный ASR называет причину в строке`() {
        val r = Engines.NoAsr().transcribe(DoubleArray(16000))
        assertTrue(r.text == null)
        assertTrue(r.reason!!.contains("не собран"))
        val line = Engines.asrLine(r, 0)
        assertTrue(line.startsWith("Распознавание речи: "))
        assertTrue(line.contains("не собран"))
    }

    @Test
    fun `у EnergyVad имя движка видно в приборе`() {
        val vad = Engines.EnergyVad()
        assertTrue(vad.name.contains("энергия"))
        val segs = vad.segments(DoubleArray(16000), 16000)
        assertTrue(segs.isEmpty())
    }

    @Test
    fun `признанный текст ложится в строку целиком`() {
        val r = Engines.AsrText.of("привет, это тест", "whisper-base", 2)
        val line = Engines.asrLine(r, 12)
        assertTrue(line.contains("«привет, это тест»"))
        assertTrue(line.contains("whisper-base"))
        assertTrue(line.contains("участков 2"))
    }

    @Test
    fun `NoPlayer не ломает ход`() {
        Engines.NoPlayer().play(DoubleArray(100), 16000)
        Engines.NoPlayer().stop()
        assertTrue(Engines.NoPlayer().name.contains("нет"))
    }
}
