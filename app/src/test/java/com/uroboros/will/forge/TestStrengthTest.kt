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

class TestStrengthTest {
    @get:Rule val folder = TemporaryFolder()
    private val revision = "a".repeat(40)

    private fun asset(name: String) = when (name) {
        "revision" -> revision
        "CHECKLIST.md" -> File(root, name).readText()
        "audit.map" -> """"util/TextFold.kt":"L1","""
        else -> File(root, "docs/orders/$name").readText()
    }

    private val root = listOf(File("."), File("..")).first { File(it, "CHECKLIST.md").isFile }
    private fun input(text: String) = ForgeAdmission.read(ForgeAdmission.TASK_ORDER, null, text, null, ::asset)
    private val goal = "Напиши функцию, которая ограничивает число от 20 до 40 и прибавляет 1."
    private val base = "3 → 21, 0 → 21, -1000 → 21, 1000 → 41"
    private fun request(text: String) = ForgeDialogue().receive(text, ChatTaskPlan.forgeBuildRequest(text))!!.task!!
    private fun spec(task: String) = TaskExamples.parse(task) as IntExamples.Spec
    private fun score(task: String) = spec(task).let { TestStrength.score(it.goal, it.examples)!! }

    @Test fun catchesAProgramThatOnlyKnowsTheEndpoints() = runBlocking {
        val task = request(goal)
        val rows = spec(task).examples
        assertEquals(IntExamples.rows(base), rows.take(4))
        assertEquals(listOf(IntExamples.Case(30, 31)), rows.drop(4))
        assertEquals(TestStrength.Score(4, 5), TestStrength.score(goal, rows.take(4)))
        assertEquals(TestStrength.Score(5, 5), score(task))
        assertEquals(listOf(IntExamples.Case(-7, 21)), spec(task).controls)
        fun faulty(x: Int) = if (x < 40) 21 else 41
        assertEquals(4, rows.take(4).count { faulty(it.input) == it.expected })
        assertNotEquals(rows.last().expected, faulty(rows.last().input))
        var compiles = 0
        val run = ForgeWiring({ compiles++; CompileResult.Success("") }, { _, _ -> error("модель") })
        val result = run.runArchived(folder.root, input(task), { true }) {}
        assertNull(result.stop)
        assertEquals(1, compiles)
        assertEquals(5, result.exampleMatches)
        assertEquals(1, result.controlMatches)
        assertTrue(score(task).describe() in result.samples)
        val entry = ForgeArchive.history(folder.root).single()
        assertTrue(entry.canExport())
        assertTrue(score(task).describe() in entry.describe())
        assertTrue(entry.exportZip().isNotEmpty())
    }

    @Test fun requestedExamplesAreImmutableAndHoldoutCannotStrengthenTheirScore() = runBlocking {
        val open = "$goal Примеры: $base."
        val calls = mutableListOf<String>()
        val run = ForgeWiring({ calls += it; CompileResult.Success("") }, { _, _ -> error("модель") })
        for ((control, success) in listOf("30 → 31" to true, "30 → 21" to false, "11 → 21" to true)) {
            val text = "$open Контроль: $control"
            assertEquals(text, request(text))
            assertEquals(TestStrength.Score(4, 5), score(text))
            val dir = folder.newFolder()
            val result = run.runArchived(dir, input(text), { true }) {}
            assertTrue(score(text).describe() in result.samples)
            assertEquals(1, result.attempts)
            assertEquals(if (success) null else ForgeRun.Stop.SAMPLES, result.stop)
            val archive = ForgeArchive.history(dir).single()
            assertEquals(success, archive.canExport())
            assertEquals(success, runCatching { archive.exportZip() }.isSuccess)
        }
        assertEquals(3, calls.size)
        assertEquals(1, calls.distinct().size)
    }

    @Test fun conflictWithOwnersExampleNeedsClarificationBeforeAnyCompilation() {
        val text = "$goal Примеры: 3 → 21, 30 → 22. Контроль: 37 → 38"
        val answer = ForgeDialogue().receive(text, true)!!
        assertNull(answer.task)
        assertTrue("30" in answer.message && "31" in answer.message && "22" in answer.message)
        assertFalse("37" in answer.message || "38" in answer.message)
        assertThrows(IllegalArgumentException::class.java) { input(text) }
    }

    @Test fun outputMaskedByZeroIsReportedAsIndistinguishable() {
        val task = request("Напиши функцию, которая прибавляет 5 и умножает результат на 0.")
        assertEquals(TestStrength.Score(1, 2), score(task))
        assertEquals(2, spec(task).count)
        assertTrue("могут быть равнозначны" in score(task).describe())
    }

    @Test fun worksBackwardsThroughPrefixAndRespectsReservedInputAndBudget() {
        val prefix = "Напиши функцию, которая прибавляет 300, ограничивает результат от 20 до 40 и вычитает 1."
        val task = request(prefix)
        assertTrue(IntExamples.Case(-270, 29) in spec(task).examples)
        val protected = request("Напиши функцию, которая ограничивает число от -8 до -6 и удваивает результат.")
        assertFalse(spec(protected).examples.any { it.input == -7 })
        assertTrue(score(protected).detected < score(protected).total)
        val many = (50..60).joinToString(", ") { "$it → 41" }
        assertTrue(TestStrength.extend(goal, many).isEmpty())
        assertTrue(TestStrength.extend(goal, "3 → 0, 0 → 21").isEmpty())
        assertNull(TestStrength.score("Напиши функцию по примерам", spec(task).examples))
        assertNull(TestStrength.score("удваивает число, если это нужно", spec(task).examples))
        assertNull(TestStrength.score(goal, emptyList()))
        assertTrue(TestStrength.extend(goal, "«А» → «а»").isEmpty())
    }

    @Test fun branchInputsAreSharedAndPredictionsObserveIntOverflow() = runBlocking {
        val text = "Собери модуль Kotlin, который удваивает число, к результату прибавляет 3, " +
            "из того же результата вычитает 1 и выбирает большее."
        val task = request(text)
        val rows = spec(task).examples
        assertTrue(rows.size > 4)
        assertTrue(rows.all { it.expected == maxOf(it.input * 2 + 3, it.input * 2 - 1) })
        assertTrue(rows.any { it.input * 2 - 1 > it.input * 2 + 3 })
        val prepared = input(task)
        assertTrue(prepared.localFirst)
        val wiring = ForgeWiring({ error("Одиночный файл") }, { _, _ -> error("модель") }).apply {
            compileTogether = { _, parts ->
                assertEquals(2, parts.size)
                CompileResult.Success("")
            }
        }
        val result = wiring.runArchived(folder.root, prepared, { true }) {}
        assertNull(result.stop)
        assertEquals(rows.size, result.exampleMatches)
        assertTrue(ForgeArchive.history(folder.root).single().canExport())
    }

    @Test fun failedOpenCaseDoesNotRevealControlEvenInIntermediateReports() = runBlocking {
        val text = "Напиши функцию Kotlin clampScore. Примеры: 1 → 1, 120 → 100. Контроль: 137 → 100"
        val reports = mutableListOf<ForgeRun.ForgeReport>()
        var calls = 0
        val run = ForgeWiring({ CompileResult.Success("") }, { _, message ->
            assertFalse("137" in message)
            if (++calls == 1) "fun clampScore(n: Int) = n.coerceIn(0, 99)"
            else "fun clampScore(n: Int) = n.coerceIn(0, 100)"
        })
        val result = run.runArchived(folder.root, input(text), { true }, reports::add)
        assertNull(result.stop)
        assertEquals(2, calls)
        assertTrue(reports.any { it.attempts == 1 && it.exampleMatches == 1 })
        assertTrue(reports.filter { it.attempts == 1 }.all { it.controlMatches == null })
        assertTrue(result.samples.none { "Попытка 1 · скрытый" in it })
        assertEquals(1, result.controlMatches)
    }

    @Test fun separatesFaultsOnPreviouslyUnseenRanges() {
        var missedBefore = 0
        var missedAfter = 0
        for (low in 20..640 step 20) {
            val high = low + 12
            val task = request("Напиши функцию, которая ограничивает число от $low до $high и прибавляет 1.")
            val rows = spec(task).examples
            assertTrue(rows.all { it.expected == it.input.coerceIn(low, high) + 1 })
            // Здесь неверная функция округляет к ближайшему краю.
            // Это другая ошибка, чем замена всех внутренних значений нижней границей.
            fun wrong(x: Int) = if (x < low + 6) low + 1 else high + 1
            if (rows.take(4).all { wrong(it.input) == it.expected }) missedBefore++
            if (rows.all { wrong(it.input) == it.expected }) missedAfter++
        }
        assertEquals(32, missedBefore)
        assertEquals(0, missedAfter)
    }
}
