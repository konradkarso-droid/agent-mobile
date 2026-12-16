package com.uroboros.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * MicLine — строка ленты приложения о записи с экрана (кнопка-микрофон
 * рядом с «+», docs/audio.md п.8). Где сверено: canned-PCM на все ветки
 * прибора — тот же набор, что у HeardTest и AudioKindTest, строки
 * утверждены замером, не наугад; длительность — стенные миллисекунды.
 * Живой прогон — кнопкой на устройстве владельца.
 */
class MicLineTest {

    private val sr = AudioKind.SAMPLE_RATE

    /** «Речь»: плато шума 0.25 с через паузы 0.25 с — дышит (замер: провалы 6%). */
    private fun speechPcm(sec: Double = 3.0): DoubleArray {
        val rnd = kotlin.random.Random(5)
        val n = (sec * sr).toInt()
        val out = DoubleArray(n)
        var t = 0.0
        while (t < sec) {
            val block = minOf(0.25, sec - t)
            val from = (t * sr).toInt()
            val to = ((t + block) * sr).toInt()
            for (i in from until to) out[i] = (rnd.nextDouble() * 2 - 1) * 0.8
            t += 0.5
        }
        return out
    }

    /** «Музыка»: нота 440 Гц — тон собирает спектр (замер: тональность 99%). */
    private fun musicPcm(sec: Double = 3.0): DoubleArray =
        DoubleArray((sec * sr).toInt()) { i -> kotlin.math.sin(2.0 * kotlin.math.PI * 440.0 * i / sr) * 0.5 }

    // ------------------------------------------------------------------ вердикт

    @Test
    fun `речь с экрана - та же форма вердикта, что у вложений`() {
        assertEquals(
            "Слух с экрана: речь — провалы 6% при черте 2% · 3.1 с",
            MicLine.line(speechPcm(), 3050),
        )
    }

    @Test
    fun `музыка с экрана - тональность при черте`() {
        assertEquals(
            "Слух с экрана: музыка — тональность 99% при черте 33% · 3.0 с",
            MicLine.line(musicPcm(), 2990),
        )
    }

    @Test
    fun `тишина с экрана - громкие при черте`() {
        assertEquals(
            "Слух с экрана: тишина — громкие 0% при черте 10% · 4.0 с",
            MicLine.line(DoubleArray((3.0 * sr).toInt()) { 1e-4 }, 4016),
        )
    }

    @Test
    fun `сплошной шум с экрана - неясно, с числом`() {
        val rnd = kotlin.random.Random(9)
        val pcm = DoubleArray((3.0 * sr).toInt()) { (rnd.nextDouble() * 2 - 1) * 0.8 }
        assertEquals(
            "Слух с экрана: сплошной звук без пауз — провалы 0% при черте 2% · 7.0 с",
            MicLine.line(pcm, 7032),
        )
    }

    @Test
    fun `неясно с экрана - слова без ручательства, как у вложений`() {
        val rnd = kotlin.random.Random(9)
        val pcm = DoubleArray((3.0 * sr).toInt()) { (rnd.nextDouble() * 2 - 1) * 0.8 }
        assertEquals(
            "Слух с экрана: сплошной звук без пауз — провалы 0% при черте 2%" +
                " · слова: «привет» (без ручательства) · 7.0 с",
            MicLine.line(pcm, 7032, asrWords("привет")),
        )
    }

    @Test
    fun `короче секунды - прибор не судит, стенные доли честны`() {
        assertEquals(
            "Слух с экрана: короче секунды, не сужу · 0.3 с",
            MicLine.line(DoubleArray((0.3 * sr).toInt()) { 1e-2 }, 305),
        )
    }

    // ------------------------------------------------------------------ слова

    /** ASR-подмена: слова заготовлены, движок не грузится. */
    private fun asrWords(
        text: String?,
        reason: String? = null,
        spentMs: Long = 0,
        vadMs: Long = -1,
    ) = object : Engines.AsrEngine {
        override fun transcribe(pcm: DoubleArray) =
            if (text != null) Engines.AsrText.of(text, "стенд", 1)
                .let { it.copy(spentMs = spentMs, vadMs = vadMs) }
            else Engines.AsrText(null, reason ?: "модель слов не загружена", "стенд", 0, spentMs, vadMs)
    }

    @Test
    fun `речь с экрана - слова тем же движком, что у вложений`() {
        assertEquals(
            "Слух с экрана: речь — провалы 6% при черте 2% · слова: «привет» · 3.1 с",
            MicLine.line(speechPcm(), 3050, asrWords("привет")),
        )
    }

    @Test
    fun `движок промолчал - причина названа на экране`() {
        assertEquals(
            "Слух с экрана: речь — провалы 6% при черте 2% · слова не прочитаны — движок слов (whisper) молчит: модель слов не загружена · 3.1 с",
            MicLine.line(speechPcm(), 3050, asrWords(null)),
        )
    }

    @Test
    fun `отказ слов на экране - движок назван, декода нет, слух и слова раздельны`() {
        val line = MicLine.line(
            speechPcm(), 3050,
            asrWords(null, reason = "в папке моделей нет ggml-*.bin — модель слов не положена"),
        )
        assertTrue(line, line.contains("речь — провалы"))
        assertTrue(
            line,
            line.contains("слова не прочитаны — движок слов (whisper) молчит: в папке моделей нет ggml-*.bin — модель слов не положена"),
        )
        assertFalse(line, line.contains("декод"))
    }

    @Test
    fun `слова измеримы - время движка и VAD-остаток в строке живого замера`() {
        // Замер порогов VAD и выбор модели base/small читаются прямо
        // со строки ленты — отдельный экран не нужен.
        assertEquals(
            "Слух с экрана: речь — провалы 6% при черте 2% · " +
                "слова: «привет» · 0.8 с на 3.0 с · VAD оставил 2.4 из 3.0 с · 3.1 с",
            MicLine.line(speechPcm(), 3050, asrWords("привет", spentMs = 800, vadMs = 2400)),
        )
    }

    @Test
    fun `нестандартная настройка записи - видна в строке ленты`() {
        // Живой замер источника/эффектов (PR #254, F3) читается с той же
        // строки: настройка по умолчанию строку не шумит.
        assertEquals(
            "Слух с экрана: речь — провалы 6% при черте 2% · слова: «привет» · " +
                "запись: голос-распознавание + шумодав · 3.1 с",
            MicLine.line(
                speechPcm(), 3050, asrWords("привет"),
                MicTuning(MicTuning.Source.VOICE_RECOGNITION, noise = true),
            ),
        )
    }

    @Test
    fun `подмена без измерений - времени и VAD в строке нет`() {
        // Дефолты AsrText (spentMs=0, vadMs=-1): строка не врёт нулями —
        // тесты и заглушки меряют молча.
        assertEquals(
            "Слух с экрана: речь — провалы 6% при черте 2% · слова: «привет» · 3.1 с",
            MicLine.line(speechPcm(), 3050, asrWords("привет", spentMs = 0, vadMs = -1)),
        )
    }

    @Test
    fun `read отдаёт готовые слова и вызывает ASR один раз`() {
        var calls = 0
        val asr = object : Engines.AsrEngine {
            override fun transcribe(pcm: DoubleArray): Engines.AsrText {
                calls++
                return Engines.AsrText.of("привет", "стенд", 1)
            }
        }
        val read = MicLine.read(speechPcm(), 3050, asr)
        assertEquals(1, calls)
        assertEquals("привет", read.words?.text)
        assertEquals(AudioKind.Kind.SPEECH, read.metered.kind)
        assertTrue(read.line.contains("слова: «привет»"))
    }

    @Test
    fun `сохранение wav в настройке - виден в строке ленты`() {
        // Корпус шумных записей (PR #254, F5): строка показывает, что
        // запись ушла в файл — замер сверяет файл со строкой.
        assertEquals(
            "Слух с экрана: речь — провалы 6% при черте 2% · слова: «привет» · " +
                "запись: микрофон + wav · 3.1 с",
            MicLine.line(
                speechPcm(), 3050, asrWords("привет"),
                MicTuning(wav = true),
            ),
        )
    }

    @Test
    fun `настройка по умолчанию - строка без приписки`() {
        assertEquals(
            "Слух с экрана: речь — провалы 6% при черте 2% · слова: «привет» · 3.1 с",
            MicLine.line(speechPcm(), 3050, asrWords("привет"), MicTuning()),
        )
    }

    @Test
    fun `музыка с экрана - слов не спрашивают, строка прежняя`() {
        assertEquals(
            "Слух с экрана: музыка — тональность 99% при черте 33% · 3.0 с",
            MicLine.line(musicPcm(), 2990, asrWords("выдуманная строка песни")),
        )
    }

    @Test
    fun `ASR не подан - строка прежняя, без слов`() {
        assertEquals(
            "Слух с экрана: речь — провалы 6% при черте 2% · 3.1 с",
            MicLine.line(speechPcm(), 3050),
        )
    }
}
