package com.uroboros.will.forge

import com.uroboros.project.KotlinTree
import com.uroboros.project.ProjectGraph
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

class LinkedChangeTest {
    @get:Rule val folder = TemporaryFolder()
    private val id = LinkedChange.ORDER
    private val sha = "a".repeat(40)
    private val root = listOf(File("."), File("..")).first { File(it, "CHECKLIST.md").isFile }
    private val paths = listOf("TaskExamples", "IntExamples", "StringExamples").map { "will/forge/$it.kt" }
    private val sources = paths.map { File(root, LinkedChange.ROOT + it).readText() }
    private val testPath = "app/src/test/java/com/uroboros/will/forge/IntExamplesTest.kt"
    private val order = File(root, "docs/orders/$id.md").readText()
    private fun dep(i: Int) = "$id.dep." + paths[i].replace('/', '.')
    private val assets = mutableMapOf(
        "revision" to sha, "CHECKLIST.md" to File(root, "CHECKLIST.md").readText(),
        "$id.md" to order, "audit.map" to paths.joinToString(",") { "\"$it\":\"L1\"" },
        "$id.kt" to sources[0], dep(1) to sources[1], dep(2) to sources[2],
    )

    private fun node(path: String, text: String) = with(KotlinTree) { read(path, text).fileNode() }
    private val files by lazy {
        paths.mapIndexed { i, path -> node(LinkedChange.ROOT + path, sources[i]) } +
            node(testPath, File(root, testPath).readText())
    }
    private fun graph(revision: String = sha, nodes: List<ProjectGraph.FileNode> = files) =
        ProjectGraph("agent-mobile", revision, nodes)
    private fun input(snapshot: ProjectGraph = graph()) =
        ForgeAdmission.read(id, null, null, { snapshot }, assets::getValue)

    @Test fun linkedTestWithARefusalComesBeforeANameMatch() {
        val witness = testPath.replace("IntExamplesTest", "ZBoundaryTest")
        val test = node(witness, """
            class ZBoundaryTest {
                fun reject() { assertNull(TaskExamples.parse("")) }
            }
        """.trimIndent())
        val plan = requireNotNull(input(graph(nodes = files + test)).linked)
        assertEquals(listOf(witness, testPath), plan.tests)
        assertTrue(plan.summary().contains("не запускались"))
        assertEquals(6, plan.edits.size)
    }

    @Test fun resolvesBothDirectionsAndSuggestsTestsThroughCompanion() {
        val snapshot = graph()
        val target = snapshot.find("TaskExamples.Companion.parse").single()
        assertTrue(snapshot.impact(target, 2).steps.any { it.origin.file.path == testPath })
        val request = input(snapshot)
        val change = requireNotNull(request.linked)
        assertEquals(6, change.edits.size)
        assertEquals(listOf(testPath), change.tests)
        assertEquals(sources.first(), request.initialDraft)
        assertEquals(sources.drop(1), request.dependencies.map { it.text })
        assertEquals(sources[0].replace(".rows(", ".parseRows("), request.compileDraft)
        assertEquals(sources.drop(1).map { it.replace("fun rows(", "fun parseRows(") },
            request.compileDependencies.map { it.text })
        assertTrue(request.compileDependencies.first().text.contains("val rows ="))
    }

    @Test fun noGuessingWhenGraphDoesNotMatch() {
        val dep = files[1]
        val ambiguous = dep.copy(path = LinkedChange.ROOT + "Duplicate.kt")
        val external = node(LinkedChange.ROOT + "External.kt", "fun outside() = IntExamples.rows(\"a\")")
        val damaged = dep.copy(errors = listOf(1))
        val overload = dep.copy(functions = dep.functions + dep.functions.single { it.name == "rows" }.copy(start = 99999))
        for (nodes in listOf(files.dropLast(2), files + ambiguous, files + external,
            files - dep + damaged, files - dep + overload)) {
            assertThrows(IllegalArgumentException::class.java) { input(graph(nodes = nodes)) }
        }
        assertThrows(IllegalArgumentException::class.java) { input(graph("b".repeat(40))) }
        assertThrows(IllegalArgumentException::class.java) { ForgeAdmission.read(id, assets::getValue) }
        assets[dep(1)] = sources[1] + " "
        assertThrows(IllegalArgumentException::class.java) { input() }
    }

    @Test fun rejectUnrelatedFilesCollisionOverflowAndIncompleteOrder() {
        for (rule in listOf("rows -> parse", "rows -> rows", "rows -> ../file", "missing -> read",
            "rows -> " + "x".repeat(170))) {
            assets["$id.md"] = order.replace("rows -> parseRows", rule)
            assertThrows(IllegalArgumentException::class.java) { input() }
        }
        assets["$id.md"] = order.replace("," + paths[2], "")
        assertThrows(IllegalArgumentException::class.java) { input() }
        assets["$id.md"] = order.replace("rename: rows -> parseRows", "")
        assertThrows(IllegalArgumentException::class.java) { input() }
    }

    @Test fun changedSnapshotStopsBeforeArchiveAndWholeSetCompilesOnce() = runBlocking {
        var calls = 0
        var snapshot = graph()
        val safety = object : SafetyZoneSource { override val zone = MutableStateFlow(SafetyZone.COMFORT) }
        val wiring = ForgeWiring({ error("solo") }, { _, _ -> error("infer") }).apply {
            newStudy = { error("study") }
            compileTogether = { main, dependencies ->
                calls++
                assertEquals(sources[0].replace(".rows(", ".parseRows("), main)
                assertEquals(sources.drop(1).map { it.replace("fun rows(", "fun parseRows(") }, dependencies)
                CompileResult.Success("")
            }
        }
        val task = ForgeTask(this, safety, { true }, assets::getValue, { snapshot }) { r, cool, observe ->
            wiring.runArchived(folder.root, r, cool, observe)
        }
        val approved = task.prepare(id)
        assets["revision"] = "b".repeat(40)
        snapshot = graph(assets.getValue("revision"))
        assertFalse(task.start(approved))
        assets["revision"] = sha
        assertFalse(task.start(approved))
        snapshot = graph()
        assets[dep(2)] = sources[2] + "\n"
        assertFalse(task.start(approved))
        assertEquals(0, calls)
        assertTrue(ForgeArchive.history(folder.root).isEmpty())
        assets[dep(2)] = sources[2]
        assertTrue(task.start(approved))
        val end = withTimeout(5000) { task.observation.first { it.phase != ForgeTask.Phase.RUNNING } }
        assertEquals(ForgeTask.Phase.FINISHED, end.phase)
        assertEquals(1, calls)
        assertEquals(1, end.report?.attemptLimit)
        val entry = ForgeArchive.history(folder.root).single()
        val build = ForgeBoard.load(folder.root).cards.single()
        ForgeBoard.record(build, true, "Сборка с правкой прошла")
        val next = ForgeBoard.load(folder.root).cards.single()
        assertTrue("IntExamplesTest.kt" in next.step.title)
        assertTrue(entry.canExport())
        val zip = ZipInputStream(entry.exportZip().inputStream()).use { stream ->
            buildMap<String, String> {
                while (true) {
                    val name = stream.nextEntry?.name ?: break
                    put(name, stream.readBytes().decodeToString())
                }
            }
        }
        assertEquals((paths.map { LinkedChange.ROOT + it } + listOf("changes.txt", "report.json")).toSet(), zip.keys)
        val receipt = JSONObject(zip.getValue("report.json"))
        assertEquals("CORE", receipt.getString("finalOrigin"))
        assertTrue(receipt.isNull("behavior"))
        val plan = receipt.getJSONObject("linked")
        assertFalse(plan.getBoolean("testsRun"))
        assertEquals(sha, plan.getString("revision"))
        for ((i, path) in paths.withIndex()) {
            val item = plan.getJSONArray("files").getJSONObject(i)
            assertEquals(ForgeIntake.checklistRef(sources[i]), item.getString("before"))
            assertEquals(ForgeIntake.checklistRef(zip.getValue(LinkedChange.ROOT + path)), item.getString("after"))
        }
        for (name in listOf("changes.txt", "linked-1.kt", "linked-2.kt", "final.kt")) {
            val file = File(entry.dir, name)
            val text = file.readText()
            file.appendText(" ")
            assertFalse(entry.canExport())
            assertTrue(runCatching { ForgeBoard.record(next, true, "Старый результат") }.isFailure)
            assertTrue(runCatching { entry.exportZip() }.isFailure)
            file.writeText(text)
        }
    }

    @Test fun failedBundleNeverTurnsIntoSingleFileRepairOrPartialExport() = runBlocking {
        val wiring = ForgeWiring({ error("solo") }, { _, _ -> error("infer") }).apply {
            compileTogether = { _, _ -> CompileResult.CompileFailure("", "e: X.dep-1.kt:5:4 error", 1) }
        }
        val report = wiring.runArchived(folder.root, input(), { true }) {}
        assertEquals(ForgeRun.Stop.REPAIR_DISABLED, report.stop)
        assertEquals(1, report.attempts)
        val archive = ForgeArchive.history(folder.root).single()
        assertFalse(archive.canExport())
        assertTrue(runCatching { archive.exportZip() }.isFailure)
    }
}
