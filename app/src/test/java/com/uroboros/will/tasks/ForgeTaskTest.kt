package com.uroboros.will.tasks

import com.uroboros.safety.SafetyZone
import com.uroboros.safety.SafetyZoneSource
import com.uroboros.will.forge.ForgeRun
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class ForgeTaskTest {
    private val request = ForgeTask.Request("- [x] id:a", "{}", emptyList(), "draft", "")
    private val safety = object : SafetyZoneSource { override val zone = MutableStateFlow(SafetyZone.COMFORT) }

    @Test fun `Tote не запускает новый конвейер после отказа`() = runBlocking {
        var runs = 0
        var compiles = 0
        val task = ForgeTask(this, safety, { true }) { r, cooled, observe ->
            runs++
            ForgeRun.run(r.designMd, r.auditMapJson, r.newFiles, r.initialDraft,
                compile = { compiles++; "e: /tmp/S.kt:1:2 ошибка" },
                beforeCompile = cooled, repair = { "fun fixed() = 42" }, onReport = observe)
        }
        assertTrue(task.start(request))
        val end = withTimeout(1000) { task.observation.first { it.phase == ForgeTask.Phase.STOPPED } }
        assertEquals(1, runs)
        assertEquals(2, compiles)
        assertEquals(2, end.report?.attempts)
        assertEquals(ForgeRun.Stop.LIMIT, end.report?.stop)
    }

    @Test fun `нагрев виден до вызова компилятора и остывание возобновляет работу`() = runBlocking {
        safety.zone.value = SafetyZone.WARNING
        var compiles = 0
        val task = ForgeTask(this, safety, { true }) { r, cooled, observe ->
            ForgeRun.run(r.designMd, r.auditMapJson, r.newFiles, r.initialDraft,
                compile = { compiles++; null }, beforeCompile = cooled, onReport = observe)
        }
        assertTrue(task.start(request))
        val waiting = withTimeout(1000) { task.observation.first { it.thermal == ForgeTask.Thermal.WAITING } }
        assertEquals(0, compiles)
        assertEquals(0, waiting.report?.attempts)
        assertFalse(task.start(request))
        safety.zone.value = SafetyZone.COMFORT
        val end = withTimeout(1000) { task.observation.first { it.phase == ForgeTask.Phase.FINISHED } }
        assertEquals(1, compiles)
        assertTrue(end.report?.compiled == true)
        assertEquals(ForgeTask.Thermal.ALLOWED, end.thermal)
    }

    @Test fun `критическая зона останавливает Tote до прогона`() = runBlocking {
        safety.zone.value = SafetyZone.CRITICAL
        val task = ForgeTask(this, safety, { true }) { _, _, _ -> error("run") }
        task.start(request)
        val end = withTimeout(1000) { task.observation.first { it.phase == ForgeTask.Phase.STOPPED } }
        assertNull(end.report)
        assertEquals(ForgeTask.Thermal.REFUSED, end.thermal)
        assertNotNull(end.reason)
    }

    @Test fun `отмена ожидающего прогона не запускает компиляцию`() = runBlocking {
        safety.zone.value = SafetyZone.FATIGUE
        val task = ForgeTask(this, safety, { true }) { r, cooled, observe ->
            ForgeRun.run(r.designMd, r.auditMapJson, r.newFiles, r.initialDraft,
                compile = { error("compile") }, beforeCompile = cooled, onReport = observe)
        }
        task.start(request)
        withTimeout(1000) { task.observation.first { it.thermal == ForgeTask.Thermal.WAITING } }
        task.stop()
        val end = withTimeout(1000) { task.observation.first { it.phase == ForgeTask.Phase.STOPPED } }
        assertEquals(0, end.report?.attempts)
        assertEquals("прогон отменён", end.reason)
    }

    @Test fun `симуляция занимает тот же слот отменяется и не вызывает живую кузницу`() = runBlocking {
        var realRuns = 0
        val task = ForgeTask(this, safety, { true }) { _, _, _ -> realRuns++; error("live") }
        val scenario = ForgeDiagnostic.Scenario.COOLING_FIRST
        assertTrue(task.startDiagnostic(scenario))
        val waiting = withTimeout(1000) { task.observation.first { it.thermal == ForgeTask.Thermal.WAITING } }
        assertEquals(scenario, waiting.diagnostic)
        assertEquals(ForgeDiagnostic.Calls(), waiting.diagnosticCalls)
        assertEquals(0, waiting.report!!.attempts)
        assertFalse(task.start(request))
        assertFalse(task.startDiagnostic(scenario))
        task.stop()
        val end = withTimeout(1000) { task.observation.first { it.phase == ForgeTask.Phase.STOPPED } }
        assertEquals(scenario, end.diagnostic)
        assertEquals(ForgeDiagnostic.Calls(), end.diagnosticCalls)
        assertEquals(0, realRuns)
        assertEquals(ForgeTask.Thermal.REFUSED, end.thermal)
        assertEquals("прогон отменён", end.reason)
    }

    @Test fun `реальный запрет не запускает даже симуляцию`() = runBlocking {
        val task = ForgeTask(this, safety, { false }) { _, _, _ -> error("live") }
        val scenario = ForgeDiagnostic.Scenario.LIMIT
        assertTrue(task.startDiagnostic(scenario))
        val end = withTimeout(1000) { task.observation.first { it.phase == ForgeTask.Phase.STOPPED } }
        assertEquals(scenario, end.diagnostic)
        assertEquals(ForgeDiagnostic.Calls(), end.diagnosticCalls)
        assertNull(end.report)
        assertTrue(end.reason!!.contains("реальный допуск"))
    }

    @Test fun `наблюдатель видит RUNNING подставного компилятора и новый живой режим сбрасывает метку`() = runBlocking {
        var realRuns = 0
        val task = ForgeTask(this, safety, { true }) { r, cooled, observe ->
            realRuns++
            ForgeRun.run(r.designMd, r.auditMapJson, r.newFiles, r.initialDraft,
                compile = { null }, beforeCompile = cooled, onReport = observe)
        }
        val scenario = ForgeDiagnostic.Scenario.LIMIT
        assertTrue(task.startDiagnostic(scenario))
        val running = withTimeout(1000) { task.observation.first {
            it.report?.compilation == ForgeRun.Compilation.RUNNING && it.diagnosticCalls.compiles == 1
        } }
        assertEquals(1, running.report!!.attempts)
        assertEquals(scenario, running.diagnostic)
        assertEquals(0, running.diagnosticCalls.repairs)
        assertEquals(0, realRuns)
        task.stop()
        withTimeout(1000) { task.observation.first { it.phase == ForgeTask.Phase.STOPPED } }
        yield()
        assertTrue(task.start(request))
        val end = withTimeout(1000) { task.observation.first { it.phase == ForgeTask.Phase.FINISHED } }
        assertNull(end.diagnostic)
        assertEquals(ForgeDiagnostic.Calls(), end.diagnosticCalls)
        assertTrue(end.report!!.compiled)
        assertEquals(1, realRuns)
    }
}
