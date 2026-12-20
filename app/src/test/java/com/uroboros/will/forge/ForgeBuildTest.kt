package com.uroboros.will.forge

import com.uroboros.safety.SafetyZone
import com.uroboros.safety.SafetyZoneSource
import com.uroboros.will.CompileResult
import com.uroboros.will.tasks.ChatTaskPlan
import com.uroboros.will.tasks.ForgeTask
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipInputStream

class ForgeBuildTest {
    @get:Rule val folder = TemporaryFolder()
    private val id = ForgeAdmission.TASK_ORDER
    private val root = listOf(File("."), File("..")).first { File(it, "CHECKLIST.md").isFile }
    private val assets = mapOf(
        "revision" to "a".repeat(40),
        "CHECKLIST.md" to File(root, "CHECKLIST.md").readText(),
        "$id.md" to File(root, "docs/orders/$id.md").readText(),
        "audit.map" to """"util/TextFold.kt":"L1",""",
    )
    private val task = "В Кузнице напиши функцию Kotlin doubleIt, удваивающую число"
    private val good = "fun doubleIt(n: Int) = n * 2"
    private val bad = "fun doubleIt(n: Int) = x * 2"
    private val diagnostic = "/private/one.kt:1:24: error: unresolved reference: x"
    private val input get() = ForgeAdmission.read(id, null, task, assets::getValue)

    @Test fun onlyConfirmedNaturalRequests() {
        for (request in listOf(task, "Создай в Кузнице класс Counter", "Кузница, реализуй функцию поиска")) {
            assertTrue(request, ChatTaskPlan.forgeBuildRequest(request))
            assertTrue(ChatTaskPlan.needsForgeConfirmation(request))
        }
        for (text in listOf("Не напиши в Кузнице код", "Напиши код", "Собери заказ forge-core",
            "Что за функция в Кузнице?", "«$task»", "Объясни, как Кузница пишет код", "Напиши обзор про код Кузницы")) {
            assertFalse(text, ChatTaskPlan.forgeBuildRequest(text))
        }
        assertThrows(IllegalArgumentException::class.java) { ForgeAdmission.read(id, assets::getValue) }
        assertThrows(IllegalArgumentException::class.java) { ForgeAdmission.read(id, bad, task, assets::getValue) }
        assertThrows(IllegalArgumentException::class.java) { ForgeAdmission.read("forge-core", null, task, assets::getValue) }
        for (text in listOf(" ", "я".repeat(801)))
            assertThrows(IllegalArgumentException::class.java) { ForgeAdmission.read(id, null, text, assets::getValue) }
        assertEquals("", input.initialDraft)
        assertFalse(input.designMd.contains(task))
    }

    @Test fun taskToSecondCompileAndPrivateArchive() = runBlocking {
        val events = mutableListOf<String>()
        val wiring = ForgeWiring({ code ->
            events.add("compile")
            if (code == bad) CompileResult.CompileFailure("", diagnostic, 1)
            else { assertEquals(good, code); CompileResult.Success("") }
        }, { system, request ->
            when (system) {
                ForgeRepair.CREATE -> {
                    assertEquals(task, request)
                    events.add("create")
                    "```kotlin\n$bad\n```"
                }
                ForgeRepair.FIX -> {
                    assertTrue(request.contains(task) && request.contains(bad))
                    assertTrue(request.contains("1:24 unresolved") && !request.contains("/private"))
                    events.add("fix")
                    good
                }
                else -> error("unknown prompt")
            }
        }).apply {
            newStudy = { error("study") }
            observeRepair = { _, _ -> error("prototype") }
        }
        val zone = object : SafetyZoneSource { override val zone = MutableStateFlow(SafetyZone.COMFORT) }
        val runner = ForgeTask(this, zone, { true }, assets::getValue) { r, cool, observe ->
            wiring.runArchived(folder.root, r, cool, observe)
        }
        val confirmed = runner.prepare(id, task = task)
        assertFalse(runner.start(confirmed, task = task + " x"))
        assertTrue(events.isEmpty())
        assertTrue(runner.start(confirmed, task = task))
        val end = withTimeout(5000) { runner.observation.first { it.phase != ForgeTask.Phase.RUNNING } }
        assertEquals(ForgeTask.Phase.FINISHED, end.phase)
        assertEquals(listOf("create", "compile", "fix", "compile"), events)
        assertEquals(listOf("build", "behavior"), end.pending)
        val entry = ForgeArchive.history(folder.root).single()
        assertEquals(task, File(entry.dir, "task.txt").readText())
        assertEquals(bad, File(entry.dir, "draft-1.kt").readText())
        assertEquals(good, File(entry.dir, "final.kt").readText())
        ZipInputStream(entry.exportZip().inputStream()).use {
            assertEquals("report.json", it.nextEntry.name)
            val receipt = JSONObject(it.readBytes().decodeToString())
            assertEquals("MODEL", receipt.getString("finalOrigin"))
            assertEquals(2, receipt.getInt("lastTested"))
            assertTrue(receipt.isNull("behavior"))
            assertFalse(receipt.toString().contains(task))
            assertEquals("final.kt", it.nextEntry.name)
            assertEquals(good, it.readBytes().decodeToString())
            assertNull(it.nextEntry)
        }
    }

    private suspend fun trial(first: String?, next: String? = null, log: String? = diagnostic,
        allowed: Int = 10, refuse: Boolean = false): ForgeRun.ForgeReport {
        var calls = 0
        var checks = 0
        return ForgeRun.run(input.designMd, input.auditMapJson, emptyList(), "", {
            if (refuse) throw ForgeRun.CompilerRefusal("Termux")
            log
        }, beforeCompile = { ++checks <= allowed }, stagedOrder = true, task = task,
            author = { _, _ -> when (++calls) { 1 -> first; 2 -> next; else -> error("third call") } })
    }

    @Test fun malformedOrMissingResponsesAndThermalStops() = runBlocking {
        for (text in listOf(null, "объяснение", "fun f() = TODO()", "Вот код:\n$good", "```\n$good")) {
            val r = trial(text)
            assertEquals(ForgeRun.Stop.GENERATION, r.stop)
            assertEquals(0, r.attempts)
        }
        assertEquals(ForgeRun.Stop.SIZE, trial("a".repeat(6001)).stop)
        for (limit in 0..3) {
            val r = trial(bad, good, allowed = limit)
            assertEquals(ForgeRun.Stop.COOLING, r.stop)
            assertEquals(if (limit < 2) 0 else 1, r.attempts)
        }
        assertEquals(ForgeRun.Stop.COMPILER, trial(good, refuse = true).stop)
        assertEquals(ForgeRun.Stop.NO_DIAGNOSTICS, trial(bad, log = "unreadable").stop)
    }

    @Test fun honestStopAndBudget() = runBlocking {
        for (failed in listOf(null, bad, "fun other() = 0", "проза")) {
            val r = trial(bad, failed)
            assertEquals(ForgeRun.Stop.REPAIR_STOPPED, r.stop)
            assertEquals(bad, r.draft)
            assertEquals(1, r.attempts)
        }
        val long = bad + "\n//" + "x".repeat(5950)
        assertEquals(ForgeRun.Stop.REPAIR_STOPPED, trial(long, good).stop)
        val failed = trial(bad, good)
        assertEquals(ForgeRun.Stop.LIMIT, failed.stop)
        assertEquals(2, failed.attempts)
        assertEquals(good, failed.draft)
        val accepted = trial(good, log = null)
        assertTrue(accepted.compiled)
        assertEquals(1, accepted.attempts)
    }
}
