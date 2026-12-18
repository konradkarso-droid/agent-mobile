package com.uroboros.will.tasks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatTaskPlanRepairTest {

    @Test
    fun `ремонт называет схему и предел веб-шагов`() {
        val s = ChatTaskPlan.repairInstruction("мусор", 2)
        assertTrue(s.contains("1–3"))
        assertTrue(s.contains("последний пункт write"))
        assertTrue(s.contains("ровно 2"))
        assertTrue(s.contains("мусор"))
    }

    @Test
    fun `ремонт режет прежний ответ до 600 знаков`() {
        val long = "x".repeat(2000)
        val s = ChatTaskPlan.repairInstruction(long, 0)
        assertEquals(600, s.substringAfter("Прежний ответ: ").length)
    }
}
