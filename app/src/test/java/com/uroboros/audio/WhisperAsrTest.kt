package com.uroboros.audio

import com.uroboros.audio.android.AudioNative
import com.uroboros.whisper_lib.WhisperEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ASR на whisper_lib ([WhisperAsr]): слова проходят в строку прибора,
 * каждая причина молчания названа — движка нет, модель не открылась,
 * распознавание не удалось, речи нет. Шов — открытые методы
 * [WhisperEngine], нативная библиотека в тестах не грузится.
 */
class WhisperAsrTest {

    /** Движок-подмена: отвечает заготовленным, не трогая JNI. */
    private class Fake(
        private val loadedNow: Boolean = true,
        private val error: String? = null,
        private val words: WhisperEngine.Words? = null,
    ) : WhisperEngine("/sdcard/ggml-base-q5_1.bin") {
        override val loaded get() = loadedNow
        override val lastError get() = error
        override fun transcribe(pcm: FloatArray): WhisperEngine.Words? = words
    }

    @Test
    fun `слова ложатся в итог прибора`() {
        val r = AudioNative.whisper(Fake(words = WhisperEngine.Words("привет, как дела", 2)))
            .transcribe(DoubleArray(16000))
        assertEquals("привет, как дела", r.text)
        assertEquals("whisper ggml-base-q5_1", r.engine)
        assertEquals(2, r.segments)
        val line = Engines.asrLine(r, 100)
        assertTrue(line.contains("«привет, как дела»"))
        assertTrue(line.contains("whisper ggml-base-q5_1"))
        assertTrue(line.contains("участков 2"))
    }

    @Test
    fun `движка нет — причина названа, текста нет`() {
        val r = WhisperAsr(null).transcribe(DoubleArray(16000))
        assertTrue(r.text == null)
        assertTrue(r.reason!!.contains("модель слов не загружена"))
        val line = Engines.asrLine(r, 0)
        assertTrue(line.startsWith("Распознавание речи: "))
        assertTrue(line.contains("модель слов не загружена"))
    }

    @Test
    fun `модель не открылась — причина от движка`() {
        val r = AudioNative.whisper(Fake(loadedNow = false, error = "файл битый"))
            .transcribe(DoubleArray(16000))
        assertTrue(r.text == null)
        assertEquals("файл битый", r.reason)
        assertEquals("whisper ggml-base-q5_1", r.engine)
    }

    @Test
    fun `распознавание не удалось — причина от движка`() {
        val r = AudioNative.whisper(Fake(error = "распознавание не удалось"))
            .transcribe(DoubleArray(16000))
        assertTrue(r.text == null)
        assertTrue(r.reason!!.contains("распознавание"))
    }

    @Test
    fun `пустой текст — речи нет, не ошибка`() {
        val r = AudioNative.whisper(Fake(words = WhisperEngine.Words("  ", 0)))
            .transcribe(DoubleArray(16000))
        assertTrue(r.text == null)
        assertEquals("речь не найдена", r.reason)
        assertEquals(0, r.segments)
    }

    @Test
    fun `снятые по «не речь» участки — числом в причине молчания`() {
        val r = AudioNative.whisper(Fake(words = WhisperEngine.Words("  ", 1, dropped = 3)))
            .transcribe(DoubleArray(16000))
        assertTrue(r.text == null)
        assertEquals("речь не найдена (снято участков: 3)", r.reason)
        assertEquals(1, r.segments)
    }

    @Test
    fun `имя движка — по файлу модели`() {
        assertEquals(
            "whisper ggml-base-q5_1",
            WhisperEngine("/каталог/ggml-base-q5_1.bin").engineName,
        )
    }

    @Test
    fun `время движка и VAD-остаток едут в итог — живой замер читает их`() {
        val r = AudioNative.whisper(
            Fake(words = WhisperEngine.Words("привет", 1, vadMs = 4200, spentMs = 800)),
        ).transcribe(DoubleArray(16000 * 6))
        assertEquals(800L, r.spentMs)
        assertEquals(4200L, r.vadMs)
        // Форма строки — как у «Голос: RTF»: движок мерил — время в строке
        val line = Engines.wordsMeasured(r, 6.0)
        assertTrue(line.contains("0.8 с на 6.0 с"))
        assertTrue(line.contains("VAD оставил 4.2 из 6.0 с"))
    }

    @Test
    fun `подмена без измерений — строка времени не врёт нулями`() {
        // Дефолты Words (vadMs=-1, spentMs=0) — движок не мерил:
        // ни времени, ни VAD в строке быть не должно.
        val r = AudioNative.whisper(Fake(words = WhisperEngine.Words("привет", 1)))
            .transcribe(DoubleArray(16000 * 3))
        assertEquals("", Engines.wordsMeasured(r, 3.0))
    }

    @Test
    fun `VAD нашёл ноль речи — остаток честно нулевой, не пустой`() {
        // Свип порогов: порог задран — VAD срезал всё, речи нет,
        // но остаток 0.0 с виден — это и есть цена порога.
        val r = AudioNative.whisper(
            Fake(words = WhisperEngine.Words("  ", 0, vadMs = 0, spentMs = 300)),
        ).transcribe(DoubleArray(16000 * 5))
        assertTrue(r.text == null)
        val line = Engines.wordsMeasured(r, 5.0)
        assertTrue(line.contains("VAD оставил 0.0 из 5.0 с"))
    }
}
