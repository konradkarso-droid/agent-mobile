package com.uroboros.will.forge

import com.uroboros.will.CompileResult
import com.uroboros.will.tasks.ForgeDialogue
import com.uroboros.will.tasks.ChatTaskPlan
import com.uroboros.will.forge.FunctionGraph.Join
import com.uroboros.will.forge.FunctionGraph.Part
import com.uroboros.will.forge.FunctionGraph.Merge
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipInputStream

class FunctionGraphTest {
    @get:Rule val folder = TemporaryFolder()
    private val revision = "a".repeat(40)

    private fun asset(name: String) = when (name) {
        "revision" -> revision
        "CHECKLIST.md" -> File(root, name).readText()
        "audit.map" -> """"util/TextFold.kt":"L1","""
        else -> File(root, "docs/orders/$name").readText()
    }

    private val root = listOf(File("."), File("..")).first { File(it, "CHECKLIST.md").isFile }
    private val goal = "Напиши функцию, которая удваивает число, к результату прибавляет 3, " +
        "из того же результата вычитает 1 и складывает оба значения."
    private val twice = IntChain.segment("удваивает число")!!
    private val calls = mutableListOf<String>()
    private val wiring = ForgeWiring({ calls += it; CompileResult.Success("") }, { _, _ -> error("вызов модели") })

    private fun input(text: String) = ForgeAdmission.read(ForgeAdmission.TASK_ORDER, null, text, null, ::asset)
    private fun task(text: String = goal) = ForgeDialogue().receive(text, true)!!.task!!

    @Test fun orderFollowsDependenciesAndPreservesPositionsOfArguments() {
        val nodes = listOf(Part(5, 4, twice), Merge(4, 3, 2, Join.DIFFERENCE),
            Part(2, 1, IntChain.segment("прибавляет 3")!!), Part(1, 0, twice),
            Part(3, 1, IntChain.segment("вычитает 1")!!))
        val graph = FunctionGraph.build(nodes, 5)
        assertEquals(graph.code, FunctionGraph.build(nodes.reversed(), 5).code)
        assertEquals(5, graph.count)
        assertTrue("part4(v3, v2)" in graph.code)
        assertTrue("3 → -8" in graph.examples().shown)
        val repeated = FunctionGraph.build(listOf(Merge(1, 8, 8, Join.SUM), Part(8, 0, twice)), 1)
        assertTrue("3 → 12" in repeated.examples().shown)
        assertTrue(repeated.code.indexOf("val v8") < repeated.code.indexOf("val v1"))
    }

    @Test fun malformedGraphsAreRefusedBeforeSourceGeneration() {
        fun reject(reason: String, vararg nodes: FunctionGraph.Node) {
            val failure = runCatching { FunctionGraph.build(nodes.toList(), 2) }.exceptionOrNull()
            assertTrue("$reason / $failure", failure is IllegalArgumentException && reason in failure.message.orEmpty())
        }
        val first = Part(1, 0, twice)
        reject("нет входа", first, Merge(2, 1, 3, Join.MAX))
        reject("Цикл", Part(1, 2, twice), Part(2, 1, twice))
        reject("Цикл", first, Merge(2, 1, 2, Join.SUM))
        reject("не ведёт", first, Part(2, 0, twice))
        reject("повторные", first, first)
        reject("номера", Part(0, 0, twice), Part(2, 0, twice))
        reject("итоговая", first, Part(3, 1, twice))
        reject("бюджета", *(1..ForgeCore.Profile.MOBILE.budget + 1).map { Part(it, it - 1, twice) }.toTypedArray())
    }

    @Test fun twoParameterReaderIsSeparateFromUnaryTasks() {
        val sum = "fun part4(a: Int, b: Int): Int = a + b"
        assertNull(IntExamples.operation(sum)!!(1))
        assertEquals(Int.MIN_VALUE, FunctionGraph.binaryOperation(sum)!!(Int.MAX_VALUE, 1))
        for (invalid in listOf(sum.replace("b:", "a:"), sum.replace(" + b", " + c"), sum.replace(", b: Int", "")))
            assertNull(FunctionGraph.binaryOperation(invalid))
    }

    @Test fun explicitBranchesOnlyAndAllFourJoins() {
        assertNull(FunctionGraph.parse(goal.replace("из того же результата", "из результата")))
        assertNull(FunctionGraph.parse(goal + " Затем ещё что-нибудь."))
        assertNull(FunctionGraph.parse(goal.replace("прибавляет", "вычитает")))
        assertNull(FunctionGraph.parse("Напиши функцию, которая удваивает число и прибавляет 3"))
        for ((join, expected) in mapOf("выбирает большее" to 9, "выбирает меньшее" to 5,
            "вычитает второе из первого" to 4, "складывает значения" to 14)) {
            val request = task(goal.replace("складывает оба значения", join))
            assertTrue("3 → $expected" in request)
            assertTrue(input(request).localFirst)
        }
    }

    @Test fun fromConversationToOneVerifiedFile() = runBlocking {
        assertTrue(ChatTaskPlan.forgeBuildRequest(goal))
        val request = task()
        assertTrue("3 → 14" in request && "-7 → -26" in request)
        val approved = input(request)
        val graph = approved.stages!!
        assertEquals(4, graph.count)
        assertTrue("№2 и №3" in approved.localSteps!!)
        assertEquals(1, graph.code.lines().count { "part1(n)" in it })
        assertTrue("part2(v1)" in graph.code && "part3(v1)" in graph.code)
        val result = wiring.runArchived(folder.root, approved, { true }) {}
        assertNull(result.stop)
        assertEquals(listOf(graph.code), calls)
        assertEquals(4, result.exampleMatches)
        assertEquals(1, result.controlMatches)
        val entry = ForgeArchive.history(folder.root).single()
        assertTrue(entry.canExport())
        ZipInputStream(entry.exportZip().inputStream()).use { zip ->
            assertEquals("report.json", zip.nextEntry.name)
            assertEquals(4, JSONObject(zip.readBytes().decodeToString()).getInt("stages"))
            assertEquals("final.kt", zip.nextEntry.name)
            assertEquals(graph.code, zip.readBytes().decodeToString())
        }
    }

    @Test fun openMismatchCoolingAndFailedControlNeverReleaseCode() = runBlocking {
        val request = task()
        assertTrue(runCatching { input(request.replace("3 → 14", "3 → 15")) }.isFailure)
        assertTrue(runCatching { input(request.substringBefore("Контроль:")) }.isFailure)
        val cold = wiring.runArchived(folder.root, input(request), { false }) {}
        assertEquals(ForgeRun.Stop.COOLING, cold.stop)
        assertTrue(calls.isEmpty())
        val bad = input(request.replace("-7 → -26", "-7 → -25"))
        assertEquals(input(request).stages!!.code, bad.stages!!.code)
        val failed = wiring.runArchived(folder.root, bad, { true }) {}
        assertEquals(ForgeRun.Stop.SAMPLES, failed.stop)
        assertEquals(0, failed.controlMatches)
        assertFalse(ForgeArchive.history(folder.root).any { it.canExport() })
    }

    @Test fun maskedBranchOrRewiredInputCannotPassReplay() = runBlocking {
        val approved = input(task(goal.replace("складывает оба значения", "выбирает большее")))
        val code = approved.stages!!.code
        val result = wiring.runArchived(folder.root, approved, { true }) {}
        assertNull(result.stop)
        val entry = ForgeArchive.history(folder.root).single()
        assertTrue(entry.canExport())
        for (changed in listOf(code.replace("n - 1", "n - 2"), code.replace("part4(v2, v3)", "part4(v2, v2)"))) {
            assertNotEquals(code, changed)
            File(entry.dir, "draft-1.kt").writeText(changed)
            File(entry.dir, "final.kt").writeText(changed)
            val row = File(entry.dir, "report.json")
            row.writeText(JSONObject(row.readText()).put("finalHash", ForgeIntake.checklistRef(changed)).toString())
            assertFalse(entry.canExport())
            assertTrue(runCatching { entry.exportZip() }.isFailure)
        }
    }
}
