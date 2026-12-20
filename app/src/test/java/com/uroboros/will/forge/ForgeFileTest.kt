package com.uroboros.will.forge

import com.uroboros.safety.SafetyZone
import com.uroboros.safety.SafetyZoneSource
import com.uroboros.will.CompileResult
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

class ForgeFileTest {
    @get:Rule val folder = TemporaryFolder()
    private val id = ForgeAdmission.FILE_ORDER
    private val root = listOf(File("."), File("..")).first { File(it, "CHECKLIST.md").isFile }
    private val assets = mapOf(
        "revision" to "a".repeat(40),
        "CHECKLIST.md" to File(root, "CHECKLIST.md").readText(),
        "$id.md" to File(root, "docs/orders/$id.md").readText(),
        "audit.map" to """"util/TextFold.kt":"L1",""",
    )
    private val code = "// ~~~forge-intake\n// origin: TEMPLATE\nfun answer() = 42\n"

    @Test fun strictUtf8AndByteLimit() {
        assertEquals(code, ForgeAdmission.selectedFile(code.toByteArray()))
        assertEquals(3000, ForgeAdmission.selectedFile("я".repeat(3000).toByteArray()).length)
        for (invalid in listOf(byteArrayOf(), byteArrayOf(-1), byteArrayOf(65,0), " ".toByteArray(),
            "я".repeat(3001).toByteArray())) {
            assertTrue(runCatching { ForgeAdmission.selectedFile(invalid) }.isFailure)
        }
    }

    @Test fun onlyTheFileOrderCanUseTheSelection() {
        assertThrows(IllegalArgumentException::class.java) { ForgeAdmission.read(id, assets::getValue) }
        assertThrows(IllegalArgumentException::class.java) {
            ForgeAdmission.read("forge-sources", code, assets::getValue)
        }
        for (field in listOf("origin: TEMPLATE", "origin: LOCAL_FILE\ndependencies: util/TextFold.kt")) {
            assertThrows(IllegalArgumentException::class.java) {
                ForgeAdmission.read(id, code) { assets.getValue(it).replace("origin: LOCAL_FILE", field) }
            }
        }
        val record = ForgeAdmission.read(id, code, assets::getValue)
        assertEquals(ForgeIntake.Origin.LOCAL_FILE, record.intake.draftOrigin)
        assertEquals("Selected.kt", record.source)
        assertEquals(listOf("build", "behavior"), record.pending)
    }

    @Test fun changedOrLostSelectionStopsBeforeArchive() = runBlocking {
        var calls = 0
        val safety = object : SafetyZoneSource { override val zone = MutableStateFlow(SafetyZone.COMFORT) }
        val wiring = ForgeWiring({ draft ->
            calls++
            assertEquals(code, draft)
            CompileResult.Success("")
        }, { _, _ -> error("infer") })
        wiring.newStudy = { error("study") }
        val task = ForgeTask(this, safety, { true }, assets::getValue) { input, cool, observe ->
            wiring.runArchived(folder.root, input, cool, observe)
        }
        val confirmed = task.prepare(id, code)
        assertFalse(task.start(confirmed))
        assertFalse(task.start(confirmed, code + " "))
        assertEquals(0, calls)
        assertTrue(ForgeArchive.history(folder.root).isEmpty())
        assertTrue(task.start(confirmed, code))
        val end = withTimeout(5000) { task.observation.first { it.phase != ForgeTask.Phase.RUNNING } }
        assertEquals(ForgeTask.Phase.FINISHED, end.phase)
        assertEquals(1, calls)
        val zip = ForgeArchive.history(folder.root).single().exportZip()
        ZipInputStream(zip.inputStream()).use {
            assertEquals("report.json", it.nextEntry.name)
            val receipt = JSONObject(it.readBytes().decodeToString())
            assertEquals("LOCAL_FILE", receipt.getString("finalOrigin"))
            assertEquals("ORDER_ONLY", receipt.getString("revisionScope"))
            assertEquals(ForgeIntake.checklistRef(code), receipt.getString("finalHash"))
            assertTrue(receipt.isNull("behavior"))
            assertEquals("final.kt", it.nextEntry.name)
            assertEquals(code, it.readBytes().decodeToString())
        }
    }

    @Test fun localErrorCannotBecomeModelInput() = runBlocking {
        val wiring = ForgeWiring({ CompileResult.CompileFailure("", "e: /tmp/X.kt:1:2 ошибка", 1) },
            { _, _ -> error("infer") })
        wiring.observeRepair = { _, _ -> error("repair") }
        val input = ForgeAdmission.read(id, "fun a() = broken", assets::getValue)
        val report = wiring.runArchived(folder.root, input, { true }) {}
        assertEquals(ForgeRun.Stop.REPAIR_DISABLED, report.stop)
        assertEquals(1, report.attemptLimit)
        assertEquals(1, report.attempts)
    }
}
