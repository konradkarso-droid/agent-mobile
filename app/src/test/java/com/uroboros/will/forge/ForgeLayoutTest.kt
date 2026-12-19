package com.uroboros.will.forge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ForgeLayoutTest {

    @Test
    fun `пути работы лежат внутри каталога заказа`() {
        assertEquals("forge/journal-archive/draft-2.kt", ForgeLayout.draftFile("journal-archive", 2))
        assertEquals("forge/journal-archive/stderr-2.log", ForgeLayout.logFile("journal-archive", 2))
        assertEquals("forge/journal-archive/report.json", ForgeLayout.reportFile("journal-archive"))
        assertEquals("forge/journal-archive/order.md", ForgeLayout.orderFile("journal-archive"))
    }

    @Test
    fun `id заказа не уводит путь наружу`() {
        assertFalse(ForgeLayout.validOrderId("../evil"))
        assertFalse(ForgeLayout.validOrderId("a/b"))
        assertFalse(ForgeLayout.validOrderId("AB"))
        assertFalse(ForgeLayout.validOrderId("ab"))
        assertTrue(ForgeLayout.validOrderId("journal-archive"))
    }

    @Test
    fun `возобновление берёт последнюю испытанную попытку, не перетирая архив`() {
        assertEquals(3, ForgeLayout.resumeAttempt(listOf(1, 3, 2)))
        assertEquals(0, ForgeLayout.resumeAttempt(emptyList()))
    }
}
