package com.uroboros.will.forge

import com.uroboros.will.CompileResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ForgeWiringTest {
    private val initial = ForgeRun.prepare("- [x] id:a", "{}", emptyList(), "broken")
    private val log = "e: /tmp/Sample.kt:1:2 Unresolved reference: x"

    @Test fun `отказ ворот не вызывает ни одного шва`() = runBlocking {
        val refused = ForgeRun.prepare("- [ ] id:a", "{}", emptyList(), "broken")
        val wiring = ForgeWiring({ error("compile") }, { error("cooled") }, { error("repair") })
        assertEquals(refused, wiring.operate(refused))
    }

    @Test fun `отказ охлаждения до компиляции`() = runBlocking {
        val wiring = ForgeWiring({ error("compile") }, { false }, { error("repair") })
        val result = wiring.operate(initial)
        assertEquals(ForgeRun.Next.STOP, result.next)
        assertEquals(0, result.report.attempts)
        assertTrue(result.report.refused.single().contains("тепловым гейтом"))
    }

    @Test fun `недоступность Termux не превращается в запрос ремонта`() = runBlocking {
        val wiring = ForgeWiring({ CompileResult.Unavailable("jansi") }, { true }, { error("repair") })
        val result = wiring.operate(initial)
        assertEquals(ForgeRun.Next.STOP, result.next)
        assertEquals(1, result.report.attempts)
        assertTrue(result.report.errors.isEmpty())
        assertEquals(listOf("компилятор недоступен: jansi"), result.report.refused)
    }

    @Test fun `запрет Termux не обходит ворота`() = runBlocking {
        val wiring = ForgeWiring({ CompileResult.Denied("нет разрешения") }, { true }, { error("repair") })
        val result = wiring.operate(initial)
        assertEquals(ForgeRun.Next.STOP, result.next)
        assertEquals(listOf("компиляция запрещена: нет разрешения"), result.report.refused)
    }

    @Test fun `ремонт и обе компиляции ждут зоны допуска`() = runBlocking {
        val events = mutableListOf<String>()
        val wiring = ForgeWiring({ draft ->
            events += "compile:$draft"
            if (draft == "fixed") CompileResult.Success("") else CompileResult.CompileFailure("", log, 1)
        }, { events += "cooled"; true }, { prompt ->
            assertTrue(prompt.contains("/tmp/Sample.kt:1: Unresolved reference: x"))
            events += "repair"
            "fixed"
        })
        val first = wiring.operate(initial)
        assertEquals(ForgeRun.Next.REPAIR, first.next)
        val second = wiring.operate(first)
        assertTrue(second.report.compiled)
        assertEquals(listOf("cooled", "compile:broken", "cooled", "repair", "cooled", "compile:fixed"), events)
        assertEquals(2, second.report.attempts)
        assertEquals("fixed", second.report.draft)
    }

    @Test fun `отчёт различает остановку и ноль попыток`() {
        val refused = ForgeRun.prepare("- [ ] id:a", "{}", emptyList(), "draft")
        val description = ForgeWiring.describe(refused.report)
        assertTrue(description.contains("чек-лист не закрыт"))
        assertTrue(description.contains("Попыток компиляции: 0/2"))
        assertTrue(description.contains("Черновик: 1"))
        assertTrue(description.contains("CI и проверка поведения программы — отдельно"))
    }
}
