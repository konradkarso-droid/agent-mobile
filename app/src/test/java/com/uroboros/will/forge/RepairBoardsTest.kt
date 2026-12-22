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

    @Test fun chainsMatchIndependentReplayOnOneHundredThousandInputs() {
        val rng = java.util.Random(421)
        var variants = 0
        var evaluations = 0
        var full = 0
        repeat(10_000) {
            val n = 3 + rng.nextInt(9)
            val chosen = (0 until n).filter { it < 3 || rng.nextBoolean() }
            val planned = List<(Int) -> Int>(n) {
                val k = rng.nextInt(21) - 10
                val op: (Int) -> Int = when (rng.nextInt(3)) {
                    0 -> { x -> x * k }
                    1 -> { x -> x + k }
                    else -> { x -> x.coerceIn(k, k + 10) }
                }
                op
            }
            val original = planned.mapIndexed { i, op ->
                val delta = rng.nextInt(19) + 1
                if (i in chosen) { x: Int -> op(x) + delta } else op
            }
            val rows = List(10) {
                val x = rng.nextInt()
                x to planned.fold(x) { v, op -> op(v) }
            }
            val result = RepairBoards.chain(rows, original, planned, chosen, chosen.map { 0 }, true)
            evaluations += result.evaluations
            for ((i, step) in chosen.withIndex()) for (omit in listOf(false, true)) {
                variants++
                val reported = if (omit) result.omissions[i] else result.singles[i]
                val failed = rows.indices.filter { r ->
                    var value = rows[r].first
                    for (j in planned.indices) {
                        value = if ((j == step) xor omit) planned[j](value) else original[j](value)
                        full++
                    }
                    value != rows[r].second
                }
                if (reported == null) assertTrue(failed.isEmpty()) else assertTrue(reported - 1 in failed)
            }
        }
        println("Chains rows=100000 variants=$variants full=$full cached=$evaluations")
        assertTrue(evaluations < full)
    }

    @Test fun threeInferredStepsMustDefeatEveryShorterCombination() {
        val planned = List<(Int) -> Int>(3) { { n -> n + 1 } }
        fun check(vararg offsets: Int) = RepairBoards.chain(listOf(0 to 3),
            offsets.map { k -> { n: Int -> n + k } }, planned, listOf(0, 1, 2), listOf(0, 0, 0), false)
        val result = check(0, 0, 0)
        assertEquals(List(3) { 1 }, result.singles)
        assertEquals(List(3) { 1 }, result.omissions)
        assertTrue(result.review.pending.isEmpty())
        assertThrows(IllegalArgumentException::class.java) { check(0, 2, 0) }
        assertThrows(IllegalArgumentException::class.java) { check(1, 0, 0) }
        assertThrows(IllegalArgumentException::class.java) { check(0, 0, 3) }
    }

    @Test fun boardWithoutEvidenceCannotSilentlyRemoveADisputedAlternative() {
        val plan = listOf("первая", "вторая", "обе")
        val a = mapOf("первая" to 2, "вторая" to null, "обе" to 3)
        val b = mapOf("вторая" to 1, "первая" to null)
        val next = RepairBoards.review(plan, a, b)
        assertEquals(listOf("обе"), next.pending)
        assertEquals(DebateOutcome.STEP_REMOVED, next.outcome)
        val retry = RepairBoards.review(next.pending, a, b)
        assertEquals(DebateOutcome.NO_PROGRESS, retry.outcome)
        assertTrue(retry.stalled)
        val empty = RepairBoards.review(emptyList(), emptyMap(), emptyMap())
        assertEquals(DebateOutcome.BOTH_EMPTY, empty.outcome)
        assertTrue(empty.stalled)
    }

    @Test fun reconsiderThePremiseBeforeSpendingTheRestOfTheBudget() {
        val impossible = listOf(Case("Ёж", "еж"), Case("Q", "Z"))
        val trial = RepairBoards.trial(code, impossible, 0, budget = 2)!!
        assertEquals(Stop.EXHAUSTED, trial.stop)
        assertEquals(2, trial.spent)
        assertNull(trial.draft)
        assertTrue("Чеклист 3 → 0" in trial.describe())
        // Цель требует оставить первую букву. Совместная правка исключена,
        // хотя вторую ещё можно попробовать отдельно.
        val other = RepairBoards.trial(code, listOf(Case("ЁË", "ёе")), 0)!!
        assertEquals(listOf(1, 2), other.moves.map { it.mask })
        assertTrue("Чеклист 3 → 1" in other.describe())
        assertEquals(Stop.MATCH, other.stop)
        val partial = RepairBoards.trial(code, both, 1, budget = 4)!!
        assertEquals(Stop.BUDGET, partial.stop)
        assertEquals(4, partial.spent)
        assertTrue("Чеклист 3 → 1" in partial.describe())
        assertNull(partial.draft)
    }

    @Test fun reverseCheckPreservesEverySolutionOfTheFullSearch() {
        // Все пары открытых примеров, включая противоречия и изменение длины.
        val rows = listOf("", "Ё", "Ë", "е", "ЁË", "É", "İ").flatMap { x ->
            listOf("", "ё", "ë", "е", "ёе", "еë", "ее", "?", "i\u0307").map { Case(x, it) }
        }
        var tasks = 0
        var full = 0
        var relay = 0
        for (x in rows) for (y in rows) {
            val cases = listOf(x, y)
            val first = cases.indexOfFirst { it.input.lowercase() != it.expected }
            if (first < 0) continue
            val baseline = RepairBoards.trial(code, cases, first, Mode.OPEN)!!
            val actual = RepairBoards.trial(code, cases, first)!!
            assertEquals(baseline.draft, actual.draft)
            assertEquals(baseline.stop, actual.stop)
            assertTrue(actual.spent <= baseline.spent)
            assertEquals(actual.moves.size, actual.moves.distinctBy { it.mask }.size)
            full += baseline.spent
            relay += actual.spent
            tasks++
        }
        assertTrue(relay < full)
        println("Open pairs=$tasks checks full=$full relay=$relay")
    }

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
            assertTrue(result.samples.any { "Чеклист 3 → 1" in it && "одной правки мало" in it })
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

    @Test fun linkedBoardsPassTheFailedExampleButVerifyTheOtherEditIndependently() {
        val calls = mutableListOf<Int>()
        val original = listOf<(Int) -> Int?>({ it + 3 }, { it + 1 })
        val planned = listOf<(Int) -> Int>({ it }, { calls += it; it * 2 })
        // А даёт правильный ответ на первом входе. Б должна начать со второго.
        val trial = RepairBoards.linked(listOf(1 to 2, 2 to 4), original, planned, 0, 1, false)
        assertEquals(2, trial.firstFailed)
        assertEquals(2, trial.secondFailed)
        assertEquals(listOf(5), calls)
        // Для замены первой части нет вычислимого контрпримера.
        val undefined = listOf<(Int) -> Int?>({ it + 1 }, { if (it == 2) null else it })
        val target = listOf<(Int) -> Int>({ 2 }, { 10 })
        assertThrows(IllegalArgumentException::class.java) {
            RepairBoards.linked(listOf(3 to 10, 4 to 10), undefined, target, 0, 1, false)
        }
        assertThrows(IllegalArgumentException::class.java) {
            RepairBoards.linked(listOf(1 to 10, 3 to 10), undefined, target, 0, 1, true)
        }
    }

    @Test fun linkedBoardsMatchExhaustiveSingleEditsAndCompensation() {
        val ops = listOf<(Int) -> Int>({ it + 1 }, { it - 1 }, { it * 2 }, { it * 0 }, { it.coerceIn(0, 10) })
        val inputs = listOf(Int.MAX_VALUE, -2, 0, 3, 10)
        var trials = 0
        var standard = 0
        var shared = 0
        var cheaper = 0
        var accepted = 0
        var witnessed = 0
        var fullWitnessed = 0
        var sharedWitnessed = 0
        for (size in listOf(2, 3, 6, 11)) for (first in 0 until size) for (second in first + 1 until size) {
            for (shift in ops.indices) for (a in ops.indices) for (b in ops.indices) {
                val plan = List(size) { ops[(it + shift) % ops.size] }
                if (ops[a] === plan[first] || ops[b] === plan[second]) continue
                val old = plan.toMutableList().apply { set(first, ops[a]); set(second, ops[b]) }
                val rows = inputs.map { x -> x to plan.fold(x) { n, op -> op(n) } }
                fun failures(replace: Int) = rows.indices.filter { i ->
                    var value = rows[i].first
                    for (step in old.indices) {
                        val op = if (step == replace) plan[step] else old[step]
                        value = op(value)
                    }
                    value != rows[i].second
                }
                val before = failures(-1)
                val left = failures(first)
                val right = failures(second)
                val compensation = left.firstOrNull { it in right && it !in before }?.plus(1)
                val trial = RepairBoards.linked(rows, old, plan, first, second, true)
                assertEquals(compensation, trial.compensated)
                assertEquals(left.isEmpty(), trial.firstFailed == null)
                assertEquals(right.isEmpty(), trial.secondFailed == null)
                assertEquals(listOf(left, right).count { it.isEmpty() }, trial.review.pending.size)
                trial.firstFailed?.let { assertTrue(it - 1 in left) }
                trial.secondFailed?.let { assertTrue(it - 1 in right) }
                val inferred = runCatching { RepairBoards.linked(rows, old, plan, first, second, false) }
                val allowed = before.isNotEmpty() && left.isNotEmpty() && right.isNotEmpty()
                if (allowed) {
                    assertEquals(trial, inferred.getOrThrow())
                    accepted++
                } else assertTrue(inferred.exceptionOrNull() is IllegalArgumentException)
                val full = 3 * rows.size * size
                // Даже заведомо неточный совет о двух разных входах
                // не должен менять решение, в том числе о компенсации.
                val hint = 0 to rows.lastIndex
                val warm = RepairBoards.linked(rows, old, plan, first, second, true, hint, true)
                assertEquals(compensation, warm.compensated)
                assertEquals(left.isEmpty(), warm.firstFailed == null)
                assertEquals(right.isEmpty(), warm.secondFailed == null)
                warm.firstFailed?.let { assertTrue(it - 1 in left) }
                warm.secondFailed?.let { assertTrue(it - 1 in right) }
                assertTrue(warm.evaluations <= full)
                val hinted = runCatching { RepairBoards.linked(rows, old, plan, first, second, false, hint, true) }
                if (allowed) assertEquals(warm, hinted.getOrThrow())
                else assertTrue(hinted.exceptionOrNull() is IllegalArgumentException)
                assertTrue(trial.evaluations <= full)
                if (trial.evaluations < full) cheaper++
                trials++
                standard += full
                shared += trial.evaluations
                // Как в StagePlan, для каждой изменённой функции отдельно
                // нужен открытый вход с ошибкой на плановой границе.
                fun visible(step: Int) = inputs.any { x ->
                    val n = plan.take(step).fold(x) { v, op -> op(v) }
                    old[step](n) != plan[step](n)
                }
                if (visible(first) && visible(second)) {
                    witnessed++
                    fullWitnessed += full
                    sharedWitnessed += trial.evaluations
                }
            }
        }
        assertTrue(accepted in 1 until trials)
        assertTrue(shared < standard)
        assertTrue(witnessed in 1 until trials && sharedWitnessed < fullWitnessed)
        println("Both changes visible=$witnessed steps=$fullWitnessed shared=$sharedWitnessed")
        println("Linked trials=$trials inferred=$accepted steps=$standard shared=$shared cheaper=$cheaper")
    }

    /** Измеряем только проверку одиночных замен. Наличие успешного ремонта в истории
     * предполагаем. Стоимость архива и компиляции сюда не входит. */
    @Test fun previousRefutationsOnNewInputs() {
        val ops = listOf<(Int) -> Int>({ it + 1 }, { it - 1 }, { it * 2 }, { it * 0 },
            { it.coerceIn(0, 10) }, { it.coerceIn(4, 20) }, { it.coerceIn(-7, 1) }, { it.coerceIn(0, 8) })
        val random = kotlin.random.Random(753)
        var visible = 0
        var cheaper = 0
        var costlier = 0
        var preferred = 0
        var total = 0
        var learned = 0
        repeat(150_000) {
            val size = random.nextInt(2, 12)
            val i = random.nextInt(0, size - 1)
            val j = random.nextInt(i + 1, size)
            val plan = List(size) { ops.random(random) }
            val old = plan.toMutableList()
            old[i] = ops.filter { it !== plan[i] }.random(random)
            old[j] = ops.filter { it !== plan[j] }.random(random)
            fun run(inputs: List<Int>, prefer: Boolean): RepairBoards.Joint? {
                fun witness(step: Int) = inputs.indices.firstOrNull { index ->
                    val n = plan.take(step).fold(inputs[index]) { value, op -> op(value) }
                    old[step](n) != plan[step](n)
                }
                val first = witness(i) ?: return null
                val second = witness(j) ?: return null
                val rows = inputs.map { x -> x to plan.fold(x) { n, op -> op(n) } }
                return RepairBoards.linked(rows, old, plan, i, j, true, first to second, prefer)
            }
            val pool = (-12..22).shuffled(random)
            val prior = run(pool.take(6), false) ?: return@repeat
            val inputs = pool.drop(6).take(6)
            val cold = run(inputs, false) ?: return@repeat
            val warm = requireNotNull(run(inputs, prior.bothRefuted))
            assertEquals(cold.firstFailed == null, warm.firstFailed == null)
            assertEquals(cold.secondFailed == null, warm.secondFailed == null)
            assertEquals(cold.compensated, warm.compensated)
            visible++
            total += cold.evaluations
            learned += warm.evaluations
            if (warm.preferred) preferred++
            if (warm.evaluations < cold.evaluations) cheaper++
            if (warm.evaluations > cold.evaluations) costlier++
        }
        println("Pair history visible=$visible preferred=$preferred cheaper=$cheaper costlier=$costlier steps=$total learned=$learned")
        assertTrue(preferred in 1 until visible && cheaper > 0 && learned < total)
    }
}
