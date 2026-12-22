package com.uroboros.will.tasks

import com.uroboros.safety.SafetyZone
import com.uroboros.safety.SafetyZoneSource
import com.uroboros.will.forge.ForgeRun
import com.uroboros.will.forge.ForgeAdmission
import com.uroboros.will.forge.ForgeGates
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class ForgeTaskTest {
    private val id = "forge-stage-admission"
    private val root = listOf(File("."), File("..")).first { File(it, "CHECKLIST.md").isFile }
    private val assets = mutableMapOf(
        "revision" to "a".repeat(40),
        "CHECKLIST.md" to File(root, "CHECKLIST.md").readText(),
        "$id.md" to File(root, "docs/orders/$id.md").readText(),
        "$id.kt" to File(root, "app/src/main/java/com/uroboros/util/TextFold.kt").readText(),
        "audit.map" to File(root, ".github/workflows/audit.yml").readText()
            .substringAfter("      MAP: |\n").substringBefore("\n\n"),
    )
    private val request get() = ForgeAdmission.read(id, assets::getValue)
    private val safety = object : SafetyZoneSource { override val zone = MutableStateFlow(SafetyZone.COMFORT) }

    @Test fun `Tote не запускает новый конвейер после отказа`() = runBlocking {
        var runs = 0
        var compiles = 0
        val task = ForgeTask(this, safety, { true }, assets::getValue) { r, cooled, observe ->
            runs++
            ForgeRun.run(r.designMd, r.auditMapJson, r.newFiles, r.initialDraft,
                compile = { compiles++; "e: /tmp/S.kt:1:2 ошибка" },
                beforeCompile = cooled, repair = { "fun fixed() = 42" }, onReport = observe, stagedOrder = true)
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
        val task = ForgeTask(this, safety, { true }, assets::getValue) { r, cooled, observe ->
            ForgeRun.run(r.designMd, r.auditMapJson, r.newFiles, r.initialDraft,
                compile = { compiles++; null }, beforeCompile = cooled, onReport = observe, stagedOrder = true)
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
        val task = ForgeTask(this, safety, { true }, assets::getValue) { _, _, _ -> error("run") }
        task.start(request)
        val end = withTimeout(1000) { task.observation.first { it.phase == ForgeTask.Phase.STOPPED } }
        assertNull(end.report)
        assertEquals(ForgeTask.Thermal.REFUSED, end.thermal)
        assertNotNull(end.reason)
    }

    @Test fun `отмена ожидающего прогона не запускает компиляцию`() = runBlocking {
        safety.zone.value = SafetyZone.FATIGUE
        val task = ForgeTask(this, safety, { true }, assets::getValue) { r, cooled, observe ->
            ForgeRun.run(r.designMd, r.auditMapJson, r.newFiles, r.initialDraft,
                compile = { error("compile") }, beforeCompile = cooled, onReport = observe, stagedOrder = true)
        }
        task.start(request)
        withTimeout(1000) { task.observation.first { it.thermal == ForgeTask.Thermal.WAITING } }
        task.stop()
        val end = withTimeout(1000) { task.observation.first { it.phase == ForgeTask.Phase.STOPPED } }
        assertEquals(0, end.report?.attempts)
        assertEquals("прогон отменён", end.reason)
    }

    @Test fun `реальный заказ не закрывает приёмку и не подменяет исходный файл`() = runBlocking {
        val snapshot = request
        assertEquals(listOf("source", "build", "phone"), snapshot.plan)
        assertEquals(listOf("build", "phone"), snapshot.pending)
        assertEquals(2, ForgeGates.checklistOpen(snapshot.designMd).size)
        var calls = 0
        val task = ForgeTask(this, safety, { true }, assets::getValue) { r, cooled, observe ->
            ForgeRun.run(r.designMd, r.auditMapJson, r.newFiles, r.initialDraft,
                compile = { assertEquals(assets["$id.kt"], it); calls++; null },
                beforeCompile = cooled, onReport = observe, stagedOrder = true)
        }
        assertTrue(task.start(snapshot))
        val end = withTimeout(2000) { task.observation.first { it.phase == ForgeTask.Phase.FINISHED } }
        assertEquals(1, calls)
        assertEquals(snapshot.pending, end.pending)
        assertEquals(2, ForgeGates.gates(snapshot.designMd, snapshot.auditMapJson, snapshot.newFiles).size)
    }

    @Test fun `подмена после показа или незаполненная постановка блокирует весь прогон`() = runBlocking {
        val confirmed = request
        var calls = 0
        val task = ForgeTask(this, safety, { true }, assets::getValue) { _, _, _ -> calls++; error("вызов") }
        val original = assets.toMap()
        val md = original.getValue("$id.md")
        for ((key, value) in listOf(
            "revision" to "b".repeat(40), "CHECKLIST.md" to original.getValue("CHECKLIST.md") + "\n",
            "$id.kt" to "fun other() = 0", "audit.map" to "", "audit.map" to null,
            "$id.md" to null, "$id.md" to md.replace("origin: TEMPLATE", "origin: UNKNOWN"),
            "$id.md" to md.replace("new-files: none", "new-files: no/Layer.kt"),
            "$id.md" to md.replace("material: ", "material: Другое. "),
            "$id.md" to md.replace("changed: yes", "changed: no"),
            "$id.md" to md.lines().filterNot { it.startsWith("4. ") }.joinToString("\n"),
            "$id.md" to md.replace("depends:source", "depends:phone"),
            "$id.md" to md.replace("gate:human", "gate:unknown"),
            "$id.md" to md.replace("stage:result", "stage:other"),
            "$id.md" to md.replace("stage:result", ""),
            "$id.md" to md.replace("depends:build", "depends:missing"),
            "$id.md" to md.replace("id:build", "id:phone"),
            "$id.md" to md.replace("[x]", "[ ]"),
            "$id.md" to md.replace("evidence:", "depends:phone evidence:"),
            "$id.md" to md + "\n- [ ] без id"
        )) {
            assets.putAll(original)
            if (value == null) assets.remove(key) else assets[key] = value
            assertFalse(key, task.start(confirmed))
            val state = task.observation.value
            assertEquals(ForgeTask.Phase.STOPPED, state.phase)
            assertTrue(state.intakeMissing.isNotEmpty())
            assertNull(state.report)
            assertEquals(ForgeTask.Thermal.NOT_CHECKED, state.thermal)
        }
        assets.putAll(original)
        assertFalse(task.start(confirmed.copy(material = "иной запрос")))
        assertFalse(task.start(confirmed.copy(initialDraft = "fun replaced() = 42")))
        assertFalse(task.start(confirmed.copy(newFiles = listOf("other.kt"))))
        assertFalse(task.start(confirmed.copy(intake = confirmed.intake.copy(orderSha = "0".repeat(40)))))
        yield()
        assertEquals(0, calls)
    }

    @Test fun `предупреждение о плане не запрещает повторную проверку`() {
        for (replacement in listOf("changed: no", "")) {
            val text = File(root, "docs/orders/$id.md").readText()
            assets["$id.md"] = text.replace("changed: yes", replacement)
            assertTrue(com.uroboros.will.forge.ForgeIntake.warnings(request.intake).any { "перечитать" in it })
        }
    }

    @Test fun `наблюдатель видит RUNNING и отмену реального вызова затем новый запуск`() = runBlocking {
        var calls = 0
        val task = ForgeTask(this, safety, { true }, assets::getValue) { r, cooled, observe ->
            ForgeRun.run(r.designMd, r.auditMapJson, r.newFiles, r.initialDraft,
                compile = { if (++calls == 1) kotlinx.coroutines.awaitCancellation() else null },
                beforeCompile = cooled, onReport = observe, stagedOrder = true)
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

    @Test fun comparisonReadsOnlyBundledOrdersAndCannotStartWork() = runBlocking {
        var allowed = true
        var reads = 0
        val local = "forge-core"
        assets["$local.md"] = File(root, "docs/orders/$local.md").readText()
        assets["$local.kt"] = File(root, "tools/forge/fixtures/forge-counterexamples.kt").readText()
        val task = ForgeTask(this, safety, { allowed }, { reads++; assets.getValue(it) },
            graph = { error("Не читать граф") }, estimate = { input ->
                val key = input.intake.orderId
                ForgeAdmission.Estimate("оценка $key", if (key == local) 70000L else 5000L,
                    "m", key, false, 3, 3)
            }) { _, _, _ -> error("Сравнение не запускает сборку") }
        val choices = listOf("forge-linked", "forge-absent", id, local, ForgeAdmission.TASK_ORDER)
        val report = task.assess("Запусти Кузницу для TextFold", choices)
        assertEquals(local, report.first)
        assertEquals("оценка $local", report.details[local])
        assertTrue(report.details.getValue("forge-linked").contains("граф"))
        assertTrue(report.details.getValue("forge-absent").contains("постановку"))
        assertEquals(id, task.assess("Запусти Кузницу, есть 1 минута", choices).first)
        assertEquals(ForgeTask.Phase.IDLE, task.observation.value.phase)
        val before = reads
        allowed = false
        assertNull(task.assess("Запусти Кузницу", choices).first)
        assertEquals(before, reads)
    }
}
