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

    private fun repair(source: String, request: String = task()) =
        ForgeAdmission.read(ForgeAdmission.REPAIR_ORDER, source, request, null, ::asset)

    private val nested = goal.dropLast(1) + ", затем к сумме прибавляет 5, " +
        "из исходного числа вычитает 2 и складывает оба значения."

    @Test fun nestedRepairPreservesBothLevelsAndChecksEverySubset() = runBlocking<Unit> {
        val request = task(nested)
        assertTrue("3 → 20" in request && "0 → 5" in request && "-7 → -30" in request)
        val correct = input(request).stages!!.code
        assertTrue("part5(v4)" in correct && "part6(n)" in correct && "part7(v5, v6)" in correct)
        val edits = listOf("n * 2" to "n * 3", "n + 3" to "n + 4", "n - 1" to "n - 2",
            "part4(a: Int, b: Int): Int = a + b" to "part4(a: Int, b: Int): Int = a - b",
            "n + 5" to "n + 6", "n - 2" to "n - 3",
            "part7(a: Int, b: Int): Int = a + b" to "part7(a: Int, b: Int): Int = a - b")
        var damaged = correct
        for (mask in 1 until (1 shl edits.size)) {
            damaged = correct
            for (i in edits.indices.reversed()) if (mask and (1 shl i) != 0)
                damaged = damaged.replace(edits[i].first, edits[i].second)
            val patch = repair(damaged, request).stageRepair!!
            assertEquals(Integer.bitCount(mask), patch.changes.size)
            assertEquals(correct, patch.fixed)
        }
        val result = wiring.runArchived(folder.root, repair(damaged, request), { true }) {}
        assertNull(result.stop)
        assertEquals(listOf(damaged, correct), calls)
        assertTrue(ForgeArchive.history(folder.root).single().canExport())
        assertTrue(runCatching { repair(damaged.replace("part6(n)", "part6(v4)"), request) }.isFailure)
    }

    @Test fun consecutiveMergesRequireExplicitSources() {
        val shared = nested.replace("исходного числа", "той же суммы")
        assertTrue("3 → 31" in task(shared))
        val third = shared + " Потом к результату добавляет 2, из того же результата вычитает 3 и выбирает меньшее."
        val request = task(third)
        assertTrue("3 → 28" in request)
        assertEquals(10, input(request).stages!!.count)
        val difference = nested.replaceFirst("складывает оба значения", "вычитает второе из первого")
            .replace("к сумме", "к разности")
        assertTrue("3 → 10" in task(difference))
        for (bad in listOf(shared.replaceFirst("складывает оба значения", "выбирает большее"),
            shared.replace("той же суммы", "суммы"), nested.replace("исходного числа", "него"),
            nested + " Потом округли.", goal.dropLast(1) + nested.substring(goal.length - 1).dropLast(1).repeat(16)))
            assertNull(FunctionGraph.parse(bad))
    }

    @Test fun nestedModuleDescribesInputsWithoutAssumingOneSharedSource() {
        val goal = nested.replace("Напиши функцию, которая", "Собери модуль Kotlin, который")
        val module = input(task(goal)).module!!
        assertEquals(7, module.count)
        assertTrue("Каждое слияние вычисляется один раз" in module.code)
        assertTrue("part6(n)" in module.code)
    }

    @Test fun brokenOuterControlWithholdsTheWholeCopy() = runBlocking {
        val request = task(nested)
        val code = input(request).stages!!.code
        val old = code.replace("a + b", "a - b")
        val bad = repair(old, request.replace("-7 → -30", "-7 → -29"))
        val result = wiring.runArchived(folder.root, bad, { true }) {}
        assertEquals(ForgeRun.Stop.SAMPLES, result.stop)
        assertEquals(listOf(old, code), calls)
        assertFalse(ForgeArchive.history(folder.root).any { it.canExport() })
    }

    @Test fun dialogueRepairsBothBranchesAndJoinInOneCopy() = runBlocking<Unit> {
        val chat = ForgeDialogue()
        val correct = input(task()).stages!!.code.replace("\n", "\r\n") + "\r\n"
        val old = correct.replace("n + 3", "n + 4").replace("n - 1", "n - 2").replace("a + b", "a - b")
        assertTrue(StagePlan.looksStaged(old))
        chat.askGoal("Branch.kt", stagedFile = StagePlan.looksStaged(old))
        val approved = repair(old, chat.receive(goal, false)!!.task!!)
        val patch = approved.stageRepair!!
        assertEquals(listOf("part2", "part3", "part4"), patch.changes.map { it.helper })
        assertNull(patch.pairScope)
        assertTrue(patch.masked.isEmpty())
        val result = wiring.runArchived(folder.root, approved, { true }) {}
        assertNull(result.stop)
        assertEquals(listOf(old, correct), calls)
        assertEquals(1, result.controlMatches)
        val entry = ForgeArchive.history(folder.root).single()
        assertTrue(entry.canExport())
        ZipInputStream(entry.exportZip().inputStream()).use { zip ->
            assertEquals("report.json", zip.nextEntry.name)
            val report = JSONObject(zip.readBytes().decodeToString())
            assertEquals(3, report.getInt("forkChanges"))
            assertFalse(report.has("jointRepair") || report.has("chainChanges"))
            assertEquals("final.kt", zip.nextEntry.name)
            assertEquals(correct, zip.readBytes().decodeToString())
        }
        val run = File(entry.dir, "run.json")
        run.writeText(JSONObject(run.readText()).put("forkChanges", 2).toString())
        assertFalse(entry.canExport())
    }

    @Test fun upstreamFaultIsNotChargedToBothConsumersAndMaxCanHideAnError() {
        val correct = input(task()).stages!!.code
        val upstream = repair(correct.replace("n * 2", "n * 3")).stageRepair!!
        assertEquals("part1", upstream.changes.single().helper)
        assertTrue(upstream.masked.isEmpty())
        val maximum = goal.replace("складывает оба значения", "выбирает большее")
        val request = "$maximum Примеры: 3 → 9, 0 → 3. Контроль: -7 → -11"
        val source = input(request).stages!!.code.replace("n - 1", "n - 2")
        val patch = repair(source, request).stageRepair!!
        assertEquals(listOf("part3"), patch.masked)
        assertTrue("скрывает ошибку" in patch.diagnosis())
        assertEquals(input(request).stages!!.code, patch.fixed)
        // На границе Int из-за переполнения выигрывает вторая ветвь.
        val boundary = request.replace("0 → 3", "0 → 3, -1073741824 → 2147483647")
        assertTrue(repair(source, boundary).stageRepair!!.masked.isEmpty())
    }

    @Test fun eachSubsetChangesOnlyTheFaultyNodes() {
        val request = task()
        val correct = input(request).stages!!.code
        val mutations = listOf("n * 2" to "n * 3", "n + 3" to "n + 4", "n - 1" to "n - 2", "a + b" to "a - b")
        for (mask in 0..15) {
            var old = correct
            val wanted = mutableListOf<String>()
            for ((i, edit) in mutations.withIndex()) if (mask and (1 shl i) != 0) {
                old = old.replace(edit.first, edit.second)
                wanted += "part${i + 1}"
            }
            val patch = repair(old, request).stageRepair!!
            assertEquals(wanted, patch.changes.map { it.helper })
            assertEquals(correct, patch.fixed)
            assertNull(patch.pairScope)
        }
    }

    @Test fun reverseDifferenceInCallOrBodyNeedsAnOpenWitness() = runBlocking<Unit> {
        val request = task(goal.replace("складывает оба значения", "вычитает второе из первого"))
        val correct = input(request).stages!!.code.replace("\n", "\r\n") + "\r\n"
        val swapped = correct.replace("part4(v2, v3)", "part4(v3, v2)")
        val body = correct.replace("a - b", "b - a")
        for (old in listOf(swapped, body)) {
            val patch = repair(old, request).stageRepair!!
            assertEquals(correct, patch.fixed)
            assertTrue("порядок вычитания" in patch.diagnosis())
            assertTrue(patch.masked.isEmpty())
        }
        for (bad in listOf(swapped.replace("a - b", "b - a"), swapped.replace("v3, v2", "v2, v2"),
            swapped.replace("v3, v2", "v3, n"), swapped.replace("a - b", "a + b"))) {
            assertThrows(IllegalArgumentException::class.java) { repair(bad, request) }
        }
        val old = swapped.replace("n + 3", "n + 6")
        val result = wiring.runArchived(folder.root, repair(old, request), { true }) {}
        assertNull(result.stop)
        assertEquals(listOf(old, correct), calls)
        assertTrue(ForgeArchive.history(folder.root).single().canExport())
    }

    @Test fun noCorrectionForIndistinguishableOrUnconfirmedSubtraction() = runBlocking {
        val difference = goal.replace("складывает оба значения", "вычитает второе из первого")
        val equal = task(difference.replace("прибавляет 3", "прибавляет 1").replace(
            "из того же результата вычитает 1", "к тому же результату прибавляет 1"))
        val same = input(equal).stages!!.code.replace("a - b", "b - a")
        assertThrows(IllegalArgumentException::class.java) { repair(same, equal) }
        val request = task(difference)
        val old = input(request).stages!!.code.replace("a - b", "b - a")
        val bad = request.replace("-7 → 4", "-7 → -4")
        assertNotEquals(request, bad)
        assertEquals(ForgeRun.Stop.SAMPLES, wiring.runArchived(folder.root, repair(old, bad), { true }) {}.stop)
        assertFalse(ForgeArchive.history(folder.root).any { it.canExport() })
    }

    @Test fun lostAndRepeatedCallsHaveSeparateCheckpoints() = runBlocking<Unit> {
        val correct = input(task()).stages!!.code.replace("\n", "\r\n") + "\r\n"
        val damaged = correct.replace("part1(n)", "n").replace("part2(v1)", "part2(part2(v1))")
        val chat = ForgeDialogue()
        chat.askGoal("Branch.kt", stagedFile = StagePlan.looksStaged(damaged))
        val approved = repair(damaged, chat.receive(goal, false)!!.task!!)
        val patch = approved.stageRepair!!
        assertEquals(listOf("part1", "part2"), patch.changes.map { it.helper })
        assertEquals(StagePlan.Checkpoint(3, 6, 3), patch.changes[0].point)
        // Первое расхождение не переносится вниз. Вторая часть получает эталонные 6.
        assertEquals(StagePlan.Checkpoint(6, 9, 12), patch.changes[1].point)
        assertTrue("Пропущен вызов" in patch.diagnosis() && "Повторный вызов" in patch.diagnosis())
        val result = wiring.runArchived(folder.root, approved, { true }) {}
        assertNull(result.stop)
        assertEquals(listOf(damaged, correct), calls)
        val entry = ForgeArchive.history(folder.root).single()
        assertTrue(entry.canExport())
        File(entry.dir, "draft-1.kt").writeText(damaged.replace("part2(part2(v1))", "part3(v1)"))
        assertFalse(entry.canExport())
    }

    @Test fun traceRejectsOtherRoutesAndUnobservableOmissions() {
        val correct = input(task()).stages!!.code
        for (replacement in listOf("n", "part3(v1)", "part2(part2(part2(v1)))", "v1 + 3", "v1; run()")) {
            assertThrows(IllegalArgumentException::class.java) { repair(correct.replace("part2(v1)", replacement)) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            repair(correct.replace("part2(v1)", "v1").replace("n + 3", "n + 6"))
        }
        val req = goal + " Примеры: 0 → 2, -2147483648 → 2. Контроль: -7 → -26"
        assertThrows(IllegalArgumentException::class.java) { repair(correct.replace("part1(n)", "part1(part1(n))"), req) }
        assertTrue(calls.isEmpty())
    }

    @Test fun controlVetoesMissingStepAndNestedRepairUsesPreviousMerge() = runBlocking {
        val request = task(nested)
        val correct = input(request).stages!!.code
        val old = correct.replace("part5(v4)", "v4")
        val approved = repair(old, request.replace("-7 → -30", "-7 → -29"))
        assertEquals(StagePlan.Checkpoint(14, 19, 14), approved.stageRepair!!.changes.single().point)
        val result = wiring.runArchived(folder.root, approved, { true }) {}
        assertEquals(ForgeRun.Stop.SAMPLES, result.stop)
        assertFalse(ForgeArchive.history(folder.root).any { it.canExport() })
    }

    @Test fun noRepairForRewiringMissingEvidenceOrUnexpectedCode() {
        val correct = input(task()).stages!!.code
        for (invalid in listOf(correct.replace("part3(v1)", "part3(n)"),
            correct.replace("v2, v3", "v3, v2"), correct.replace("a + b", "b - a"),
            correct.replace("n + 3", "n + 3 + 0"), correct + "\nfun extra() = 0")) {
            assertThrows(IllegalArgumentException::class.java) { repair(invalid) }
        }
        assertThrows(IllegalArgumentException::class.java) { repair(correct, task().substringBefore("Контроль:")) }
        assertTrue(calls.isEmpty())
    }

    @Test fun branchRepairWithholdsCopyOnControlFailure() = runBlocking<Unit> {
        val correct = input(task()).stages!!.code
        val old = correct.replace("n + 3", "n + 4").replace("n - 1", "n - 2")
        val request = task().replace("-7 → -26", "-7 → -25")
        val approved = repair(old, request)
        assertEquals(2, approved.stageRepair!!.changes.size)
        assertNull(approved.stageRepair!!.boards)
        assertEquals(ForgeRun.Stop.SAMPLES, wiring.runArchived(folder.root, approved, { true }) {}.stop)
        assertEquals(listOf(old, correct), calls)
        assertFalse(ForgeArchive.history(folder.root).any { it.canExport() })
    }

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
