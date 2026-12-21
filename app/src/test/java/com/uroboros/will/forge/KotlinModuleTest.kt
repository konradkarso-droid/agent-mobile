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
}
