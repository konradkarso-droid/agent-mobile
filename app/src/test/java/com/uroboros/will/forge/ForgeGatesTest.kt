package com.uroboros.will.forge

import org.junit.Assert.assertEquals
import org.junit.Test

class ForgeGatesTest {

    @Test
    fun `незакрытые пункты чек-листа видны, закрытые нет`() {
        val md = """
            # CHK
            - [ ] живое прослушивание
            - [x] компиляция
            - [ ] пять минут без комы
        """.trimIndent()
        assertEquals(listOf("живое прослушивание", "пять минут без комы"), ForgeGates.checklistOpen(md))
    }

    @Test
    fun `пустой чек-лист без пунктов проходит`() {
        assertEquals(emptyList<String>(), ForgeGates.checklistOpen("# CHK\nтекст"))
    }

    @Test
    fun `необъявленный исходник ловится до пуша`() {
        val map = "{\"audio/PcmTail.kt\":\"L1\",\"will/ToteEngine.kt\":\"L1\"}"
        val new = listOf("app/src/main/java/com/uroboros/will/forge/ForgeGates.kt")
        assertEquals(listOf("will/forge/ForgeGates.kt"), ForgeGates.auditUncovered(map, new))
    }

    @Test
    fun `объявленный исходник проходит`() {
        val map = "{\"will/forge/ForgeGates.kt\":\"L1\"}"
        val new = listOf("app/src/main/java/com/uroboros/will/forge/ForgeGates.kt")
        assertEquals(emptyList<String>(), ForgeGates.auditUncovered(map, new))
    }

    @Test
    fun `ворота combines чек-лист и слой`() {
        val md = "- [ ] прогон"
        val map = "{}"
        val v = ForgeGates.gates(md, map, listOf("app/src/main/java/com/uroboros/X.kt"))
        assertEquals(2, v.size)
    }
}
