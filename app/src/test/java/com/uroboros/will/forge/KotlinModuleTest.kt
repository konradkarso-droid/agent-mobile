package com.uroboros.will.forge

import com.uroboros.will.CompileResult
import com.uroboros.will.tasks.ForgeDialogue
import com.uroboros.will.tasks.ChatTaskPlan
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipInputStream

class KotlinModuleTest {
    @get:Rule val folder = TemporaryFolder()
    private val revision = "a".repeat(40)

    private fun asset(name: String) = when (name) {
        "revision" -> revision
        "CHECKLIST.md" -> File(root, name).readText()
        "audit.map" -> """"util/TextFold.kt":"L1","""
        else -> File(root, "docs/orders/$name").readText()
    }

    private val root = listOf(File("."), File("..")).first { File(it, "CHECKLIST.md").isFile }
    private val goal = "Собери модуль Kotlin, который удваивает число, к результату прибавляет 3, " +
        "из того же результата вычитает 1 и складывает оба значения."

    private fun input(text: String) = ForgeAdmission.read(ForgeAdmission.TASK_ORDER, null, text, null, ::asset)
    private fun task(text: String = goal) = ForgeDialogue().receive(text, true)!!.task!!
    private val two = "Напиши функцию в двух файлах, которая удваивает число и прибавляет 3."
    private val calls = mutableListOf<List<String>>()
    private fun compiler(result: CompileResult = CompileResult.Success("")) =
        ForgeWiring({ error("Одиночная сборка") }, { _, _ -> error("Модель") }).apply {
            compileTogether = { main, parts ->
                calls += listOf(main) + parts
                result
            }
        }

    private fun closed(entry: ForgeArchive) {
        assertFalse(entry.canExport())
        assertTrue(runCatching { entry.exportZip() }.isFailure)
    }

    @Test fun separateByteLimitsForDraftAndCompilation() {
        val maximum = List(15) { "class Part$it" }
        assertTrue(KotlinModule.fitsBundle("x", maximum))
        assertFalse(KotlinModule.fitsBundle("x", maximum + "class Extra"))
        assertFalse(KotlinModule.fitsBundle("я".repeat(3001), maximum))
        assertFalse(KotlinModule.fitsBundle("x", listOf("я".repeat(4097))))
        val parts = List(7) { "я".repeat(4096) } + "x".repeat(2192)
        assertTrue(KotlinModule.fitsBundle("x".repeat(6000), parts))
        assertFalse(KotlinModule.fitsBundle("x".repeat(6000), parts + "y"))
        assertFalse(KotlinModule.fitsBundle("x", listOf(" ")))
    }

    @Test fun widerModuleCompilesTogetherAndEveryPartIsCheckedOnExport() = runBlocking {
        val request = goal.replace("Kotlin,", "Kotlin в пяти файлах,")
        val approved = input(task(request))
        val module = requireNotNull(approved.module)
        assertEquals(5, module.files.size)
        val report = compiler().runArchived(folder.root, approved, { true }) {}
        assertNull(report.stop)
        assertEquals(1, report.attempts)
        assertEquals(1, report.controlMatches)
        assertEquals(module.files.map { it.second }, calls.single())
        val entry = ForgeArchive.history(folder.root).single()
        assertTrue(entry.canExport())
        val archived = mutableMapOf<String, String>()
        ZipInputStream(entry.exportZip().inputStream()).use { zip ->
            while (true) {
                val path = zip.nextEntry?.name ?: break
                if (path.endsWith(".kt")) archived[path.substringAfterLast('/')] = zip.readBytes().decodeToString()
            }
        }
        assertEquals(module.files.toMap(), archived)
        File(entry.dir, "module-3.kt").appendText(" ")
        closed(entry)
    }

    @Test fun sixteenFilesFromConversationInOneAttempt() = runBlocking {
        val first = "Собери модуль Kotlin в 16 файлах, который удваивает число"
        val step = ", прибавляет 1"
        assertNull(KotlinModule.from(first + step.repeat(13)))
        val request = first + step.repeat(14)
        val approved = input(task(request))
        val report = compiler().runArchived(folder.root, approved, { true }) {}
        assertNull(report.stop)
        assertEquals(16, calls.single().size)
        assertEquals(1, report.controlMatches)
        val entry = ForgeArchive.history(folder.root).single()
        assertTrue(entry.canExport())
        assertTrue(File(entry.dir, "module-14.kt").delete())
        closed(entry)
    }

    @Test fun automaticLayoutRetainsPreviousCompactForm() {
        val request = "Собери модуль Kotlin, который удваивает число" + ", прибавляет 1".repeat(20)
        val current = requireNotNull(KotlinModule.from(request))
        val old = requireNotNull(KotlinModule.from(request, compact = true))
        assertTrue(current.files.size > 3)
        assertEquals(3, old.files.size)
        assertEquals(old.code, current.code)
        assertNull(KotlinModule.from(goal.replace("Kotlin,", "Kotlin в 17 файлах,")))
    }

    @Test fun conversationToOneCompilationAndExactZip() = runBlocking {
        assertTrue(ChatTaskPlan.forgeBuildRequest(goal))
        assertTrue(ChatTaskPlan.forgeBuildRequest("$goal Примеры: 3 → 14, 0 → 2. Контроль: -7 → -26"))
        assertEquals(2, input(task(goal.replace("Kotlin,", "Kotlin в двух файлах,"))).module!!.files.size)
        val approved = input(task())
        val module = approved.module!!
        assertEquals(4, module.count)
        assertTrue("Start.kt" in approved.localSteps!!)
        val report = compiler().runArchived(folder.root, approved, { true }) {}
        assertNull(report.stop)
        assertEquals(1, report.attempts)
        assertEquals(4, report.exampleMatches)
        assertEquals(1, report.controlMatches)
        val sources = calls.single()
        assertTrue("Обе ветви получают значение v1" in sources[0])
        assertTrue("переполнении Int" in sources[0])
        assertTrue("val v3 = part3(v1)" in sources[0])
        assertTrue("internal fun part1(" in sources[1])
        assertTrue("internal fun part4(" in sources[2])
        val entry = ForgeArchive.history(folder.root).single()
        assertTrue(entry.canExport())
        assertTrue("файлов 3" in entry.describe())
        ZipInputStream(entry.exportZip().inputStream()).use { zip ->
            assertEquals("report.json", zip.nextEntry.name)
            val receipt = JSONObject(zip.readBytes().decodeToString())
            assertFalse(receipt.has("task"))
            val files = receipt.getJSONArray("module")
            assertEquals(3, files.length())
            for ((i, name) in listOf("Transform.kt", "Start.kt", "Steps.kt").withIndex()) {
                assertEquals(name, files.getJSONObject(i).getString("path"))
                assertEquals(name, zip.nextEntry.name)
                val code = zip.readBytes().decodeToString()
                assertEquals(sources[i], code)
                assertEquals(ForgeIntake.checklistRef(code), files.getJSONObject(i).getString("hash"))
            }
            assertNull(zip.nextEntry)
        }
    }

    @Test fun chainUsesRequestedLayoutAndOrdinaryRequestsStaySingle() = runBlocking {
        val long = "Напиши функцию, которая удваивает число, прибавляет 3, вычитает 1, " +
            "умножает на 3 и прибавляет 4."
        for ((request, size) in listOf(two to 2, "$long Раздели на несколько файлов." to 3)) {
            assertTrue(ChatTaskPlan.forgeBuildRequest(request))
            val approved = input(task(request))
            assertEquals(size, approved.module!!.files.size)
            val result = compiler().runArchived(folder.root, approved, { true }) {}
            assertNull(result.stop)
            assertEquals(size, calls.last().size)
            assertEquals(1, result.controlMatches)
        }
        assertEquals(2, ForgeArchive.history(folder.root).count { it.canExport() })
        assertNull(input(task(long)).module)
        assertFalse(KotlinModule.requested("Напиши функцию, которая вычисляет модуль числа"))
        assertFalse(ChatTaskPlan.forgeBuildRequest("Объясни, как собран модуль Kotlin"))
        assertFalse(ChatTaskPlan.forgeBuildRequest("Не собирай модуль, который удваивает число и прибавляет 3"))
        assertNull(ForgeDialogue().receive("Напиши функцию в двух файлах, которая неизвестна.", true)!!.task)
        assertTrue(runCatching { input("$goal Примеры: 3 → 14, 0 → 2") }.isFailure)
        assertTrue(runCatching { input(task().replace("3 → 14", "3 → 15")) }.isFailure)
    }

    @Test fun missingCompilerDenialOrFailureCannotFallBackToOneFile() = runBlocking {
        val approved = input(task())
        val missing = compiler().apply { compileTogether = null }
        assertEquals(ForgeRun.Stop.COMPILER, missing.runArchived(folder.root, approved, { true }) {}.stop)
        assertEquals(ForgeRun.Stop.COOLING, compiler().runArchived(folder.root, approved, { false }) {}.stop)
        assertTrue(calls.isEmpty())
        val failed = compiler(CompileResult.CompileFailure("", "e: X.dep-1.kt:3:3 syntax error", 1))
            .runArchived(folder.root, approved, { true }) {}
        assertNotNull(failed.stop)
        assertEquals(1, failed.attempts)
        assertEquals(3, calls.single().size)
        val wrong = input(task().replace("-7 → -26", "-7 → -25"))
        val bad = compiler().runArchived(folder.root, wrong, { true }) {}
        assertEquals(ForgeRun.Stop.SAMPLES, bad.stop)
        assertEquals(0, bad.controlMatches)
        assertEquals(calls.first(), calls.last())
        ForgeArchive.history(folder.root).forEach(::closed)
    }

    @Test fun onlyKnownCommentsCanBeRemovedForChecking() {
        val spec = input(task()).spec!!
        val old = KotlinModule.from(goal, explain = false)!!
        val current = KotlinModule.from(goal)!!
        assertTrue(old.code.startsWith(KotlinModule.HEADER + "fun "))
        assertTrue(old.matchesOpen(spec))
        assertTrue(current.matchesOpen(spec))
        assertNull(current.check(old.code, spec, false))
        assertNull(current.check(current.code.replace("v1.", "v2."), spec, false))
        assertEquals(old.dependencies, current.dependencies)
        assertTrue("Порядок действий" in KotlinModule.from(two)!!.code)
    }

    @Test fun missingReorderedOrModifiedPartsAndReceiptsBlockExport() = runBlocking {
        compiler().runArchived(folder.root, input(task()), { true }) {}
        val entry = ForgeArchive.history(folder.root).single()
        fun alter(name: String, edit: (String) -> String?) {
            val file = File(entry.dir, name)
            val saved = file.readText()
            val modified = edit(saved)
            if (modified == null) assertTrue(file.delete()) else file.writeText(modified)
            closed(entry)
            file.writeText(saved)
            assertTrue(entry.canExport())
        }
        alter("module-0.kt") { null }
        alter("module-1.kt") { it.replace("n - 1", "n - 2") }
        alter("module-0.kt") { File(entry.dir, "module-1.kt").readText() }
        alter("final.kt") { it + " " }
        alter("final.kt") { it.replace("значение v1", "значение v2") }
        alter("run.json") { JSONObject(it).apply { remove("module"); remove("stages") }.toString() }
        alter("run.json") { JSONObject(it).put("stages", 2).toString() }
        alter("task.txt") { it.replace("прибавляет 3", "прибавляет 4") }
        alter("run.json") { JSONObject(it).apply {
            getJSONArray("module").getJSONObject(1).put("path", "../Start.kt")
        }.toString() }
        alter("result-1.json") { JSONObject(it).put("moduleHash", "bad").toString() }
        alter("report.json") { JSONObject(it).put("controlMatches", 0).toString() }
        File(entry.dir, "module-2.kt").writeText("extra")
        closed(entry)
    }

    private fun large(n: Int = 17) =
        "Собери модуль Kotlin в $n файлах, который удваивает число" + ", прибавляет 1".repeat(n - 2)

    @Test fun estimateAtApprovalThenAfterEachVerifiedGroup() = runBlocking {
        val approved = input(task(large(44)))
        var now = 0L
        var history = "[]"
        val proof = "a".repeat(64) + ":" + "b".repeat(64)
        val wiring = compiler().apply {
            newPace = { kind -> ForgePace(kind, { "m" }, { now }, { 70 }, 30,
                { history }, { history = it }) }
            compileStage = { slot, _, _ ->
                now += 2000
                CompileResult.Success(if (slot == 0) "LINKED" else "BUILT $proof")
            }
        }
        repeat(3) { wiring.runArchived(folder.root, approved, { true }) {} }
        val plan = requireNotNull(wiring.estimate(approved))
        assertEquals(8000L, plan.millis)
        now += 60000
        val reports = mutableListOf<String>()
        val result = wiring.runArchived(folder.root, approved.withEstimate(plan), { true }) {
            it.pace?.let(reports::add)
        }
        for (seconds in listOf(6, 4, 2)) assertTrue(reports.toString(),
            reports.any { it.contains("Осталось примерно $seconds с") })
        assertTrue(result.pace.orEmpty().contains("ошибка 0 с"))
        assertTrue(result.compiled)
    }

    @Test fun allGroupsMustFeedOneFinalEntry() = runBlocking {
        val approved = input(task(large(44)))
        val module = requireNotNull(approved.module)
        assertEquals(44, module.files.size)
        assertEquals(listOf(15, 15, 13), module.groups.map { it.size })
        assertEquals(module.dependencies, module.groups.flatten())
        assertNull(KotlinModule.from(large(45)))
        val order = mutableListOf<Int>()
        val proof = "a".repeat(64) + ":" + "b".repeat(64)
        val wiring = compiler().apply {
            compileStage = { slot, files, deps ->
                order += slot
                if (slot == 0) {
                    assertEquals(listOf(module.code), files)
                    assertEquals(List(3) { proof }, deps)
                    CompileResult.Success("LINKED")
                } else {
                    assertEquals(module.groups[slot - 1], files)
                    assertTrue(deps.isEmpty())
                    CompileResult.Success(if (slot == 1) "REUSED $proof" else "BUILT $proof")
                }
            }
        }
        val result = wiring.runArchived(folder.root, approved, { true }) {}
        assertNull(result.stop)
        assertEquals(1, result.controlMatches)
        assertEquals(listOf(1, 2, 3, 0), order)
        assertTrue(calls.isEmpty())
        assertTrue(result.samples.any { "повторно" in it })
        val entry = ForgeArchive.history(folder.root).single()
        assertTrue(entry.canExport())
        assertTrue(File(entry.dir, "module-42.kt").delete())
        closed(entry)
    }

    @Test fun stagesStopOnCoolingBadReceiptsOrFailedLink() = runBlocking {
        val approved = input(task(large()))
        val proof = "a".repeat(64) + ":" + "b".repeat(64)
        for (scenario in listOf("нет", "пауза", "отказ", "повреждение", "нет входа")) {
            val order = mutableListOf<Int>()
            val wiring = compiler()
            if (scenario != "нет") wiring.compileStage = { slot, _, _ ->
                order += slot
                when {
                    scenario == "отказ" && slot == 2 -> CompileResult.Unavailable("Termux")
                    scenario == "повреждение" -> CompileResult.Success("REUSED ?")
                    slot == 0 -> CompileResult.Success("")
                    else -> CompileResult.Success("BUILT $proof")
                }
            }
            val result = wiring.runArchived(folder.root, approved, { scenario != "пауза" || order.isEmpty() }) {}
            assertNotNull(result.stop)
            assertFalse(result.compiled)
            assertEquals(when (scenario) {
                "нет" -> emptyList()
                "пауза", "повреждение" -> listOf(1)
                "отказ" -> listOf(1, 2)
                else -> listOf(1, 2, 0)
            }, order)
        }
        assertTrue(calls.isEmpty())
        ForgeArchive.history(folder.root).forEach { closed(it) }
    }
}
