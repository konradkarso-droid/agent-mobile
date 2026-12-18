package com.uroboros.will.forge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChecklistGraphTest {

    private val md = """
        - [ ] id:compile gate:ci
        - [ ] id:live gate:human ask:"Наушники?" depends:compile
        - [ ] id:fork gate:human assumes:compile
    """.trimIndent()

    @Test
    fun `парсер читает ворота, зависимости и вопросы`() {
        val g = ChecklistGraph.parse(md)
        assertEquals(3, g.items.size)
        assertEquals(ChecklistGraph.Gate.CI, g.byId["compile"]!!.gate)
        assertEquals(listOf("compile"), g.byId["live"]!!.depends)
    }

    @Test
    fun `состояния — blocked, ready, needs-answer`() {
        val g = ChecklistGraph.parse(md)
        assertEquals(ChecklistGraph.State.READY, ChecklistGraph.state(g, "compile"))
        assertEquals(ChecklistGraph.State.BLOCKED, ChecklistGraph.state(g, "live"))
        val g2 = ChecklistGraph.close(g, "compile", "ci-green")!!
        assertEquals(ChecklistGraph.State.NEEDS_ANSWER, ChecklistGraph.state(g2, "live"))
        assertEquals(listOf("Наушники?"), ChecklistGraph.questions(g2))
    }

    @Test
    fun `human не закрывается без evidence`() {
        val g = ChecklistGraph.parse(md)
        val g2 = ChecklistGraph.close(g, "compile", "ci-green")!!
        assertNull(ChecklistGraph.close(g2, "live", ""))
        assertTrue(ChecklistGraph.close(g2, "live", "скрин+лог") != null)
    }

    @Test
    fun `цикл в зависимостях — ошибка проектирования`() {
        val g = ChecklistGraph.parse("- [ ] id:a depends:b\n- [ ] id:b depends:a")
        assertNull(ChecklistGraph.design(g))
    }

    @Test
    fun `спор — evidence побеждает, конфликт вопросов виден, ложная ветка валится`() {
        val a = ChecklistGraph.parse("- [x] id:x gate:ci evidence:green\n- [ ] id:q gate:human ask:\"A?\"\n- [ ] id:f assumes:y")
        val b = ChecklistGraph.parse("- [ ] id:x gate:ci\n- [ ] id:q gate:human ask:\"B?\"\n- [ ] id:y gate:ci")
        val c = ChecklistGraph.reconcile(a, b)
        assertTrue("x" in c.closed)
        assertEquals(listOf("q"), c.conflicts)
        assertTrue("f" in c.dismantled)
    }
}
