package com.uroboros.will.forge

import com.uroboros.will.CompileResult
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CounterexamplesTest {
    @get:Rule val folder = TemporaryFolder()
    private val id = Counterexamples.ORDER
    private val root = listOf(File("."), File("..")).first { File(it, "CHECKLIST.md").isFile }
    private val bad = File(root, "tools/forge/fixtures/$id.kt").readText()
    private val good = bad.replace("'Ё'", "'ё'")
    private fun input(text: String = bad) = ForgeAdmission.read(id) {
        when (it) {
            "revision" -> "a".repeat(40)
            "CHECKLIST.md" -> File(root, it).readText()
            "$id.md" -> File(root, "docs/orders/$it").readText()
            "$id.kt" -> text
            "audit.map" -> """"util/TextFold.kt":"L1","""
            else -> error(it)
        }
    }

    @Test fun exactScopeAndControls() {
        assertTrue(Counterexamples.check(good)!!.passed)
        assertTrue(Counterexamples.check(good.replace("'ё'", "'x'").replace("'ë'", "'ё'").replace("'x'", "'ë'"))!!.passed)
        assertEquals(listOf('ё','Ё'), Counterexamples.check(bad)!!.failures.map { it.input })
        assertEquals(listOf('ë','e','Ë'), Counterexamples.check(good.replace("'ë'", "'e'"))!!.failures.map { it.input })
        assertNull(Counterexamples.check(good + "fun other() = 0"))
        assertNull(Counterexamples.check(good.replace("lowercase()", "lowercase(Locale.ROOT)")))
        assertThrows(IllegalArgumentException::class.java) { input(good) }
    }

    @Test fun oneExampleAndBothChecksSurviveRestart() = runBlocking {
        var calls = 0
        val wiring = ForgeWiring({ CompileResult.Success("") }, { instruction, prompt ->
            calls++
            assertEquals(Counterexamples.INSTRUCTION, instruction)
            assertTrue(prompt.endsWith(bad))
            assertTrue(prompt.contains("fold(«ё») вернула «ё», ожидалась «е»"))
            assertFalse(prompt.contains("fold(«Ё»)"))
            assertFalse(prompt.contains("kotlinc"))
            good
        })
        val result = wiring.runArchived(folder.root, input(), { true }) {}
        assertEquals(1, calls)
        assertEquals(2, result.attempts)
        assertTrue(result.compiled)
        assertNull(result.stop)
        val details = ForgeArchive.history(folder.root).single().describe()
        assertTrue(details.contains("4/6"))
        assertTrue(details.contains("6/6"))
    }

    @Test fun keepCompileAndSampleResultsSeparate() = runBlocking {
        for (next in listOf(bad.replace("    fun", "  fun"), good+"fun extra() = 1")) {
            val report = ForgeWiring({ CompileResult.Success("") }, { _, _ -> next })
                .runArchived(folder.root, input(), { true }) {}
            assertTrue(report.compiled)
            assertEquals(ForgeRun.Stop.SAMPLES, report.stop)
            assertEquals(2, report.attempts)
            assertTrue(report.errors.isEmpty())
        }
    }

    @Test fun refusedRepairKeepsFirstText() = runBlocking {
        val result = ForgeWiring({ CompileResult.Success("") }, { _, _ -> null })
            .runArchived(folder.root, input(), { true }) {}
        assertEquals(1, result.attempts)
        assertEquals(bad, result.draft)
        assertEquals(ForgeRun.Stop.REPAIR_STOPPED, result.stop)
        assertEquals(1, result.samples.size)
    }

    @Test fun realCompilerDiagnosticsStillWin() = runBlocking {
        val result = ForgeWiring({ text ->
            if (text == bad) CompileResult.Success("")
            else CompileResult.CompileFailure("", "e: /tmp/S.kt:5:24 Unresolved reference: Locale", 1)
        }, { _, _ -> good.replace("lowercase()", "lowercase(Locale.ROOT)") })
            .runArchived(folder.root, input(), { true }) {}
        assertFalse(result.compiled)
        assertEquals(ForgeRun.Stop.LIMIT, result.stop)
        assertEquals(1, result.samples.size)
        assertTrue(result.errors.single().message.contains("Locale"))
    }
    @Test fun coolingStopsSecondCompileAndKeepsTestedDraft() = runBlocking {
        var open = true
        var attempts = 0
        val wiring = ForgeWiring({ attempts++; CompileResult.Success("") }, { _, _ ->
            open = false
            good
        })
        val result = wiring.runArchived(folder.root, input(), { open }) {}
        assertEquals(1, attempts)
        assertEquals(ForgeRun.Stop.COOLING, result.stop)
        assertEquals(bad, result.draft)
    }

    @Test fun sameSourceDoesNotOptInADifferentOrder() = runBlocking {
        val ordinary = input().let { it.copy(intake = it.intake.copy(orderId = "forge-stage-admission")) }
        val report = ForgeWiring({ CompileResult.Success("") }, { _, _ -> error("no inference") })
            .runArchived(folder.root, ordinary, { true }) {}
        assertEquals(1, report.attempts)
        assertTrue(report.samples.isEmpty())
        assertNull(report.stop)
    }
}
