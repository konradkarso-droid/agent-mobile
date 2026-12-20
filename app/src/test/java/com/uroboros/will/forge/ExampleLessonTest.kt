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

class ExampleLessonTest {
    @get:Rule val folder = TemporaryFolder()
    private val goal = "В Кузнице напиши функцию Kotlin clampScore от 0 до 100."
    private val visible = "$goal Примеры: -1 → 0, 50 → 50, 100 → 100"
    private val task = "$visible\nКонтроль: 137 → 100"
    private val bad = "fun clampScore(score: Int): Int = score.coerceIn(0, 99)"
    private val good = bad.replace("99", "100")
    private val id = ForgeAdmission.TASK_ORDER
    private val lesson get() = File(folder.root, "forge/$id/int-lesson-v1.json")
    private val root = listOf(File("."), File("..")).first { File(it, "CHECKLIST.md").isFile }
    private fun input(text: String, revision: Char = 'a') = ForgeAdmission.read(id, null, text) {
        when (it) {
            "revision" -> revision.toString().repeat(40)
            "CHECKLIST.md" -> File(root, it).readText()
            "$id.md" -> File(root, "docs/orders/$it").readText()
            "audit.map" -> """"util/TextFold.kt":"L1","""
            else -> error(it)
        }
    }

    private var calls = 0
    private suspend fun play(text: String = task, first: String = bad, repair: String = good,
                             revision: Char = 'a', failAt: Int = 0): ForgeRun.ForgeReport {
        calls = 0
        var attempts = 0
        val wiring = ForgeWiring({
            if (++attempts == failAt) CompileResult.CompileFailure("", "e: /tmp/X.kt:1:2 ошибка", 1)
            else CompileResult.Success("")
        }, { system, message ->
            assertFalse("Контроль" in message || "137" in message || "138" in message)
            calls++
            if (system.startsWith(ForgeRepair.CREATE)) {
                assertEquals(text.substringBefore("\nКонтроль:"), message)
                first
            } else repair
        })
        return wiring.runArchived(folder.root, input(text, revision), { true }) {}
    }

    @Test fun noAmbiguousControl() {
        assertEquals(1, input(task).controlCount)
        val twelve = (1..12).joinToString(",") { "$it→0" }
        for (invalid in listOf("$goal Контроль: 1→2", "$visible Контроль:", "$visible Контроль: 50→50",
            "$task, 137→2", "$task Контроль: 3→0", "$goal Примеры: $twelve Контроль: 13→0")) {
            assertThrows(IllegalArgumentException::class.java) { input(invalid) }
        }
    }

    @Test fun learnsOnceRechecksNewInputsAndWithdrawsOnContradiction() = runBlocking {
        val learned = play()
        assertNull(learned.stop)
        assertEquals(2, calls)
        assertFalse(learned.lessonApplied)
        val saved = lesson.readText()
        assertFalse("clampScore" in saved || "→" in saved)
        val reused = play(task.replace("137", "138"), repair = "error")
        assertTrue(reused.lessonApplied)
        assertEquals(1, calls)
        assertEquals(2, reused.attempts)
        assertEquals(good, reused.draft)
        assertEquals(1, reused.controlMatches)
        assertEquals(3, reused.exampleMatches)
        assertEquals(saved, lesson.readText())
        val receipts = ForgeArchive.history(folder.root).map { archive ->
            ZipInputStream(archive.exportZip().inputStream()).use {
                assertEquals("report.json", it.nextEntry.name)
                JSONObject(it.readBytes().decodeToString())
            }
        }
        val receipt = receipts.single { it.getString("finalOrigin") == "LESSON" }
        assertEquals(1, receipt.getInt("controlMatches"))
        assertTrue(receipt.isNull("behavior"))
        assertFalse("→" in receipt.toString() || receipt.has("task"))
        val clash = play(task.replace("137 → 100", "137 → 99"))
        assertEquals(ForgeRun.Stop.SAMPLES, clash.stop)
        assertEquals(0, clash.controlMatches)
        assertFalse(clash.lessonApplied)
        assertFalse(lesson.exists())
        assertNull(play().stop)
        assertEquals(2, calls)
    }

    @Test fun noTrainingOnHeldOutAnswerOrCompilerDiagnostic() = runBlocking {
        val mismatch = play("$goal Примеры: 50 → 50\nКонтроль: 137 → 100")
        assertEquals(ForgeRun.Stop.SAMPLES, mismatch.stop)
        assertTrue(mismatch.compiled)
        assertEquals(1, calls)
        assertEquals(0, mismatch.controlMatches)
        assertNull(play(first = "fun clampScore(score: Int): Int = missing", failAt = 1).stop)
        assertFalse(lesson.exists())
        assertNull(play(task.replace("137 → 100", "10 → 10")).stop)
        assertFalse(lesson.exists())
        assertNull(play(repair = good.replace("score", "n")).stop)
        assertFalse(lesson.exists())
    }

    @Test fun noTransferAcrossCodeGoalRevisionOrMissingControl() = runBlocking {
        play()
        val saved = lesson.readText()
        for (report in listOf(play(revision = 'b', repair = bad),
            play(first = bad.replace("99", "98"), repair = bad),
            play(text = task.replace("от", "от значения"), repair = bad), play(text = visible))) {
            assertFalse(report.lessonApplied)
        }
        assertEquals(saved, lesson.readText())
        val failed = play(failAt = 2)
        assertTrue(failed.lessonApplied)
        assertFalse(failed.compiled)
        assertNull(failed.controlMatches)
        assertFalse(lesson.exists())
    }

    @Test fun corruptLessonFallsBackToModel() = runBlocking {
        play()
        lesson.writeText("{")
        val result = play()
        assertEquals(2, calls)
        assertFalse(result.lessonApplied)
        assertNull(result.stop)
    }

    @Test fun renameAndSpacingKeepTheCurrentDraftAndSkipOnlyTheRepairRequest() = runBlocking {
        play()
        val saved = lesson.readText()
        assertTrue(lesson.length() in 1L..1024L)
        val variants = listOf(
            "fun clampScore( n2:Int ):Int=n2.coerceIn(0,99)",
            "fun clampScore(score:Int):Int =\n    score.coerceIn(0,99)",
            bad.replace("score", "coerceIn"),
        )
        for (code in variants) {
            val result = play(task.replace("137", "138"), first = code, repair = "error")
            assertEquals(1, calls)
            assertEquals(2, result.attempts)
            assertNull(result.stop)
            assertTrue(result.lessonApplied)
            assertTrue("Совпало выражение" in result.learning.orEmpty())
            assertEquals(1, result.controlMatches)
            assertEquals(code.replace("99", "100"), result.draft)
            assertEquals(saved, lesson.readText())
        }
        val contrary = play(task.replace("137 → 100", "137 → 99"), first = variants.first())
        assertFalse(contrary.lessonApplied)
        assertEquals(ForgeRun.Stop.SAMPLES, contrary.stop)
        assertFalse(lesson.exists())
    }

    @Test fun changedSymbolsOperatorsOrConstantsNeverBorrowTheNumber() = runBlocking {
        play()
        val saved = lesson.readText()
        for (code in listOf(bad.replace("clampScore", "other"), bad.replace("99", "97"),
            bad.replace("0, 99", "1, 99"), bad.replace("score.", "(-score)."),
            bad.replace("score.coerceIn(0, 99)", "minOf(score, 99)"))) {
            val result = play(first = code, repair = code)
            assertFalse(result.lessonApplied)
            assertEquals(2, calls)
            assertEquals(saved, lesson.readText())
        }
        assertNull(IntExamples.pattern(bad + "\nfun extra(x:Int) = x", 0))
        assertNull(IntExamples.pattern("fun f(x:Int) = x / x", 0))
        assertNotEquals(IntExamples.pattern("fun f(x:Int) = x + 1", 1),
            IntExamples.pattern("fun f(y:Int) = y - 1", 1))
    }

    @Test fun oldRecordWorksOnlyForExactMatchAndWrongOrdinalCannotEditAnotherNumber() = runBlocking {
        play()
        val changed = bad.replace("score", "n")
        val row = JSONObject(lesson.readText())
        row.put("ordinal", 0)
        lesson.writeText(row.toString())
        assertFalse(play(first = changed, repair = changed).lessonApplied)
        assertEquals(2, calls)
        for (key in listOf("pattern", "fixedPattern", "ordinal")) row.remove(key)
        lesson.writeText(row.toString())
        assertFalse(play(first = changed, repair = changed).lessonApplied)
        assertTrue(play().lessonApplied)
        assertEquals(1, calls)
    }

    private enum class Memory { EMPTY, EXACT, PATTERN }
    private data class Family(val body: String, val lower: Boolean = false, val expected: (Int) -> Int)
    private data class Trial(
        val code: String, val eligible: Boolean,
        val repair: String = code.replace("98", "100").replace("99", "100"),
    )

    /**
     * Одинаковые черновики для трёх режимов. Исход урока восстанавливается
     * перед каждым сравнением, чтобы вчерашний ответ не подменил выборку.
     * Модель и компилятор подставные. Время только для наблюдения на стенде.
     */
    @Test fun compareRepairRetrievalOnFixedDrafts() = runBlocking {
        val families = listOf(
            Family("(x + 0).coerceIn(0, 99)") { it.coerceIn(0, 100) },
            Family("minOf(x + 0, 99)") { minOf(it, 100) },
            Family("maxOf(x + 0, 99)", lower = true) { maxOf(it, 100) },
            Family("(x + 0) % 99") { it % 100 },
        )
        for (mode in Memory.values()) {
            var requests = 0
            var compiles = 0
            var misses = 0
            var unsafe = 0
            val lookup = mutableListOf<Long>()
            for ((i, family) in families.withIndex()) {
                val name = "rule$i"
                val original = "fun $name(x: Int): Int = ${family.body}"
                val goal = "В Кузнице напиши функцию Kotlin $name."
                fun taskFor(control: Int): String {
                    fun pair(n: Int) = "$n → ${family.expected(n)}"
                    return "$goal Примеры: ${pair(50)}, ${pair(100)}\nКонтроль: ${pair(control)}"
                }
                val lower = family.lower
                lesson.delete()
                val learned = play(taskFor(if (lower) -37 else 137), original, original.replace("99", "100"))
                assertNull(learned.stop)
                val seed = JSONObject(lesson.readText())
                if (mode == Memory.EXACT) {
                    for (key in listOf("pattern", "fixedPattern", "ordinal")) seed.remove(key)
                }
                val next = taskFor(if (lower) -38 else 138)
                val material = input(next)
                val trials = listOf(
                    Trial(original, true),
                    Trial(original.replace(Regex("""\bx\b"""), "n2"), true),
                    Trial(original.replace(": ", ":").replace(" = ", "="), true),
                    Trial(original.replace("99", "98"), false),
                    Trial(original.replace(name, "other$i"), false),
                    Trial(original.replace("+ 0", "- 0"), false),
                    Trial(original.replace("x + 0", "-x + 0"), false, original.replace("99", "100")),
                )
                fun reset() {
                    if (mode == Memory.EMPTY) {
                        if (lesson.exists()) assertTrue(lesson.delete())
                    } else lesson.writeText(seed.toString())
                }
                for (trial in trials) {
                    reset()
                    val probe = checkNotNull(ExampleLesson.open(File(lesson.parentFile, "probe"), material))
                    val start = System.nanoTime()
                    probe.inspect(trial.code)
                    lookup.add(System.nanoTime() - start)
                    reset() // Наблюдение не должно влиять на измеряемый выбор.
                    val target = trial.repair
                    val report = play(next, trial.code, target)
                    assertNull(report.stop)
                    assertEquals(target, report.draft)
                    assertEquals(1, report.controlMatches)
                    requests += calls
                    compiles += report.attempts
                    if (trial.eligible && !report.lessonApplied) misses++
                    if (!trial.eligible && report.lessonApplied) unsafe++
                }
            }
            lookup.sort()
            val middle = lookup.size / 2
            val medianUs = (lookup[middle - 1] + lookup[middle]) / 2000
            println("$mode trials=${lookup.size} requests=$requests compiles=$compiles " +
                "misses=$misses unsafe=$unsafe lookupMedianUs=$medianUs")
            assertEquals(0, unsafe)
            assertEquals(56, compiles)
            val hits = when (mode) { Memory.EMPTY -> 0; Memory.EXACT -> 4; Memory.PATTERN -> 12 }
            assertEquals(12 - hits, misses)
            assertEquals(56 - hits, requests)
        }
    }
}
