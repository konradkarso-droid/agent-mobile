package com.uroboros.will.forge

import com.uroboros.will.CompileResult
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ForgeCoreTest {
    @get:Rule val folder = TemporaryFolder()
    private val id = Counterexamples.CORE_ORDER
    private val root = listOf(File("."), File("..")).first { File(it, "CHECKLIST.md").isFile }
    private val bad = File(root, "tools/forge/fixtures/forge-counterexamples.kt").readText()
    private val good = bad.replace("'Ё'", "'ё'")
    private fun input(text: String = bad) = ForgeAdmission.read(id) {
        when (it) {
            "revision" -> "a".repeat(40)
            "CHECKLIST.md" -> File(root, it).readText()
            "$id.md" -> File(root, "docs/orders/$it").readText()
            "$id.kt" -> text
            "audit.map" -> """"util/TextFold.kt":"L1","""
            else -> error(it)
        }
    }

    private val mobile = ForgeCore.Profile.MOBILE
    private val desktop = ForgeCore.Profile.DESKTOP

    @Test fun equivalentToExhaustiveForwardEnumeration() {
        val random = kotlin.random.Random(318)
        val alphabet = "abcx"
        repeat(120) { i ->
            val rules = List(6) { "" + alphabet.random(random) + alphabet.random(random) }
            val steps = i % 5
            val start = alphabet.take(1 + random.nextInt(4))
            // Независимый полный перебор без отсечения и без таблицы.
            fun all(s: String, n: Int): Set<String> = if (n == 0) setOf(s)
                else rules.flatMap { all(s.replace(it[0], it[1]), n - 1) }.toSet()
            val possible = all(start, steps)
            val goal = if (i % 2 == 0) possible.random(random)
                else start.map { alphabet.random(random) }.joinToString("")
            val task = ForgeCore.Task(alphabet, start, goal, rules.joinToString(""), steps)
            for (p in ForgeCore.Profile.entries) {
                if (steps > p.maxSteps) continue
                val result = ForgeCore.solve(task, p)
                val expected = if (goal in possible) ForgeCore.Status.MATCH else ForgeCore.Status.EXHAUSTED
                assertEquals(task.toString(), expected, result.status)
                assertTrue(result.nodes <= p.budget)
                if (goal in possible) {
                    assertEquals(steps, result.program.size)
                    assertTrue(rules.containsAll(result.program))
                    assertEquals(goal, result.program.fold(start) { s, op -> s.replace(op[0], op[1]) })
                } else assertTrue(result.program.isEmpty())
            }
        }
    }

    @Test fun feedbackAndOneSharedBudget() {
        val task = ForgeCore.Task("abcdx", "dxca", "adda", "dcdabccbxdbx", 5)
        val r = ForgeCore.solve(task, desktop)
        assertEquals(ForgeCore.Status.MATCH, r.status)
        assertTrue(r.failures.isNotEmpty())
        assertEquals(1 + r.failures.size, r.checks)
        assertTrue(r.forward > 0)
        for (limit in listOf(0, r.nodes - 1)) {
            val partial = ForgeCore.solve(task, desktop, limit)
            assertEquals(ForgeCore.Status.BUDGET, partial.status)
            assertEquals(limit, partial.nodes)
            assertTrue(partial.program.isEmpty())
        }
        assertThrows(IllegalArgumentException::class.java) { ForgeCore.solve(task, mobile) }
    }

    @Test fun onlyCompletedDeadEndsCanBeReused() {
        val task = ForgeCore.Task("abc", "a", "c", "abaa", 4)
        val r = ForgeCore.solve(task, desktop)
        assertEquals(ForgeCore.Status.EXHAUSTED, r.status)
        assertTrue(r.reused > 0)
        assertEquals(ForgeCore.Status.MATCH, ForgeCore.solve(task.copy(goal = "b"), desktop).status)
        assertThrows(IllegalArgumentException::class.java) { task.copy(rules = "a") }
        assertThrows(IllegalArgumentException::class.java) { task.copy(goal = "z") }
        assertThrows(IllegalArgumentException::class.java) { task.copy(input = "aa", goal = "ab") }
        assertThrows(IllegalArgumentException::class.java) { ForgeCore.solve(task, desktop, 50001) }
    }

    @Test fun bothProfilesReproduceOnlyThePinnedPatch() {
        for (p in ForgeCore.Profile.entries) {
            val local = Counterexamples.local(bad, p)!!
            assertEquals(good, local.draft)
            assertEquals(2, local.initial.failures.size)
            assertTrue(local.search.nodes in 1..43)
            assertNull(Counterexamples.local(good, p))
        }
        assertThrows(IllegalArgumentException::class.java) { input(bad + " ") }
    }

    @Test fun singleCompilationWithoutModelAndVerifiedOrigin() = runBlocking {
        var calls = 0
        val wiring = ForgeWiring({ calls++; assertEquals(good, it); CompileResult.Success("") },
            { _, _ -> error("no inference") })
        wiring.observeRepair = { _, _ -> error("no observer") }
        wiring.newStudy = { error("no study") }
        val report = wiring.runArchived(folder.root, input(), { true }) {}
        assertTrue(report.compiled)
        assertNull(report.stop)
        assertEquals(1, calls)
        assertEquals(1, report.attemptLimit)
        val entry = ForgeArchive.history(folder.root).single()
        assertTrue(entry.describe().contains("4/6"))
        assertTrue(entry.describe().contains("6/6"))
        val files = mutableMapOf<String,String>()
        java.util.zip.ZipInputStream(entry.exportZip().inputStream()).use { zip ->
            while (true) {
                val name = zip.nextEntry?.name ?: break
                files[name] = zip.readBytes().decodeToString()
            }
        }
        assertEquals(setOf("final.kt","report.json"), files.keys)
        assertEquals(good, files["final.kt"])
        val row = org.json.JSONObject(files.getValue("report.json"))
        assertEquals("CORE", row.getString("finalOrigin"))
        assertEquals("TEMPLATE", row.getString("origin"))
        assertTrue(row.isNull("behavior"))
        File(entry.dir, "template.kt").writeText(good)
        assertThrows(IllegalStateException::class.java) { entry.exportZip() }
        Unit
    }

    @Test fun thermalDenialDuringSearchLeavesNoTestedArtifact() = runBlocking {
        for (allowed in 0..1) {
            var n = 0
            val report = ForgeWiring({ error("no compilation") }, { _, _ -> error("no inference") })
                .runArchived(folder.root, input(), { ++n <= allowed }) {}
            assertEquals(ForgeRun.Stop.COOLING, report.stop)
            assertFalse(report.draftTested)
            assertEquals(bad, report.draft)
            assertEquals(0, report.attempts)
        }
        assertTrue(ForgeArchive.history(folder.root).none { it.canExport() })
    }

    @Test fun compilerErrorDoesNotTriggerFallbackOrClaimSuccess() = runBlocking {
        val report = ForgeWiring({
            CompileResult.CompileFailure("", "e: /tmp/S.kt:5:24 Unresolved reference: Locale", 1)
        }, { _, _ -> error("no inference") }).runArchived(folder.root, input(), { true }) {}
        assertEquals(ForgeRun.Stop.REPAIR_DISABLED, report.stop)
        assertFalse(report.compiled)
        assertEquals(1, report.attempts)
        assertTrue(report.errors.single().message.contains("Locale"))
        assertFalse(report.samples.any { "6/6" in it })
    }
}
