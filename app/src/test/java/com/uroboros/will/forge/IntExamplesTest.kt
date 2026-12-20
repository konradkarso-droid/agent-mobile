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

class IntExamplesTest {
    @get:Rule val folder = TemporaryFolder()
    private val task = "В Кузнице напиши функцию clampScore от 0 до 100. Примеры: −1 → 0, 0 → 0, 50 → 50, 100 → 100, 101 → 100"
    private val cases = checkNotNull(IntExamples.parse(task))
    private val head = "fun clampScore(score: Int): Int = "
    private val wrong = head + "score.coerceIn(0, 99)"
    private val correct = head + "score.coerceIn(0, 100)"
    private val id = ForgeAdmission.TASK_ORDER
    private val root = listOf(File("."), File("..")).first { File(it, "CHECKLIST.md").isFile }
    private fun input(text: String = task) = ForgeAdmission.read(id, null, text) {
        when (it) {
            "revision" -> "a".repeat(40)
            "CHECKLIST.md" -> File(root, it).readText()
            "$id.md" -> File(root, "docs/orders/$it").readText()
            "audit.map" -> """"util/TextFold.kt":"L1","""
            else -> error(it)
        }
    }

    @Test fun neverDropAMalformedCase() {
        assertEquals(5, input().exampleCount)
        assertEquals(0, input("Сделай функцию").exampleCount)
        assertEquals(2, input("Код\nПримеры: 1 -> 2;\n-3 => -6.").exampleCount)
        assertEquals(1, input("Код Пример: -2147483648 → 2147483647").exampleCount)
        for (invalid in listOf("", "1→0, 1→2", "1→0, 1→0", "1→2, …", "1→2,", "A→2", "1→2147483648",
            "1→2\nПримеры: 4→5", (1..13).joinToString(",") { "$it→0" })) {
            assertThrows(IllegalArgumentException::class.java) { input("Код Примеры: $invalid") }
        }
    }

    @Test fun bothFalconFormsAndFirstCounterexample() {
        for (draft in listOf(correct, head + "kotlin.math.min(kotlin.math.max(score, 0), 100)",
            head + "minOf(100, maxOf(0,score))", head + "score.coerceAtLeast(0).coerceAtMost(100)",
            "fun clampScore(n: Int): Int {\n return n.coerceIn(0, 100)\n}")) {
            assertEquals(5, IntExamples.check(draft, cases)?.matched)
        }
        val mismatch = checkNotNull(IntExamples.check(wrong, cases))
        assertEquals(3, mismatch.matched)
        assertEquals(IntExamples.Failure(IntExamples.Case(100, 100), 99), mismatch.failures.first())
    }

    @Test fun arithmeticUsesJvmIntAndPrecedence() {
        val values = listOf(Int.MIN_VALUE, -49, -1, 0, 1, 18, Int.MAX_VALUE)
        val pairs = values.map { IntExamples.Case(it, -(it + 1) * 2 + it % 7 - it / 3) }
        val result = IntExamples.check("fun f(n:Int) = -(n+1)*2 + n % 7 - n / 3", pairs)
        assertEquals(pairs.size, result?.matched)
    }

    @Test fun noPartialOrUnboundedInterpretation() {
        for (code in listOf(correct + "\nfun extra() = 0", "import kotlin.math.*\n$correct",
            "fun f(n:Int):Int { return n\n + 1 }", "fun f(n:Int):Int { return n; println(n) }",
            head + "score / score", head + "score.coerceIn(2, 1)", head + "other(score)",
            head + "score + 2147483648", head + "score.toLong()", head + "score // fake",
            head + "(".repeat(40) + "score" + ")".repeat(40), head + "score" + "+1".repeat(100))) {
            assertNull(code, IntExamples.check(code, cases))
        }
    }

    @Test fun oneRepairAfterSuccessfulCompilationChecksAllExamplesAgain() = runBlocking {
        var calls = 0
        val wiring = ForgeWiring({ CompileResult.Success("") }, { system, message ->
            when (++calls) {
                1 -> {
                    assertTrue("Int" in system)
                    assertEquals(task, message)
                    wrong
                }
                2 -> {
                    assertEquals(ForgeRepair.FIX_EXAMPLE, system)
                    assertTrue(wrong in message && task in message)
                    assertTrue("вход 100, ожидалось 100, получено 99" in message)
                    correct
                }
                else -> error("third call")
            }
        })
        val result = wiring.runArchived(folder.root, input(), { true }) {}
        assertNull(result.stop)
        assertEquals(2, result.attempts)
        assertEquals(5, result.exampleMatches)
        assertTrue(result.samples.any { "3/5" in it })
        val archive = ForgeArchive.history(folder.root).single()
        assertTrue("5/5" in archive.describe())
        ZipInputStream(archive.exportZip().inputStream()).use {
            assertEquals("report.json", it.nextEntry.name)
            val receipt = JSONObject(it.readBytes().decodeToString())
            assertEquals(5, receipt.getInt("expressionMatches"))
            assertEquals(5, receipt.getInt("expressionCases"))
            assertTrue(receipt.isNull("behavior"))
            assertFalse(receipt.toString().contains("→"))
        }
    }

    private suspend fun runTwo(first: String, second: String, failAt: Int = 0): ForgeRun.ForgeReport {
        var calls = 0
        var attempts = 0
        val wiring = ForgeWiring({
            if (++attempts == failAt) CompileResult.CompileFailure("", "e: /tmp/X.kt:1:2 ошибка", 1)
            else CompileResult.Success("")
        }, { _, _ -> when (++calls) { 1 -> first; 2 -> second; else -> error("third call") } })
        return wiring.runArchived(folder.root, input(), { true }) {}
    }

    @Test fun oneBudgetAcrossCompilerAndExamplesAndNoStaleResult() = runBlocking {
        val afterError = runTwo(head + "missing", wrong, 1)
        assertEquals(ForgeRun.Stop.SAMPLES, afterError.stop)
        assertEquals(3, afterError.exampleMatches)
        assertTrue(afterError.compiled)
        val stillWrong = runTwo(wrong, head + "score")
        assertEquals(ForgeRun.Stop.SAMPLES, stillWrong.stop)
        assertEquals(2, stillWrong.attempts)
        val broken = runTwo(wrong, head + "missing", 2)
        assertEquals(ForgeRun.Stop.LIMIT, broken.stop)
        assertNull(broken.exampleMatches)
        val unknown = runTwo(head + "other(score)", correct)
        assertEquals(ForgeRun.Stop.SAMPLES, unknown.stop)
        assertNull(unknown.exampleMatches)
        assertEquals(1, unknown.attempts)
        assertEquals(1, runTwo(correct, wrong).attempts)
    }
}
