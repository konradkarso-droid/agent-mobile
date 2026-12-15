package com.uroboros.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Разбор настройки микрофона ([MicTuning]): источник и эффекты для живого
 * замера на устройстве (разбор тракта, PR #254, замечание F3). Файл
 * настройки, не договор: битое и чужое — молча дефолты, запись не роняется.
 */
class MicTuningTest {

    @Test
    fun `пусто и мусор - молча дефолты`() {
        assertEquals(MicTuning(), MicTuning.of(""))
        assertEquals(MicTuning(), MicTuning.of("что попало\nбез ключей"))
    }

    @Test
    fun `источник голос-распознавание разбирается`() {
        val t = MicTuning.of("источник: голос-распознавание")
        assertEquals(MicTuning.Source.VOICE_RECOGNITION, t.source)
        assertTrue(t.nonDefault)
        assertEquals("запись: голос-распознавание", t.lineName)
    }

    @Test
    fun `эффекты включаются по строкам, порядок любой`() {
        val t = MicTuning.of("шумодав: вкл\nагк: вкл")
        assertTrue(t.noise && t.agc)
        assertEquals(MicTuning.Source.MIC, t.source)
        assertEquals("запись: микрофон + шумодав + агк", t.lineName)
    }

    @Test
    fun `выкл - честное значение, не только отсутствие вкл`() {
        val t = MicTuning.of("шумодав: выкл\nагк: выкл")
        assertFalse(t.noise || t.agc)
        assertFalse(t.nonDefault)
    }

    @Test
    fun `чужие значения ключей - дефолт, не ошибка`() {
        val t = MicTuning.of("источник: телефон\nшумодав: наверное\nагк: 1")
        assertEquals(MicTuning(), t)
    }

    @Test
    fun `ключи без двоеточия и пустые строки не роняют разбор`() {
        val t = MicTuning.of("\nисточник\nшумодав: вкл\n\n")
        assertTrue(t.noise)
        assertEquals(MicTuning.Source.MIC, t.source)
    }

    @Test
    fun `полная настройка - строка ленты несёт всё`() {
        val t = MicTuning.of("источник: голос-распознавание\nшумодав: вкл\nагк: вкл")
        assertEquals("запись: голос-распознавание + шумодав + агк", t.lineName)
        assertTrue(t.nonDefault)
    }

    @Test
    fun `wav разбирается и виден в строке`() {
        val t = MicTuning.of("wav: вкл")
        assertTrue(t.wav)
        assertTrue(t.nonDefault)
        assertEquals("запись: микрофон + wav", t.lineName)
    }

    @Test
    fun `wav выкл и чужое значение - дефолт, не ошибка`() {
        assertFalse(MicTuning.of("wav: выкл").wav)
        assertFalse(MicTuning.of("wav: да").wav)
        assertFalse(MicTuning.of("wav: вкл").copy(wav = false).wav)
        assertFalse(MicTuning.of("wav: выкл").nonDefault)
    }

    @Test
    fun `полная настройка с wav - строка несёт всё, порядок любой`() {
        val t = MicTuning.of("wav: вкл\nагк: вкл\nисточник: голос-распознавание\nшумодав: вкл")
        assertTrue(t.wav && t.noise && t.agc)
        assertEquals("запись: голос-распознавание + шумодав + агк + wav", t.lineName)
    }
}
