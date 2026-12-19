package com.uroboros.will.tasks

import com.uroboros.safety.SafetyZone
import com.uroboros.safety.SafetyZoneSource
import com.uroboros.will.forge.ForgeRun
import com.uroboros.will.forge.ForgeIntake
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

    @Test fun `незаписанная постановка видна до компиляции но не блокирует шаг A`() = runBlocking {
        var compiles = 0
        val task = ForgeTask(this, safety, { true }) { r, cooled, observe ->
            ForgeRun.run(r.designMd, r.auditMapJson, r.newFiles, r.initialDraft,
                compile = { compiles++; null }, beforeCompile = cooled, onReport = observe)
        }
        assertTrue(task.start(request))
        val initial = task.observation.value
        assertEquals(0, compiles)
        assertTrue(initial.intakeMissing.any { it.startsWith("обсуждение") })
        assertTrue(initial.intakeMissing.any { it.startsWith("прогон") })
        val end = withTimeout(1000) { task.observation.first { it.phase == ForgeTask.Phase.FINISHED } }
        assertEquals(1, compiles)
        assertTrue(end.report!!.compiled)
        assertEquals(initial.intakeMissing, end.intakeMissing)
    }

    @Test fun `заполненная постановка отдельна от предупреждения о плане`() = runBlocking {
        val md = "## 1. Вопрос"
        val record = ForgeIntake.Record("order-test", orderSha = "a".repeat(40),
            discussion = listOf(ForgeIntake.Entry("владелец", ForgeIntake.EntryKind.THESIS, "задача", "order:1")),
            singleAgentReason = "один исполнитель", designMd = request.designMd,
            checklistMd = md, checklistRef = ForgeIntake.checklistRef(md),
            progon = mapOf(1 to "ответ"), boundaries = listOf("граница"), silenceChecks = listOf("тест"))
        val task = ForgeTask(this, safety, { true }) { r, cooled, observe ->
            ForgeRun.run(r.designMd, r.auditMapJson, r.newFiles, r.initialDraft,
                compile = { null }, beforeCompile = cooled, onReport = observe)
        }
        assertTrue(task.start(request.copy(intake = record)))
        assertTrue(task.observation.value.intakeMissing.isEmpty())
        assertTrue(task.observation.value.intakeWarnings.single().contains("перечитать"))
        withTimeout(1000) { task.observation.first { it.phase == ForgeTask.Phase.FINISHED } }
        yield()
        assertTrue(task.start(request.copy(intake = record.copy(designMd = "- [x] id:other"))))
        assertTrue(task.observation.value.intakeMissing.any { it.contains("не совпадает") })
        withTimeout(1000) { task.observation.first { it.phase == ForgeTask.Phase.FINISHED } }
        Unit
    }

    @Test fun `наблюдатель видит RUNNING и отмену реального вызова затем новый запуск`() = runBlocking {
        var calls = 0
        val task = ForgeTask(this, safety, { true }) { r, cooled, observe ->
            ForgeRun.run(r.designMd, r.auditMapJson, r.newFiles, r.initialDraft,
                compile = { if (++calls == 1) kotlinx.coroutines.awaitCancellation() else null },
                beforeCompile = cooled, onReport = observe)
        }
        assertTrue(task.start(request))
        val running = withTimeout(1000) { task.observation.first {
            it.report?.compilation == ForgeRun.Compilation.RUNNING
        } }
        assertEquals(1, running.report!!.attempts)
        assertFalse(task.start(request))
        task.stop()
        val end = withTimeout(1000) { task.observation.first { it.phase == ForgeTask.Phase.STOPPED } }
        assertEquals("прогон отменён", end.reason)
        yield()
        assertTrue(task.start(request))
        val complete = withTimeout(1000) { task.observation.first { it.phase == ForgeTask.Phase.FINISHED } }
        assertTrue(complete.report!!.compiled)
        assertEquals(2, calls)
    }
}
