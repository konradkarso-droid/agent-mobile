package com.uroboros.will.tasks

import com.uroboros.safety.SafetyZone
import com.uroboros.safety.SafetyZoneSource
import com.uroboros.will.forge.ForgeRun
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
}
