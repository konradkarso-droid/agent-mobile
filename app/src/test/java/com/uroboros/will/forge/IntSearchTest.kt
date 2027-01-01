package com.uroboros.will.forge

import org.junit.Assert.*
import org.junit.Test

class IntSearchTest {
    private fun search(text: String) = IntSearch.find(requireNotNull(IntExamples.rows(text)))

    @Test fun bothDirectionsPruneAndEitherSideCanStart() {
        val a = search("1 → 5, 3 → 9")
        val b = search("0 → 3, 3 → 9")
        assertTrue(a.meeting.fromInput)
        assertFalse(b.meeting.fromInput)
        for (r in listOf(a, b)) {
            assertEquals(ForgeCore.Decision.AMBIGUOUS, r.decision)
            assertTrue(r.meeting.forward > 0 && r.meeting.backward > 0)
            assertTrue(r.meeting.trial.selection.rejected > 0)
            assertEquals(-10, r.meeting.question)
            assertNull(r.chain)
        }
        assertEquals(ForgeCore.Decision.EXHAUSTED, search("0 → 30, 2 → 50").decision)
        val rows = IntExamples.rows("1 → 5, 3 → 9, -10 → -17")!!
        val solved = IntSearch.find(rows)
        assertNotNull(solved.chain)
        for (limit in 0 until solved.spent) {
            val partial = IntSearch.find(rows, limit)
            assertTrue(partial.spent <= limit)
            assertEquals(ForgeCore.Decision.BUDGET, partial.decision)
            assertNull(partial.chain)
            assertNull(partial.meeting.question)
        }
    }

    @Test fun allProgramsAreRecoveredIncludingClampsAndOverflow() {
        val inputs = listOf(-100, 0, 1, 3, 10, -10, 100, Int.MAX_VALUE, Int.MIN_VALUE)
        for (m in -3..5) if (m != 0) for (b in -5..5) for (c in listOf(false, true)) {
            val rows = inputs.map { x ->
                val y = x * m + b
                IntExamples.Case(x, if (c) maxOf(0, minOf(100, y)) else y)
            }
            val result = IntSearch.find(rows)
            val chain = requireNotNull(result.chain) { "$m $b $c $result" }
            assertEquals(ForgeCore.Decision.UNIQUE, result.decision)
            assertEquals(rows.size, IntExamples.check(chain.code, rows)?.matched)
            assertTrue(result.spent <= ForgeCore.Profile.MOBILE.budget)
        }
    }

    @Test fun repairOrderChangesOnlyTheCostOfCheckingMeetings() {
        fun permutations(xs: List<Int>): List<List<Int>> = if (xs.isEmpty()) listOf(emptyList())
            else xs.flatMap { x -> permutations(xs - x).map { listOf(x) + it } }
        val orders = permutations(listOf(-100, 1, 3, 10, 101))
        var trials = 0
        var standard = 0
        var prioritized = 0
        var before = 0
        var faster = 0
        var slower = 0
        var cheaper = 0
        var costlier = 0
        for (m in -3..5) if (m != 0) for (b in -5..5) for (clamp in listOf(false, true)) {
            for (inputs in orders) {
                val rows = inputs.map { x ->
                    val y = x * m + b
                    IntExamples.Case(x, if (clamp) y.coerceIn(0, 100) else y)
                }
                val plain = IntSearch.find(rows)
                // Три исходника — без ограничения, возврат аргумента, сдвиг на единицу больше.
                for (variant in 0..2) {
                    val first = rows.indexOfFirst { (x, expected) ->
                        val actual = when (variant) {
                            0 -> x * m + b
                            1 -> x
                            else -> x * m + b + 1
                        }
                        actual != expected
                    }
                    if (first < 0) continue
                    val repair = IntSearch.find(rows, first = first)
                    assertEquals(plain.decision, repair.decision)
                    assertEquals(plain.chain?.code, repair.chain?.code)
                    assertEquals(plain.meeting.question, repair.meeting.question)
                    assertEquals(plain.spent, repair.spent)
                    val previous = IntSearch.find(rows, first = first, relay = false)
                    assertEquals(previous.meeting, repair.meeting)
                    before += previous.comparisons
                    if (repair.comparisons < previous.comparisons) faster++
                    if (repair.comparisons > previous.comparisons) slower++
                    trials++
                    standard += plain.comparisons
                    prioritized += repair.comparisons
                    if (repair.comparisons < plain.comparisons) cheaper++
                    if (repair.comparisons > plain.comparisons) costlier++
                }
            }
        }
        println("Int repair trials=$trials standard=$standard prioritized=$prioritized cheaper=$cheaper costlier=$costlier")
        println("relay vs previous $before better=$faster worse=$slower")
        assertTrue(faster > 0)
        assertEquals(0, slower)
        assertEquals(52680, trials)
        assertTrue(prioritized < standard)
        assertEquals(0, costlier)
    }

    @Test fun onlyEdgesCanGiveOneRuleOrAnHonestQuestion() {
        val both = search("-1 → 0, 19 → 100")
        assertEquals(ForgeCore.Decision.AMBIGUOUS, both.decision)
        assertEquals(-10, both.meeting.question)
        assertEquals(12, both.spent) // Не строим два индекса пустых ключей.
        assertEquals(ForgeCore.Review(176, 13, 8, 174), both.meeting.trial.review)
        val rows = IntExamples.rows("-1 → 0, 19 → 100, -10 → 0")!!
        val solved = IntSearch.find(rows)
        assertEquals(39, solved.spent)
        assertEquals(5, solved.chain!!.apply(0))
        assertEquals(100, solved.chain!!.apply(Int.MAX_VALUE / 6))
        assertEquals(0, solved.chain!!.apply(-100))
        for (limit in 0 until solved.spent) {
            val result = IntSearch.find(rows, limit)
            assertEquals(ForgeCore.Decision.BUDGET, result.decision)
            assertTrue(result.spent <= limit)
            assertNull(result.chain)
            assertNull(result.meeting.question)
        }
        assertNull(search("1 → 5, 3 → 9").meeting.trial.review)
        val many = search("101 → 100, 102 → 100")
        assertTrue(many.meeting.trial.review!!.tooMany)
        assertEquals(ForgeCore.Decision.AMBIGUOUS, many.decision)
        assertNull(many.chain)
        assertEquals(11, many.meeting.question)
        assertEquals(12, many.spent)
        assertEquals(4, many.comparisons)
        val partial = IntSearch.find(IntExamples.rows("101 → 100, 102 → 100")!!, budget = 10)
        assertEquals(ForgeCore.Decision.BUDGET, partial.decision)
        assertNull(partial.chain)
        assertNull(partial.meeting.question)
        assertTrue(partial.spent <= 10)
    }

    @Test fun oneQuestionSeparatesAllThirtyRulesWithoutPickingOneEarly() {
        val rows = IntExamples.rows("0 → 0, -23 → 0")!!
        val result = IntSearch.find(rows)
        assertEquals(30, result.meeting.trial.candidates)
        assertNull(result.chain)
        assertEquals(11, result.meeting.question)
        assertEquals(12, result.spent)
        for (m in 1..5) for (shift in -5..0) {
            val answer = IntExamples.Case(11, 11 * m + shift)
            val solved = IntSearch.find(rows + answer)
            val rule = requireNotNull(solved.chain)
            for (x in listOf(-7, 9, 100, Int.MAX_VALUE)) {
                assertEquals((m * x + shift).coerceIn(0, 100), rule.apply(x))
            }
        }
    }

    @Test fun reuseOfExactShiftsRespectsIntOverflowAndUnboundedAnswers() {
        val rows = listOf(IntExamples.Case(Int.MIN_VALUE + 3, 0),
            IntExamples.Case(Int.MAX_VALUE - 3, 0), IntExamples.Case(1, 2))
        for (cost in listOf(0, 7, 13)) {
            val result = IntSearch.find(rows, pairCost = cost)
            assertEquals(24, result.spent)
            assertEquals(0, result.meeting.backward)
            val chain = requireNotNull(result.chain)
            assertEquals(10, chain.apply(-7))
            assertEquals(0, chain.apply(Int.MIN_VALUE + 3))
        }
        // У двух подходящих множителей один и тот же сдвиг.
        val tied = listOf(IntExamples.Case(Int.MIN_VALUE, 2), IntExamples.Case(56, 100))
        for (price in listOf(0, 7, 13)) {
            val result = IntSearch.find(tied, pairCost = price)
            assertEquals(2, result.meeting.trial.candidates)
            assertEquals(1, result.meeting.question)
            assertNull(result.chain)
        }
        // Все строки вошли в ключ. Ограничение исказило бы отрицательный выход.
        val plain = IntExamples.rows("99 → -97, 13 → -11")!!
        val short = IntSearch.find(plain, budget = 8, pairCost = 7)
        assertEquals(ForgeCore.Decision.BUDGET, short.decision)
        assertNull(short.chain)
        assertEquals(-97, IntSearch.find(plain, pairCost = 7).chain!!.apply(99))
    }

    @Test fun boundaryChecksKeepAllPossibleShiftsIncludingWraparound() {
        val inputs = listOf(Int.MIN_VALUE, Int.MIN_VALUE + 1, Int.MIN_VALUE + 5, -1073741824,
            -21, -1, 0, 1, 19, 20, 100, 1073741823, Int.MAX_VALUE - 4, Int.MAX_VALUE)
        for (a in inputs) for (b in inputs) if (a < b) {
            for (p in listOf(0, 100)) for (q in listOf(0, 100)) {
                val rows = listOf(IntExamples.Case(a, p), IntExamples.Case(b, q))
                val result = IntSearch.find(rows)
                var live = 0
                for (m in -3..5) if (m != 0) for (s in -5..5) for (clamp in listOf(false, true)) {
                    if (rows.all { (x, y) ->
                        val raw = (x.toLong() * m + s).toInt()
                        y == if (clamp) raw.coerceIn(0, 100) else raw
                    }) live++
                }
                val trial = result.meeting.trial
                assertTrue(result.spent <= 43)
                trial.review?.let { assertEquals(live, it.required - it.excluded) }
                if (result.decision == ForgeCore.Decision.BUDGET) {
                    assertNull(result.chain)
                    assertTrue(trial.candidates <= live)
                } else assertEquals(live, trial.candidates)
                if (live == 1) assertNotNull(result.chain) else assertNull(result.chain)
            }
        }
    }

    @Test fun noTransferAcrossOverflowOrBetweenIndependentSearches() {
        val inputs = listOf(Int.MIN_VALUE, Int.MIN_VALUE + 3, -95, 0, 5, 95, 100, Int.MAX_VALUE - 4, Int.MAX_VALUE)
        for (x in inputs) for (shift in -5..5) for (scale in listOf(-3, 1, 5)) {
            val rows = listOf(x, x + 1, -x, 7).distinct().map { n ->
                IntExamples.Case(n, (n * scale + shift).coerceIn(0, 100))
            }
            val baseline = IntSearch.find(rows, first = 0, relay = false)
            val actual = IntSearch.find(rows, first = 0)
            assertEquals(baseline.meeting, actual.meeting)
            assertEquals(baseline.chain?.code, actual.chain?.code)
            assertTrue(actual.comparisons <= baseline.comparisons)
            assertEquals(0, IntSearch.find(rows).skipped)
        }
    }
}
