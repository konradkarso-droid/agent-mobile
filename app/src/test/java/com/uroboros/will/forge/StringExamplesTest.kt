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

class StringExamplesTest {
    @get:Rule val folder = TemporaryFolder()
    private val goal = "В Кузнице напиши функцию Kotlin fold(text: String): String. " +
        "Приведи строку к нижнему регистру и замени ё и ë на кириллическую е."
    private val visible = "$goal\nПримеры: \"\" → \"\", \"Ёж\" → \"еж\", \"Ë\" → \"е\", \"e\" → \"e\""
    private val task = "$visible\nКонтроль: «ТАЙНА Ёë» → «тайна ее»"
    private val head = "fun fold(text: String): String = text"
    private val bad = "$head.lowercase().replace('Ё', 'е').replace('ë', 'е')"
    private val good = bad.replace("'Ё'", "'ё'")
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

    @Test fun quotedRowsKeepEmptyInputsCaseSpacesAndPunctuation() {
        val spec = checkNotNull(input().spec as? StringExamples.Spec)
        assertEquals(4, spec.count)
        assertEquals(1, spec.controlCount)
        assertEquals(visible, spec.prompt)
        assertEquals("", spec.examples.first().input)
        assertEquals(3, spec.check(bad, false)?.matched)
        assertEquals(0, spec.check(bad, true)?.matched)
        assertEquals(4, spec.check(good, false)?.matched)
        assertEquals(1, spec.check(good, true)?.matched)
        val pairs = input("Код Примеры: «,; →» -> \",; →\"; « Ё » => « ё »\n«ё» → «ё».")
        assertEquals(3, pairs.spec?.check("$head.lowercase()", false)?.matched)
        assertEquals(1, input("Код Пример: \"1\" → \"1\"").spec?.check(head, false)?.matched)
    }

    @Test fun invalidInputIsRejectedBeforeGeneration() {
        for (pairs in listOf("«a» → a", "\"a\" → 7", "1 → 2, «a» → «a»", "«a» → «a»,",
            "«a» → «a» Контроль: \"a\" → \"a\"", "«a» → «a» Контроль: 7 → 7",
            "«a» → «a» Контроль: «b» →", "«a» → «a» мусор", "\"a\\n\" → \"a\"",
            "«${"x".repeat(81)}» → «a»", (0..12).joinToString(",") { "«$it» → «a»" })) {
            assertThrows(IllegalArgumentException::class.java) { input("Код Примеры: $pairs") }
        }
    }

    @Test fun wholeExpressionOrNoVerdict() {
        val code = "$head.trim().uppercase().replace(\"Ё\", \"Е\")"
        assertEquals("ЕЖ", StringExamples.parse(code)?.invoke(" ёж "))
        assertEquals("СС", StringExamples.parse("$head.uppercase()")?.invoke("сс"))
        assertEquals("SS", StringExamples.parse("$head.uppercase()")?.invoke("ß"))
        assertEquals("c", StringExamples.parse("$head.replace('a','b').replace('b','c')")?.invoke("a"))
        assertEquals("еж", StringExamples.parse("object TextFold {\n$good\n}")?.invoke("Ёж"))
        for (draft in listOf("$head.lowercase(Locale.ROOT)", "$head.trim() + text", good + "\nfun extra() = 0",
            "$head.replace('a','b',true)", "$head.replace(\"a\",\"bc\")", "$head.replace('a',\"b\")",
            "$head.replace('a','b') // flag", "$head.lowercase().also { println(it) }",
            "$head.replace(\"\",\"a\")", head + ".trim()".repeat(9), "fun fold(s:String) = text.trim()",
            "import java.util.*\n$good", "$head.lowercase();" )) assertNull(draft, StringExamples.parse(draft))
    }

    private var calls = 0
    private suspend fun play(text: String, first: String, second: String, failAt: Int = 0): ForgeRun.ForgeReport {
        var attempts = 0
        calls = 0
        val wiring = ForgeWiring({
            if (++attempts == failAt) CompileResult.CompileFailure("", "e: /tmp/X.kt:1:2 ошибка", 1)
            else CompileResult.Success("")
        }, { system, message ->
            assertFalse("Контроль" in message || "ТАЙНА" in message || "тайна" in message)
            when (++calls) {
                1 -> {
                    assertTrue("String → String" in system)
                    assertEquals(text.substringBefore("\nКонтроль:"), message)
                    first
                }
                2 -> {
                    if (failAt == 1) assertEquals(ForgeRepair.FIX, system)
                    else {
                        assertEquals(ForgeRepair.FIX_STRING, system)
                        assertTrue("вход \"Ёж\", ожидалось \"еж\", получено \"ёж\"" in message)
                    }
                    second
                }
                else -> error("превышение лимита")
            }
        })
        return wiring.runArchived(folder.root, input(text), { true }) {}
    }

    @Test fun repairChecksAllPairsAndReceiptKeepsOnlyCounts() = runBlocking {
        val result = play(task, bad, good)
        assertNull(result.stop)
        assertTrue(result.stringRepair)
        assertEquals(good, result.draft)
        assertEquals(1, calls)
        assertEquals(4, result.exampleMatches)
        assertEquals(1, result.controlMatches)
        assertNull(result.learning)
        assertFalse(File(folder.root, "forge/$id/${LessonBook.FILE}").exists())
        ZipInputStream(ForgeArchive.history(folder.root).single().exportZip().inputStream()).use {
            assertEquals("report.json", it.nextEntry.name)
            val row = JSONObject(it.readBytes().decodeToString())
            assertEquals("CORE", row.getString("finalOrigin"))
            assertEquals("String", row.getString("expressionType"))
            assertEquals(4, row.getInt("expressionMatches"))
            assertEquals(1, row.getInt("controlMatches"))
            assertTrue(row.isNull("behavior"))
            assertFalse("ТАЙНА" in row.toString() || "Ёж" in row.toString())
        }
    }

    @Test fun joinedLettersAreNotTwoReplacementsAndHiddenCasesNeverGuideRepair() = runBlocking {
        val joined = "$head.lowercase().replace(\"ёë\", \"ее\")"
        assertEquals("ёж", StringExamples.parse(joined)?.invoke("Ёж"))
        val fixed = play(task, joined, good)
        assertEquals(1, calls)
        assertEquals(good, fixed.draft)
        assertEquals(2, fixed.attempts)
        assertNull(fixed.stop)
        val conflict = play(task.replace("тайна ее", "тайна ёё"), joined, good)
        assertEquals(1, calls)
        assertEquals(good, conflict.draft)
        assertEquals(0, conflict.controlMatches)
        assertEquals(ForgeRun.Stop.SAMPLES, conflict.stop)
        val ambiguous = "$head.lowercase().replace('Ё','е').lowercase().replace('Ё','е')"
        assertNull(StringExamples.repair(ambiguous, listOf(StringExamples.Case("Ё", "е"))))
    }

    @Test fun noLocalCandidateAllowsOneModelRepair() = runBlocking {
        val result = play(task, "$head.lowercase()", good)
        assertEquals(2, calls)
        assertFalse(result.stringRepair)
        assertNull(result.stop)
        assertEquals(1, result.controlMatches)
        val wrong = play(task, "$head.lowercase()", bad)
        assertEquals(2, calls)
        assertEquals(ForgeRun.Stop.SAMPLES, wrong.stop)
    }

    @Test fun onlyHiddenMismatchUnknownShapeAndSharedBudget() = runBlocking {
        assertEquals(ForgeRun.Stop.SAMPLES, play(task.replace("тайна ее", "тайна ёё"), good, bad).stop)
        assertEquals(1, calls)
        val unknown = play(task, "$head.reversed()", good)
        assertEquals(ForgeRun.Stop.SAMPLES, unknown.stop)
        assertNull(unknown.exampleMatches)
        assertEquals(1, calls)
        val failed = play(task, bad, good, 2)
        assertEquals(ForgeRun.Stop.LIMIT, failed.stop)
        assertNull(failed.controlMatches)
        assertNull(failed.exampleMatches)
        assertEquals(ForgeRun.Stop.SAMPLES, play(task, "$head.missing()", bad, 1).stop)
        assertEquals(2, calls)
        assertNull(play(task, "$head.missing()", good, 1).stop)
    }
}
