package com.uroboros.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Сверка честного даунсэмпла. Синтетика с заранее известным ответом:
 * постоянный уровень, тон в полосе, тон ЗА полосой. Последний — главный:
 * он отличает фильтр от бокса-3 (бокс оставляет ложный тон 6 кГц —
 * заворот 10 кГц в полосу при прореживании втрое). Числа в комментариях —
 * посчитаны синтетикой при разборе тракта (PR #254, замечание A), живой
 * прирост разборчивости — docs/checklist/SLOVA_DAUNSEMPL_2026-12-15.md.
 */
class Decimate3Test {

    private val rate48 = 48000

    private fun tone(hz: Double, seconds: Double = 1.0, amp: Int = 20000): ShortArray {
        val n = (rate48 * seconds).toInt()
        return ShortArray(n) { (amp * sin(2 * PI * hz * it / rate48)).roundToInt().toShort() }
    }

    private fun rms(x: DoubleArray, skip: Int = 100): Double {
        val inner = x.copyOfRange(skip, x.size - skip)
        return sqrt(inner.sumOf { it * it } / inner.size)
    }

    /** Прежний перевод тракта — для сравнения в тесте, не для продажи. */
    private fun box3(pcm: ShortArray): DoubleArray {
        val n = pcm.size / 3
        return DoubleArray(n) { i ->
            ((pcm[3 * i] + pcm[3 * i + 1] + pcm[3 * i + 2]) / 3.0) / 32768.0
        }
    }

    @Test fun `ядро нормировано на единицу`() {
        assertEquals(1.0, Decimate3.KERNEL.sum(), 1e-9)
        assertEquals(63, Decimate3.KERNEL.size)
    }

    @Test fun `постоянный уровень проходит без изменения`() {
        val x = ShortArray(48000) { 1000 }
        val y = Decimate3.of(x).copyOfRange(100, 15000)
        assertTrue(y.all { abs(it * 32768.0 - 1000.0) < 1e-6 })
    }

    @Test fun `тон 1 кГц сохраняется`() {
        val y = Decimate3.of(tone(1000.0))
        assertEquals(0.6104, y.copyOfRange(100, y.size - 100).maxOf { abs(it) }, 0.002)
    }

    @Test fun `тон 10 кГц подавлен, а не завёрнут`() {
        val y = Decimate3.of(tone(10000.0))
        assertTrue("остаток ${rms(y)}", rms(y) < 1e-3)   // синтетика: ~3.1e-5
    }

    @Test fun `бокс-3 на том же тоне оставляет ложный тон`() {
        val x = tone(10000.0)
        val lie = rms(box3(x))
        val honest = rms(Decimate3.of(x))
        assertTrue("бокс $lie, FIR $honest", lie > 0.1 && honest < 1e-3)
        assertTrue(lie / honest > 1000)
    }

    @Test fun `длина выхода — треть входа`() {
        val x = ShortArray(48001) { 0 }
        assertEquals(16000, Decimate3.of(x).size)
    }

    @Test fun `обрезка по from и len соблюдается`() {
        val x = tone(1000.0)
        val y = Decimate3.of(x, from = 4800, len = 9600)   // 0.1..0.3 с
        assertEquals(3200, y.size)
        assertTrue(y.any { abs(it) > 0.5 })
    }

    @Test fun `короткий или битый вход — пустой выход, не падение`() {
        assertEquals(0, Decimate3.of(ShortArray(2)).size)
        assertEquals(0, Decimate3.of(ShortArray(100), from = 90, len = 50).size)
        assertEquals(0, Decimate3.of(ShortArray(100), from = -1).size)
    }
}
