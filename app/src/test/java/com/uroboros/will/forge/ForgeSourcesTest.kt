package com.uroboros.will.forge

import com.uroboros.will.CompileResult
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipInputStream

class ForgeSourcesTest {
    @get:Rule val folder = TemporaryFolder()
    private val root = listOf(File("."), File("..")).first { File(it, "CHECKLIST.md").isFile }
    private val id = "forge-sources"
    private val path = "util/LexemeSpectrum.kt"
    private val main = "util/LocalContinuation.kt"
    private val code = File(root, "app/src/main/java/com/uroboros/$main").readText()
    private val dependency = File(root, "app/src/main/java/com/uroboros/$path").readText()

    private fun read(paths: String = path, text: String? = dependency, layer: String = "L1") =
        ForgeAdmission.read(id) { name ->
            when (name) {
                "revision" -> "a".repeat(40)
                "CHECKLIST.md" -> File(root, name).readText()
                "$id.md" -> File(root, "docs/orders/$name").readText()
                    .replace("dependencies: $path", "dependencies: $paths")
                "audit.map" -> """"$main":"L1","$path":"$layer","a.kt":"L1","b.kt":"L1","""
                "$id.kt" -> code
                "$id.dep.util.LexemeSpectrum.kt" -> requireNotNull(text)
                "$id.dep.a.kt" -> "class A"
                "$id.dep.b.kt" -> "class B"
                else -> error(name)
            }
        }

    @Test fun onlyCompleteBoundedL1Snapshots() {
        assertNotEquals(read(), read(text = dependency + "\n"))
        assertEquals(listOf(dependency, "class A"), read("$path,a.kt").dependencies.map { it.text })
        assertEquals(3, read("$path,a.kt,b.kt").dependencies.size)
        val tooMany = (1..16).joinToString(",") { "Part$it.kt" }
        for (paths in listOf(main, "$path,$path", "../a.kt", "missing.kt", tooMany)) {
            assertThrows(IllegalArgumentException::class.java) { read(paths) }
        }
        for (text in listOf(null, " ", "я".repeat(4097))) {
            assertThrows(IllegalArgumentException::class.java) { read(text = text) }
        }
        assertThrows(IllegalArgumentException::class.java) { read(layer = "L2") }
    }

    private fun wiring() = ForgeWiring({ error("solo") }, { _, _ -> error("infer") }).apply {
        newStudy = { error("study") }
        observeRepair = { _, _ -> error("repair") }
    }

    @Test fun noSoloFallbackOrRepairOnDependencyError() = runBlocking {
        val wiring = wiring()
        assertEquals(ForgeRun.Stop.COMPILER, wiring.runArchived(folder.root, read(), { true }) {}.stop)
        var calls = 0
        wiring.compileTogether = { _, _ ->
            calls++
            CompileResult.CompileFailure("", "e: /tmp/x.dep-1.kt:1:2 ошибка", 1)
        }
        val failed = wiring.runArchived(folder.root, read(), { true }) {}
        assertEquals(ForgeRun.Stop.REPAIR_DISABLED, failed.stop)
        assertTrue(failed.errors.single().file.endsWith(".dep-1.kt"))
        assertEquals(1, calls)
        assertEquals(ForgeRun.Stop.COOLING, wiring.runArchived(folder.root, read(), { false }) {}.stop)
        assertEquals(1, calls)
    }

    @Test fun oneCallAndReceiptWithoutDependencyText() = runBlocking {
        val wiring = wiring()
        wiring.compileTogether = { draft, files ->
            assertEquals(code, draft)
            assertEquals(listOf(dependency), files)
            CompileResult.Success("")
        }
        val report = wiring.runArchived(folder.root, read(), { true }) {}
        assertTrue(report.compiled)
        assertEquals(1, report.attemptLimit)
        assertEquals(1, report.attempts)
        val entry = ForgeArchive.history(folder.root).single()
        assertTrue(entry.describe().contains("dep-1 · $path"))
        val zip = ZipInputStream(entry.exportZip().inputStream()).use {
            buildMap<String, String> {
                while (true) {
                    val part = it.nextEntry ?: break
                    put(part.name, it.readBytes().decodeToString())
                }
            }
        }
        assertEquals(setOf("final.kt", "report.json"), zip.keys)
        assertEquals(code, zip["final.kt"])
        val receipt = JSONObject(zip.getValue("report.json"))
        assertTrue(receipt.isNull("behavior"))
        val dep = receipt.getJSONArray("dependencies").getJSONObject(0)
        assertEquals(2, dep.length())
        assertEquals(path, dep.getString("path"))
        assertEquals(ForgeIntake.checklistRef(dependency), dep.getString("hash"))
    }
}
