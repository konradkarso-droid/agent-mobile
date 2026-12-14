package com.uroboros.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Нарезка ответа на фразы и строка прибора «Голос» (Speech, docs/audio.md
 * п. 9). Чистая логика — тесты JVM без устройства.
 *
 * ГЛАВНОЕ ЗДЕСЬ: молчание всегда названо причиной (Speech.meter) — строка
 * без причины читалась бы как «прозвучало молча»; длинная фраза режется —
 * пауза между фразами плановая, а не тишина.
 *
 * ЧЕГО ФАЙЛ НЕ ДОКАЗЫВАЕТ: что фразы ЗВУЧАТ без разрывов — это конвейер
 * и RTF движка на устройстве; здесь — только форма нарезки и строки.
 */
class SpeechTest {

    @Test
    fun `пустой ответ — пустой список`() {
        assertTrue(Speech.phrases("").isEmpty())
        assertTrue(Speech.phrases("   \n  ").isEmpty())
    }

    @Test
    fun `короткий ответ — одна фраза, как написан`() {
        assertEquals(listOf("Слушаю."), Speech.phrases("Слушаю."))
        assertEquals(listOf("Да, нашёл.", "Иду дальше."), Speech.phrases("Да, нашёл. Иду дальше."))
    }

    @Test
    fun `первая фраза длинная — режется по запятой для раннего старта`() {
        val answer = "Выполню это так: сначала я посмотрю на приборы и соберу их показания, " +
            "потом сравню с прошлым разом, и только затем скажу, что изменилось."
        val phrases = Speech.phrases(answer)
        assertTrue("фраз больше одной: ${phrases.size}", phrases.size > 1)
        // Первая фраза короче порога — голос начнётся рано.
        assertTrue(phrases.first().length <= Speech.FIRST_SPLIT_CHARS)
        // Текст не потерялся и не изменился: склейка кусков через пробел — исходный ответ.
        assertEquals(answer, phrases.joinToString(" "))
    }

    @Test
    fun `длинная фраза режется по потолку и не теряет слов`() {
        val word = "привет"
        val long = (1..60).joinToString(", ") { "$word-$it" }
        val phrases = Speech.phrases(long)
        assertTrue(phrases.size > 1)
        assertTrue("каждая фраза не длиннее потолка: ${phrases.maxOf { it.length }}", phrases.all { it.length <= Speech.HARD_LIMIT_CHARS })
        // Ни один кусок не потерялся: все 60 слов на месте.
        assertEquals(60, phrases.joinToString(" ").split("$word-").size - 1)
    }

    @Test
    fun `переносы строк и вопросительные знаки — границы`() {
        assertEquals(
            listOf("Строка раз.", "Строка два?", "Три!"),
            Speech.phrases("Строка раз.\nСтрока два?\nТри!"),
        )
    }

    @Test
    fun `строка прибора — договорил`() {
        val line = Speech.meter(
            Speech.Said(
                engine = "ruslan",
                spokenPhrases = 12,
                totalPhrases = 12,
                synthSeconds = 3.6,
                audioSeconds = 12.0,
                interruptedBy = null,
                silentReason = null,
            )
        )
        assertEquals("Голос: ruslan · фраз 12 из 12 · 12.0 с · синтез к звуку 0.30", line)
    }

    @Test
    fun `строка прибора — прерван, кем назван`() {
        val line = Speech.meter(
            Speech.Said(
                engine = "ruslan",
                spokenPhrases = 4,
                totalPhrases = 12,
                synthSeconds = 2.0,
                audioSeconds = 5.0,
                interruptedBy = "новый вопрос",
                silentReason = null,
            )
        )
        assertTrue(line.contains("фраз 4 из 12"))
        assertTrue(line.contains("прерван — новый вопрос"))
    }

    @Test
    fun `строка прибора — молчание всегда с причиной`() {
        val line = Speech.meter(Speech.Said(null, 0, 0, 0.0, 0.0, null, "модель голоса не скачана"))
        assertEquals("Голос: молчу — модель голоса не скачана", line)
    }

    @Test
    fun `строка прибора — нечего было произносить`() {
        val line = Speech.meter(Speech.Said(null, 0, 0, 0.0, 0.0, null, null))
        assertTrue(line.contains("молчал"))
    }

    @Test
    fun `RTF больше единицы — строка показывает, а не прячет`() {
        val line = Speech.meter(
            Speech.Said("системный", 3, 3, synthSeconds = 10.0, audioSeconds = 5.0, interruptedBy = null, silentReason = null)
        )
        assertTrue(line.contains("синтез к звуку 2.00"))
    }

    @Test
    fun `числа потолков — в заявленной области`() {
        // Потолок фразы больше раннего старта: иначе потолок резал бы всё
        // раньше, чем ранний старт вообще успел бы сработать.
        assertTrue(Speech.HARD_LIMIT_CHARS > Speech.FIRST_SPLIT_CHARS)
        assertTrue(Speech.FIRST_SPLIT_CHARS in 40..120)
        assertTrue(Speech.HARD_LIMIT_CHARS in 150..300)
    }
}
