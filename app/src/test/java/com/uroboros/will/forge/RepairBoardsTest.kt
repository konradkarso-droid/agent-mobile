package com.uroboros.will.forge

import com.uroboros.will.CompileResult
import com.uroboros.will.forge.RepairBoards.Mode
import com.uroboros.will.forge.RepairBoards.Stop
import com.uroboros.will.forge.StringExamples.Case
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipInputStream

class RepairBoardsTest {
    @get:Rule val folder = TemporaryFolder()
    private val head = "fun fold(text: String): String = text.lowercase()"
    private val code = "$head.replace('Ё','е').replace('Ë','е')"
    private val fixed = "$head.replace('ё','е').replace('ë','е')"
    private val task = "Замени ё и ë на е после понижения регистра. Примеры: «» → «», «Ёж» → «еж», «Ë» → «е»"
    private val goal = "$task\nКонтроль: «ТАЙНА Ёë» → «тайна ее»"
    private val root = listOf(File("."), File("..")).first { File(it, "CHECKLIST.md").isFile }
    private val both = listOf(Case("", ""), Case("Ёж", "еж"), Case("Ë", "е"))

    @Test fun oneWinnerStopsBothAndOnlyQuestionsMove() {
        val single = RepairBoards.trial(code, both.take(2), 1)!!
        assertEquals(Stop.MATCH, single.stop)
        assertEquals(1, single.moves.size)
        assertEquals(2, single.spent)
        assertEquals(code.replace("'Ё'", "'ё'"), single.draft)
        val pair = RepairBoards.trial(code, both, 1)!!
        assertEquals(listOf(1, 3), pair.moves.map { it.mask })
        assertEquals(listOf("А", "Б"), pair.moves.map { it.board })
        assertEquals(2, pair.moves.first().failed)
        assertEquals(2, pair.moves.last().first)
        assertEquals(3, pair.moves.last().spent)
        assertEquals(fixed, pair.draft)
        val reverse = RepairBoards.trial(code, both.reversed(), 0)!!
        assertEquals(listOf("А", "Б", "А"), reverse.moves.map { it.board })
        assertEquals(listOf(0, 0, 1), reverse.moves.map { it.first })
        assertEquals(fixed, reverse.draft)
        assertEquals(3, reverse.moves.last().spent)
    }

    @Test fun noPartialVictoryAndNoUnrelatedChanges() {
        for (limit in 0..9) {
            val trial = RepairBoards.trial(code, both, 1, budget = limit)!!
            assertTrue(trial.spent <= limit)
            if (limit < 6) {
                assertEquals(Stop.BUDGET, trial.stop)
                assertNull(trial.draft)
            } else assertEquals(fixed, trial.draft)
        }
        val impossible = RepairBoards.trial(code, both + Case("Q", "Z"), 1)!!
        assertEquals(Stop.EXHAUSTED, impossible.stop)
        assertNull(impossible.draft)
        for (s in listOf(code.replace('Ë', 'Ё'), code.replace('Ё', 'İ'), code.replace('е', 'ё'),
            code.replace("'Ë','е'", "'Ë','b'"), code + ".trim()", head, fixed))
            assertNull(RepairBoards.trial(s, both, 1))
        val index = (TaskExamples.parse(goal) as StringExamples.Spec).check(code, true)!!
        assertNull(index.firstIndex)
    }

    private fun input(selected: String?, text: String): ForgeAdmission.Input {
        val id = if (selected == null) ForgeAdmission.TASK_ORDER else ForgeAdmission.REPAIR_ORDER
        return ForgeAdmission.read(id, selected, text) {
            when (it) {
                "revision" -> "a".repeat(40)
                "audit.map" -> """"util/TextFold.kt":"L1","""
                "CHECKLIST.md" -> File(root, it).readText()
                "$id.md" -> File(root, "docs/orders/$it").readText()
                else -> error(it)
            }
        }
    }

    @Test fun bothEntryPointsCompileAndExportWithIndependentControl() = runBlocking {
        for (selected in listOf(null, "// файл\r\n$code\r\n")) {
            val dir = folder.newFolder()
            val drafts = mutableListOf<String>()
            var calls = 0
            val wiring = ForgeWiring({ drafts.add(it); CompileResult.Success("") }, { system, message ->
                assertFalse("ТАЙНА" in message)
                assertTrue(system.startsWith(ForgeRepair.CREATE))
                calls++
                code
            })
            val result = wiring.runArchived(dir, input(selected, goal), { true }) {}
            assertNull(result.stop)
            assertTrue(result.stringRepair)
            assertEquals(6, result.repairChecks)
            assertEquals(1, result.handoffs)
            assertEquals(3, result.exampleMatches)
            assertEquals(1, result.controlMatches)
            assertTrue("Скрытый контроль · прогноз да, факт да · совпало" in requireNotNull(result.mirror))
            assertEquals(if (selected == null) 1 else 0, calls)
            assertEquals(listOf(selected ?: code, selected?.replace(code, fixed) ?: fixed), drafts)
            val entry = ForgeArchive.history(dir).single()
            assertTrue(entry.canExport())
            ZipInputStream(entry.exportZip().inputStream()).use {
                assertEquals("report.json", it.nextEntry.name)
                val row = JSONObject(it.readBytes().decodeToString())
                assertEquals("CORE", row.getString("finalOrigin"))
                assertEquals(6, row.getInt("repairChecks"))
                assertEquals(1, row.getInt("handoffs"))
                assertFalse(row.toString().contains("ТАЙНА"))
            }
        }
    }

    @Test fun hiddenFailureAndCompilerRefusalCannotBuyAnotherTurn() = runBlocking {
        for (compileFailure in listOf(false, true)) {
            var n = 0
            val wiring = ForgeWiring({
                if (++n == 2 && compileFailure) CompileResult.CompileFailure("", "e: X.kt:1:6 ошибка", 1)
                else CompileResult.Success("")
            }, { _, _ -> error("лишний запрос") })
            val result = wiring.runArchived(folder.newFolder(), input(code, goal.replace("тайна ее", "тайна ёё")), { true }) {}
            assertEquals(fixed, result.draft)
            assertEquals(6, result.repairChecks)
            assertEquals(2, n)
            assertEquals(if (compileFailure) ForgeRun.Stop.LIMIT else ForgeRun.Stop.SAMPLES, result.stop)
        }
    }

    @Test fun compareAtEqualBudget() {
        // Все перестановки пяти входов. В каждом опыте три варианта ремонта
        // и предел 15 проверок. Контракт вычислен отдельно от разбора функции.
        fun orders(xs: List<String>): List<List<String>> =
            if (xs.isEmpty()) listOf(emptyList()) else xs.flatMap { x -> orders(xs - x).map { listOf(x) + it } }
        val sums = IntArray(Mode.entries.size)
        var trials = 0
        val relativeToOpen = IntArray(3)
        for (mask in 1..3) for (order in orders(listOf("", "e", "Ёж", "Ë", "ёжË"))) {
            val cases = order.map {
                var out = it.lowercase()
                if (mask and 1 != 0) out = out.replace('ё', 'е')
                if (mask and 2 != 0) out = out.replace('ë', 'е')
                Case(it, out)
            }
            val first = cases.indexOfFirst { it.input.lowercase() != it.expected }
            var open = 0
            for (mode in Mode.entries) {
                val r = RepairBoards.trial(code, cases, first, mode, budget = 15)!!
                assertEquals(Stop.MATCH, r.stop)
                assertEquals(mask, r.moves.last().mask)
                assertEquals(cases.size, r.moves.last().spent)
                assertTrue(r.spent <= 15)
                sums[mode.ordinal] += r.spent
                if (mode == Mode.OPEN) open = r.spent
                if (mode == Mode.RELAY) relativeToOpen[r.spent.compareTo(open) + 1]++
            }
            trials++
        }
        assertEquals(360, trials)
        println("String repair trials=$trials " + Mode.entries.joinToString { "$it=${sums[it.ordinal]}" })
        println("RELAY vs OPEN cheaper/equal/costlier " + relativeToOpen.joinToString())
        assertTrue(sums[Mode.RELAY.ordinal] < sums[Mode.OPEN.ordinal])
        assertTrue(sums[Mode.OPEN.ordinal] < sums[Mode.SOLO.ordinal])
    }
}
