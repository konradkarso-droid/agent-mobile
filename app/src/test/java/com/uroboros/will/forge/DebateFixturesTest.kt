package com.uroboros.will.forge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Пины живого прогона спора 31.08.2026: Клод (рев.1, ветка А) и Праксис
 * (вариант В) над выгрузкой памяти перед стиранием. Консенсус считался
 * reconcile; фикстуры — редакции графов того прогона.
 */
class DebateFixturesTest {

    private val claudeRev1 = """
        - [x] id:read-exporter gate:human evidence:"лог чтения экспортёра"
        - [ ] id:serialize gate:ci depends:export
        - [ ] id:export gate:ci
        - [ ] id:gate-weak gate:human assumes:erase-stays
        - [ ] id:gate-costly gate:human assumes:erase-stays
        - [ ] id:erase-stays gate:human
        - [ ] id:loss-fix gate:human
    """.trimIndent()

    private val praxisRev1 = """
        - [ ] id:read-exporter gate:human
        - [ ] id:export gate:ci depends:serialize
        - [ ] id:serialize gate:ci
        - [ ] id:gate-weak gate:human assumes:erase-stays
        - [ ] id:gate-costly gate:human assumes:erase-stays
        - [ ] id:loss-visible gate:human
        - [ ] id:loss-irreversible gate:human
    """.trimIndent()

    /** Рев.2 обеих: порядок принят (serialize после export); выбор гейта открыт. */
    private val claudeRev2 = """
        - [x] id:read-exporter gate:human evidence:"лог чтения экспортёра"
        - [ ] id:serialize gate:ci depends:export
        - [ ] id:export gate:ci
        - [ ] id:gate-weak gate:human assumes:erase-stays
        - [ ] id:gate-costly gate:human assumes:erase-stays
        - [ ] id:erase-stays gate:human
        - [ ] id:loss-fix gate:human
        - [ ] id:механизм=ожидание gate:human
        - [ ] id:утверждение=токен gate:human
    """.trimIndent()

    private val praxisRev2 = """
        - [ ] id:read-exporter gate:human
        - [ ] id:serialize gate:ci depends:export
        - [ ] id:export gate:ci
        - [ ] id:gate-weak gate:human assumes:erase-stays
        - [ ] id:gate-costly gate:human assumes:erase-stays
        - [ ] id:loss-visible gate:human
        - [ ] id:loss-irreversible gate:human
        - [ ] id:механизм=ожидание gate:human
        - [ ] id:утверждение=токен gate:human
    """.trimIndent()

    @Test
    fun `evidence побеждает открытость - read-exporter закрыт`() {
        val c = ChecklistGraph.reconcile(ChecklistGraph.parse(claudeRev1), ChecklistGraph.parse(praxisRev1))
        assertTrue("read-exporter" in c.closed)
    }

    @Test
    fun `противоположные рёбра serialize и export - конфликт пары`() {
        val c = ChecklistGraph.reconcile(ChecklistGraph.parse(claudeRev1), ChecklistGraph.parse(praxisRev1))
        assertEquals(listOf("serialize/export"), c.conflicts)
    }

    @Test
    fun `вариант В снял предпосылку - оба гейта разобраны`() {
        val c = ChecklistGraph.reconcile(ChecklistGraph.parse(claudeRev1), ChecklistGraph.parse(praxisRev1))
        assertEquals(listOf("gate-weak", "gate-costly"), c.dismantled)
    }

    @Test
    fun `разные разбиения потерь - divergent, не закрываются молча`() {
        val c = ChecklistGraph.reconcile(ChecklistGraph.parse(claudeRev1), ChecklistGraph.parse(praxisRev1))
        assertTrue("loss-fix" in c.divergent)
        assertTrue("loss-visible" in c.divergent)
        assertTrue("loss-irreversible" in c.divergent)
        assertFalse("loss-fix" in c.closed)
        assertFalse("loss-visible" in c.closed)
        assertFalse("loss-irreversible" in c.closed)
    }

    @Test
    fun `рев2 обеих - порядок принят, конфликтов нет, выбор не сведён`() {
        val c = ChecklistGraph.reconcile(ChecklistGraph.parse(claudeRev2), ChecklistGraph.parse(praxisRev2))
        assertEquals(emptyList<String>(), c.conflicts)
        assertFalse("механизм=ожидание" in c.closed)
        assertFalse("утверждение=токен" in c.closed)
        assertFalse("механизм=ожидание" in c.divergent)
        assertFalse("утверждение=токен" in c.divergent)
    }
}
