package com.uroboros.will.forge

import com.uroboros.will.CompileResult
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class ForgeWiringTest {
    private val log = "e: /tmp/Sample.kt:1:2 Unresolved reference: x"
    private val design = "- [x] id:a"

    @Test fun `отказ ворот не вызывает ни одного шва`() = runBlocking {
        val wiring = ForgeWiring({ error("compile") }, { _, _ -> error("infer") })
        val result = wiring.run("- [ ] id:a", "{}", emptyList(), "broken", "", { error("cooled") })
        assertEquals(ForgeRun.Stop.GATES, result.stop)
        assertEquals(0, result.attempts)
    }

    @Test fun `отказ охлаждения до компиляции`() = runBlocking {
        val wiring = ForgeWiring({ error("compile") }, { _, _ -> error("infer") })
        val result = wiring.run(design, "{}", emptyList(), "broken", "", { false })
        assertEquals(ForgeRun.Stop.COOLING, result.stop)
        assertEquals(0, result.attempts)
    }

    @Test fun `недоступность Termux не превращается в запрос ремонта`() = runBlocking {
        val wiring = ForgeWiring({ CompileResult.Unavailable("jansi") }, { _, _ -> error("infer") })
        val result = wiring.run(design, "{}", emptyList(), "broken", "", { true })
        assertEquals(ForgeRun.Stop.COMPILER, result.stop)
        assertEquals(1, result.attempts)
        assertTrue(result.errors.isEmpty())
        assertEquals("компилятор недоступен: jansi", result.stopReason)
        assertTrue(result.refused.isEmpty())
    }

    @Test fun `запрет Termux не обходит ворота`() = runBlocking {
        val wiring = ForgeWiring({ CompileResult.Denied("нет разрешения") }, { _, _ -> error("infer") })
        val result = wiring.run(design, "{}", emptyList(), "broken", "", { true })
        assertEquals(ForgeRun.Stop.COMPILER, result.stop)
        assertEquals("компиляция запрещена: нет разрешения", result.stopReason)
        assertTrue(result.refused.isEmpty())
    }

    @Test fun `ремонт и обе компиляции ждут зоны допуска`() = runBlocking {
        val events = mutableListOf<String>()
        val wiring = ForgeWiring({ draft ->
            events += "compile:$draft"
            if (draft == "fun fixed() = 42") CompileResult.Success("") else CompileResult.CompileFailure("", log, 1)
        }, { prompt, material ->
            yield()
            assertTrue(prompt.contains("/tmp/Sample.kt:1:2: Unresolved reference: x"))
            assertEquals("material", material)
            events += "repair"
            "fun fixed() = 42"
        })
        val result = wiring.run(design, "{}", emptyList(), "broken", "material", { yield(); events += "cooled"; true })
        assertTrue(result.compiled)
        assertEquals(listOf("cooled", "compile:broken", "cooled", "repair", "cooled", "compile:fun fixed() = 42"), events)
        assertEquals(2, result.attempts)
        assertEquals("fun fixed() = 42", result.draft)
    }

    @Test fun `при отказе теплового гейта ремонта ошибки сохранены`() = runBlocking {
        var checks = 0
        val wiring = ForgeWiring({ CompileResult.CompileFailure("", log, 1) }, { _, _ -> error("infer") })
        val result = wiring.run(design, "{}", emptyList(), "broken", "", { ++checks == 1 })
        assertEquals(ForgeRun.Stop.REPAIR_STOPPED, result.stop)
        assertEquals(1, result.attempts)
        assertEquals("broken", result.draft)
        assertEquals(ForgeRepair.parseErrors(log), result.errors)
    }

    @Test fun `Termux не установлен это не зелёная компиляция и не ошибки кода`() = runBlocking {
        val wiring = ForgeWiring({ CompileResult.Unavailable("Termux не установлен") }, { _, _ -> error("infer") })
        val result = wiring.run(design, "{}", emptyList(), "fun answer() = 42", "", { true })
        assertFalse(result.compiled)
        assertFalse(result.draftTested)
        assertEquals(ForgeRun.Compilation.REFUSED, result.compilation)
        assertEquals(ForgeRun.Stop.COMPILER, result.stop)
        assertEquals("компилятор недоступен: Termux не установлен", result.stopReason)
        assertTrue(result.refused.isEmpty())
        assertTrue(result.errors.isEmpty())
    }
}
