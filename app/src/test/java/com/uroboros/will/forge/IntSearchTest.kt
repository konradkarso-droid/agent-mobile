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
                    trials++
                    standard += plain.comparisons
                    prioritized += repair.comparisons
                    if (repair.comparisons < plain.comparisons) cheaper++
                    if (repair.comparisons > plain.comparisons) costlier++
                }
            }
        }
        println("Int repair trials=$trials standard=$standard prioritized=$prioritized cheaper=$cheaper costlier=$costlier")
        assertEquals(52680, trials)
        assertTrue(prioritized < standard)
        assertEquals(0, costlier)
    }
}
