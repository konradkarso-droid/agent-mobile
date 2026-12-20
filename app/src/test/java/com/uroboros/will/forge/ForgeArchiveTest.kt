package com.uroboros.will.forge

import com.uroboros.will.CompileResult
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipInputStream

class ForgeArchiveTest {
    @get:Rule val folder = TemporaryFolder()
    private val id = "forge-stage-admission"
    private val root = listOf(File("."), File("..")).first { File(it, "CHECKLIST.md").isFile }
    private val source = "fun a() = missing"
    private val repair = "fun a() = 42"
    private val cleaned = "e: /tmp/S.kt:1:2 ошибка"
    private val raw = "private-path: jansi\n$cleaned"
    private val input = ForgeAdmission.read(id) {
        when (it) {
            "revision" -> "a".repeat(40)
            "CHECKLIST.md" -> File(root, it).readText()
            "$id.md" -> File(root, "docs/orders/$it").readText()
            "$id.kt" -> source
            "audit.map" -> """"util/TextFold.kt":"L1","""
            else -> error(it)
        }
    }

    private fun history() = ForgeArchive.history(folder.root)
    private fun readZip(entry: ForgeArchive) = ZipInputStream(entry.exportZip().inputStream()).use { zip ->
        buildMap<String, String> {
            while (true) {
                val part = zip.nextEntry ?: break
                put(part.name, zip.readBytes().decodeToString())
            }
        }
    }

    @Test fun archiveBeforeCompilerAndBeforeRepair() = runBlocking {
        var calls = 0
        val wiring = ForgeWiring({ draft ->
            val dir = history().single().dir
            assertEquals(draft, File(dir, "draft-${++calls}.kt").readText())
            if (calls == 1) CompileResult.CompileFailure("", cleaned, 1, raw)
            else CompileResult.Success("", "private success warning", true)
        }, { prompt, _ ->
            val dir = history().single().dir
            assertEquals(raw, File(dir, "stderr-1.log").readText())
            assertFalse(prompt.contains("private-path"))
            repair
        })
        val result = wiring.runArchived(folder.root, input, { true }) {}
        assertTrue(result.compiled)
        val entry = history().single()
        assertTrue(entry.canExport())
        assertTrue(entry.describe().contains("усечён"))
        assertEquals(input.designMd, File(entry.dir, "order.md").readText())
        val zip = readZip(entry)
        assertEquals(setOf("final.kt", "report.json"), zip.keys)
        assertEquals(repair, zip.getValue("final.kt"))
        assertFalse(zip.values.any { "private" in it || "/tmp" in it || "missing" in it })
        val receipt = JSONObject(zip.getValue("report.json"))
        assertEquals(2, receipt.getInt("lastTested"))
        assertEquals("MODEL", receipt.getString("finalOrigin"))
        assertTrue(receipt.has("behavior") && receipt.isNull("behavior"))
        assertEquals(2, receipt.getJSONArray("pending").length())
    }

    @Test fun unrecognizedSecondAttemptKeepsTheFirstTestedText() = runBlocking {
        val wiring = ForgeWiring({ candidate ->
            if (candidate == source) CompileResult.CompileFailure("", cleaned, 1, raw)
            else CompileResult.CompileFailure("", "", 1, "")
        }, { _, _ -> repair })
        val report = wiring.runArchived(folder.root, input, { true }) {}
        assertEquals(ForgeRun.Stop.NO_DIAGNOSTICS, report.stop)
        val entry = history().single()
        assertEquals(repair, File(entry.dir, "draft-2.kt").readText())
        assertEquals("", File(entry.dir, "stderr-2.log").readText())
        assertEquals(source, File(entry.dir, "final.kt").readText())
        val receipt = JSONObject(readZip(entry).getValue("report.json"))
        assertEquals(1, receipt.getInt("lastTested"))
        assertEquals("FAILED", receipt.getString("finalOutcome"))
        assertEquals("UNRECOGNIZED", receipt.getString("compilation"))
        assertFalse(receipt.getBoolean("compiled"))
    }

    @Test fun interruptedWriterAndFreshConfirmationAreSeparate() = runBlocking {
        val lost = ForgeArchive.begin(folder.root, input)
        lost.before(source)
        lost.after(1, CompileResult.CompileFailure("", cleaned, 1, raw))
        lost.before(repair)
        val recovered = history().single()
        assertTrue(recovered.describe().contains("2 · UNKNOWN"))
        assertTrue(recovered.describe().contains("испытанная попытка: 1"))
        assertFalse(recovered.canExport())
        assertTrue(runCatching { recovered.exportZip() }.isFailure)
        val wiring = ForgeWiring({ CompileResult.Success("", "") }, { _, _ -> error("infer") })
        wiring.runArchived(folder.root, input, { true }) {}
        assertEquals(2, history().size)
        assertEquals(repair, File(lost.dir, "draft-2.kt").readText())
        val completed = history().single { it.dir != lost.dir }
        File(completed.dir, "final.kt").writeText("changed")
        assertTrue(runCatching { completed.exportZip() }.isFailure)
    }

    @Test fun cancellationRecordsNoCompilerAnswer() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val wiring = ForgeWiring({ entered.complete(Unit); awaitCancellation() }, { _, _ -> error("infer") })
        val job = launch { wiring.runArchived(folder.root, input, { true }) {} }
        withTimeout(5000) { entered.await() }
        job.cancelAndJoin()
        val entry = history().single()
        assertTrue(entry.describe().contains("CANCELLED"))
        assertFalse(File(entry.dir, "stderr-1.log").exists())
        assertFalse(entry.canExport())
    }

    @Test fun missingToolDoesNotInventEmptyStderr() = runBlocking {
        for (result in listOf(CompileResult.Denied("denied"), CompileResult.Unavailable("no response"),
            CompileResult.Unavailable("infra", "jansi private", false, 1))) {
            val wiring = ForgeWiring({ result }, { _, _ -> error("infer") })
            assertEquals(ForgeRun.Stop.COMPILER, wiring.runArchived(folder.root, input, { true }) {}.stop)
        }
        assertEquals(3, history().size)
        assertTrue(history().none { it.canExport() })
        assertEquals("jansi private", history().map { File(it.dir, "stderr-1.log") }.single { it.exists() }.readText())
    }

    @Test fun noWritableArchiveMeansNoWork() = runBlocking {
        File(folder.root, "forge").writeText("occupied")
        var calls = 0
        val wiring = ForgeWiring({ calls++; CompileResult.Success("") }, { _, _ -> calls++; repair })
        assertTrue(runCatching { wiring.runArchived(folder.root, input, { true }) {} }.isFailure)
        assertEquals(0, calls)
    }
}
