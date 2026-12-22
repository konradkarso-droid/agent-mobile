package com.uroboros.will.forge

import org.junit.Assert.*
import org.junit.Test

class ForgeChoiceTest {
    private fun item(id: String, seconds: Long?, wins: Int = 3, total: Int = 3, risk: Boolean? = false,
                     checks: Boolean = true, source: String = "textfold", model: String = "m") =
        ForgeChoice.Candidate(id, setOf(source), checks, ForgeAdmission.Estimate(
            "измерение", seconds?.times(1000), model, id, risk, wins, total))

    @Test fun relevanceThenEvidenceThenTime() {
        val quick = item("fast", 5, checks = false)
        val same = item("same", 11)
        val other = item("other", 2, source = "another")
        val unreliable = item("miss", 4, wins = 3, total = 6)
        val list = listOf(quick, item("slow", 18), other, unreliable, same)
        for (pool in listOf(list, list.reversed())) {
            assertEquals("same", ForgeChoice.assess("Запусти Кузницу для TextFold.kt", pool).first)
            assertEquals("other", ForgeChoice.assess("Запусти Кузницу", pool).first)
            assertNull(ForgeChoice.assess("Запусти Кузницу для Missing.kt", pool).first)
        }
    }

    @Test fun reserveAndTimeChangeAdviceWithoutHidingOtherOrders() {
        val list = listOf(item("long", 70), item("risk", 5, risk = true), item("short", 60, 3, 5))
        assertEquals("long", ForgeChoice.assess("", list).first)
        val limited = ForgeChoice.assess("Есть минута? В запасе 1 минута.", list)
        assertEquals("short", limited.first)
        assertEquals(3, limited.details.size)
        assertNull(ForgeChoice.assess("Осталось 59 секунд", list).first)
        assertNull(ForgeChoice.assess("", listOf(list[1])).first)
        assertNull(ForgeChoice.assess("У нас есть 2 минуты", listOf(item("new", null, 0, 0))).first)
    }

    @Test fun noGuessOnTiesOrIncompatibleModels() {
        assertNull(ForgeChoice.assess("", listOf(item("a", 9), item("b", 9))).first)
        assertNull(ForgeChoice.assess("", listOf(item("a", 9), item("b", 5, model = "other"))).first)
        assertNull(ForgeChoice.budget("Тест длится 5 минут"))
        assertNull(ForgeChoice.budget("Есть 2 минуты 20 секунд"))
        assertNull(ForgeChoice.budget("В запасе 1.5 часа"))
        assertEquals(7200000L, ForgeChoice.budget("В запасе 2 часа"))
    }

    @Test fun noBlindRetryAndNoReplacementForExplicitOrder() {
        val lost = item("same", 70, 0, 3, true)
        val report = ForgeChoice.plan("Есть 1 минута", lost.estimate)
        assertTrue(report.contains("питание"))
        assertTrue(report.contains("больше указанного"))
        assertTrue(report.contains("причину"))
        val failed = item("bad", null, 0, 3)
        assertNull(ForgeChoice.assess("", listOf(failed)).first)
        assertEquals("new", ForgeChoice.assess("", listOf(failed, item("new", null, 0, 0))).first)
    }
}
