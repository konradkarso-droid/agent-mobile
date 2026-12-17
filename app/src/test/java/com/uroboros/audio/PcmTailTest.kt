package com.uroboros.audio

import org.junit.Assert.assertEquals
import org.junit.Test

class PcmTailTest {

    private fun chunks(vararg sizes: Int): List<ShortArray> =
        sizes.map { n -> ShortArray(n) { i -> (i % 32768).toShort() } }

    @Test
    fun `хвост короче записи берёт только последние отсчёты`() {
        val c = chunks(100, 100, 100)
        val t = PcmTail.tail(c, 50)
        assertEquals(50, t.size)
        assertEquals(c[2][50] / 32768.0, t[0], 1e-9)
        assertEquals(c[2][99] / 32768.0, t[49], 1e-9)
    }

    @Test
    fun `хвост длиннее записи отдаёт всю запись`() {
        val c = chunks(10, 10)
        assertEquals(20, PcmTail.tail(c, 1000).size)
    }

    @Test
    fun `окно не выделяет память под пропущенное`() {
        val c = chunks(1000, 1000, 1000)
        assertEquals(100, PcmTail.tail(c, 100).size)
    }

    @Test
    fun `пустые чанки дают пустой хвост`() {
        assertEquals(0, PcmTail.tail(emptyList(), 100).size)
    }
}
