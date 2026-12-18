package com.uroboros.will.tasks

import com.uroboros.will.forge.ForgeRepair
import com.uroboros.will.forge.ForgeRun
import com.uroboros.will.tasks.ForgeDiagnostic.Scenario
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ForgeDiagnosticTest {
    private data class Trace(
        val result: ForgeRun.ForgeReport,
        val calls: ForgeDiagnostic.Calls,
        val thermal: List<ForgeTask.Thermal>,
        // Снимки именно в точках приостановки, а не только финальный отчёт.
        val pauses: List<Pair<ForgeRun.ForgeReport, ForgeTask.Thermal>>,
    )

    private suspend fun trace(scenario: Scenario): Trace {
        val reports = mutableListOf<ForgeRun.ForgeReport>()
        val thermal = mutableListOf<ForgeTask.Thermal>()
        val pauses = mutableListOf<Pair<ForgeRun.ForgeReport, ForgeTask.Thermal>>()
        var calls = ForgeDiagnostic.Calls()
        val result = ForgeDiagnostic.run(scenario,
            pauseForDisplay = { pauses.add(reports.last() to thermal.last()) },
            onReport = { reports.add(it) },
            onThermal = { thermal.add(it) },
            onCalls = { calls = it })
        assertEquals(result, reports.last())
        assertFalse(result.compiled)
        assertTrue(result.refused.isEmpty())
        assertEquals(listOf("design", "sample"), result.plan)
        assertEquals(calls.compiles, result.attempts)
        assertTrue(result.attempts <= ForgeRepair.MAX_ATTEMPTS)
        return Trace(result, calls, thermal, pauses)
    }

    @Test fun `потолок компилирует ровно два разных черновика и хранит второй`() = runBlocking {
        val t = trace(Scenario.LIMIT)
        assertEquals(ForgeRun.Stop.LIMIT, t.result.stop)
        assertEquals(ForgeRun.Compilation.FAILED, t.result.compilation)
        assertEquals(ForgeDiagnostic.Calls(2, 1), t.calls)
        assertEquals(ForgeDiagnostic.REVISED, t.result.draft)
        assertTrue(t.result.draftTested)
        assertEquals(ForgeRepair.parseErrors(ForgeDiagnostic.SECOND_LOG), t.result.errors)
        assertEquals(ForgeDiagnostic.SECOND_LOG, t.result.diagnosticLog)
        assertEquals(listOf(1, 2), t.pauses.map { it.first.attempts })
        assertTrue(t.pauses.all { it.first.compilation == ForgeRun.Compilation.RUNNING })
        assertEquals(ForgeDiagnostic.ORIGINAL, t.pauses.last().first.draft)
        assertEquals(ForgeRepair.parseErrors(ForgeDiagnostic.FIRST_LOG), t.pauses.last().first.errors)
    }

    @Test fun `первая аномалия не вызывает ремонт и остаётся неисследованный исходник`() = runBlocking {
        val t = trace(Scenario.ANOMALY)
        assertEquals(ForgeRun.Stop.NO_DIAGNOSTICS, t.result.stop)
        assertEquals(ForgeRun.Compilation.UNRECOGNIZED, t.result.compilation)
        assertEquals(ForgeDiagnostic.Calls(1, 0), t.calls)
        assertEquals(ForgeDiagnostic.ORIGINAL, t.result.draft)
        assertFalse(t.result.draftTested)
        assertTrue(t.result.errors.isEmpty())
        assertEquals(ForgeDiagnostic.ANOMALY_LOG, t.result.diagnosticLog)
    }

    @Test fun `вторая аномалия сохраняет испытанный черновик ошибки и отдельный новый лог`() = runBlocking {
        val t = trace(Scenario.ANOMALY_AFTER_REPAIR)
        assertEquals(ForgeRun.Stop.NO_DIAGNOSTICS, t.result.stop)
        assertEquals(ForgeRun.Compilation.UNRECOGNIZED, t.result.compilation)
        assertEquals(ForgeDiagnostic.Calls(2, 1), t.calls)
        assertEquals(ForgeDiagnostic.ORIGINAL, t.result.draft)
        assertTrue(t.result.draftTested)
        assertEquals(ForgeRepair.parseErrors(ForgeDiagnostic.FIRST_LOG), t.result.errors)
        assertEquals(ForgeDiagnostic.ANOMALY_LOG, t.result.diagnosticLog)
    }

    @Test fun `ожидание до первой компиляции видно с нулём попыток`() = runBlocking {
        val t = trace(Scenario.COOLING_FIRST)
        assertEquals(ForgeDiagnostic.Calls(), t.calls)
        assertEquals(ForgeRun.Stop.COOLING, t.result.stop)
        assertEquals(ForgeRun.Compilation.NOT_STARTED, t.result.compilation)
        assertFalse(t.result.draftTested)
        assertEquals(ForgeDiagnostic.ORIGINAL, t.result.draft)
        assertEquals(listOf(ForgeTask.Thermal.WAITING, ForgeTask.Thermal.REFUSED), t.thermal)
        assertEquals(0, t.pauses.single().first.attempts)
        assertEquals(ForgeTask.Thermal.WAITING, t.pauses.single().second)
    }

    @Test fun `ожидание перед второй компиляцией оставляет первое испытание`() = runBlocking {
        val t = trace(Scenario.COOLING_SECOND)
        assertEquals(ForgeDiagnostic.Calls(1, 1), t.calls)
        assertEquals(ForgeRun.Stop.COOLING, t.result.stop)
        assertEquals(ForgeRun.Compilation.FAILED, t.result.compilation)
        assertEquals(ForgeDiagnostic.ORIGINAL, t.result.draft)
        assertTrue(t.result.draftTested)
        assertEquals(ForgeRepair.parseErrors(ForgeDiagnostic.FIRST_LOG), t.result.errors)
        assertEquals(ForgeDiagnostic.FIRST_LOG, t.result.diagnosticLog)
        assertEquals(1, t.pauses.last().first.attempts)
        assertEquals(ForgeTask.Thermal.WAITING, t.pauses.last().second)
        assertEquals(ForgeTask.Thermal.REFUSED, t.thermal.last())
    }

    @Test fun `отказ инструмента не сливается с аномалией или теплом`() = runBlocking {
        val t = trace(Scenario.COMPILER)
        assertEquals(ForgeDiagnostic.Calls(1, 0), t.calls)
        assertEquals(ForgeRun.Stop.COMPILER, t.result.stop)
        assertEquals(ForgeRun.Compilation.REFUSED, t.result.compilation)
        assertFalse(t.result.draftTested)
        assertNull(t.result.diagnosticLog)
        assertEquals(ForgeTask.Thermal.ALLOWED, t.thermal.last())
        assertTrue(t.result.stopReason!!.contains("отказ среды"))
    }

    @Test fun `отключённый ремонт и отклонённый ответ различаются вызовами и причиной`() = runBlocking {
        val disabled = trace(Scenario.REPAIR_DISABLED)
        val stopped = trace(Scenario.REPAIR_STOPPED)
        assertEquals(ForgeRun.Stop.REPAIR_DISABLED, disabled.result.stop)
        assertEquals(ForgeRun.Stop.REPAIR_STOPPED, stopped.result.stop)
        assertEquals(ForgeDiagnostic.Calls(1, 0), disabled.calls)
        assertEquals(ForgeDiagnostic.Calls(1, 1), stopped.calls)
        for (t in listOf(disabled, stopped)) {
            assertEquals(ForgeDiagnostic.ORIGINAL, t.result.draft)
            assertTrue(t.result.draftTested)
            assertEquals(ForgeRepair.parseErrors(ForgeDiagnostic.FIRST_LOG), t.result.errors)
        }
        assertNotEquals(disabled.result.stopReason, stopped.result.stopReason)
    }

    @Test fun `два отказа размера не выдают непроверенный текст за испытанный`() = runBlocking {
        val initial = trace(Scenario.SIZE_INITIAL)
        val candidate = trace(Scenario.SIZE_REPAIR)
        assertEquals(ForgeRun.Stop.SIZE, initial.result.stop)
        assertEquals(ForgeRun.Stop.SIZE, candidate.result.stop)
        assertEquals(ForgeDiagnostic.Calls(), initial.calls)
        assertTrue(initial.thermal.isEmpty())
        assertEquals(ForgeRun.Compilation.NOT_STARTED, initial.result.compilation)
        assertTrue(initial.result.draft.isEmpty())
        assertFalse(initial.result.draftTested)
        assertEquals(ForgeDiagnostic.Calls(1, 1), candidate.calls)
        assertEquals(ForgeDiagnostic.ORIGINAL, candidate.result.draft)
        assertTrue(candidate.result.draftTested)
        assertEquals(ForgeRepair.parseErrors(ForgeDiagnostic.FIRST_LOG), candidate.result.errors)
        assertTrue(initial.result.stopReason!!.contains("исходный"))
        assertTrue(candidate.result.stopReason!!.contains("кандидат"))
    }
}
