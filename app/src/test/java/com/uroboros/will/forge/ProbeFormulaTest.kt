package com.uroboros.will.forge

import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class ProbeFormulaTest {
    private val goal = "Напиши функцию по примерам"
    private val cold = SequenceReview.Library()
    private val learned = SequenceReview.Library().also { checkNotNull(it.snapshot { true }) }

    @After fun reset() = SequenceReview.install(cold)

    private fun spec(xs: List<Int>, a: Int, b: Int, hold: Int = 0) = IntExamples.Spec(goal, "",
        xs.map { IntExamples.Case(it, a * it + b) }, listOf(IntExamples.Case(-7, hold)))

    @Test fun sameTreesFindDifferentRulesAndRefuseAnUnresolvedTie() {
        val trees = ProbeFormula.candidates
        assertEquals(36, trees.distinct().size)
        val pairs = listOf(7 to 5, 11 to 6, 9 to 8, 8 to 5, 12 to 9, 10 to 7)
        val squares = trees.single { t -> pairs.all { (a, b) ->
            t.evaluate(a, a, b, b) == (a * a + b * b).toLong()
        } }
        assertEquals(25L, squares.evaluate(3, 3, 4, 4))
        assertNull(squares.evaluate(Int.MIN_VALUE, Int.MIN_VALUE, Int.MIN_VALUE, Int.MIN_VALUE))
        val gap = checkNotNull(learned.formula())
        assertNotEquals(squares, gap)
        assertEquals(-8L, gap.evaluate(5, 2, -23, 1))
        assertNull(gap.evaluate(5, 2, -22, 1))
        assertNull(gap.evaluate(2, 2, 3, 4))
        assertTrue(trees.count { t -> (2..4).all { t.evaluate(it, it, it, it) == 0L } } > 1)
        val tie = ProbeResearch.study(listOf(2, 3, 4), listOf(5, 6), trees, { Long.MIN_VALUE },
            { x, tree -> tree.evaluate(x, x, x, x) ?: Long.MIN_VALUE }) { _, y, _ ->
            ProbeResearch.Measurement(y == 0L, 1)
        }
        assertEquals(ProbeResearch.Stop.TIE, tie.stop)
        assertNull(tie.method)
        assertTrue(tie.checks.isEmpty())
    }

    @Test fun sparseInputsHaveTheirOwnEvidenceAndTheOrderDoesNotSupplyTheAnswer() {
        val r = spec(listOf(2, 4, 12), 7, 36, -13)
        assertNull(cold.formula())
        SequenceReview.install(cold)
        assertNull(ExampleSearch.from(r)?.program)
        assertNull(ExampleSearch.construct(r.examples, ExampleSearch.Strategy.NEIGHBOURS))
        val traces = checkNotNull(learned.snapshot { true })
        val restored = SequenceReview.Library(traces)
        assertEquals(traces, restored.snapshot { true })
        assertEquals(learned.formula(), restored.formula())
        SequenceReview.install(restored)
        val chosen = checkNotNull(ExampleSearch.from(r))
        val code = checkNotNull(chosen.program).code
        assertEquals(6, chosen.extraCost)
        assertTrue("y₂ − y₁" in chosen.reviewNote())
        assertEquals(1, r.check(code, true)?.matched)
        val wrong = spec(listOf(12, 4, 2), 7, 36, -14)
        assertEquals(code, ExampleSearch.from(wrong)?.program?.code)
        assertEquals(0, wrong.check(code, true)?.matched)
        assertNull(ExampleSearch.from(r, repair = true)?.program)
        assertNull(ExampleSearch.from(r, first = 0)?.program)
        assertNull(ExampleSearch.from(spec(listOf(1, 4, 9), 7, 9))?.formula)
        assertNull(ExampleSearch.from(spec(listOf(2, 4, 12), 1000, 0))?.program)
        assertNull(ExampleSearch.from(spec(listOf(2, 4, 12), 7, -1000))?.program)
        assertNull(ExampleSearch.from(spec(listOf(Int.MIN_VALUE, 2, 4), 7, 36))?.program)
        val old = checkNotNull(ExampleSearch.from(spec(listOf(2, 3, 12), 7, 36)))
        assertNull(old.formula)
        assertEquals(3, old.extraCost)
        assertEquals(code, old.program?.code)
        SequenceReview.install(cold)
        assertEquals(code, ExampleSearch.archived(r.examples)?.code)
    }

    @Test fun measureSparseSetsAgainstThePreviousSearch() {
        SequenceReview.install(learned)
        var kept = 0
        var gain = 0
        var silent = 0
        var bad = 0
        var peak = 0
        for (a in -20..20) for (b in -25..25) for (step in listOf(2, 6, 11)) {
            val r = spec(listOf(10, 10 + step, -50), a, b)
            val previous = IntSearch.find(r.examples)
            val answer = checkNotNull(ExampleSearch.from(r))
            peak = maxOf(peak, answer.spent)
            assertTrue(answer.spent <= ForgeCore.Profile.MOBILE.budget)
            if (previous.decision != ForgeCore.Decision.EXHAUSTED) {
                assertEquals(previous.meeting, answer.meeting)
                assertEquals(previous.chain?.code, answer.program?.code)
                assertEquals(previous.spent, answer.spent)
                kept++
            } else if (r.examples.all { it.expected in 0..100 }) {
                assertNull(answer.program)
                silent++
            } else {
                val code = checkNotNull(answer.program).code
                val run = checkNotNull(IntExamples.operation(code))
                for (x in listOf(-7, 0, 101, Int.MIN_VALUE, Int.MAX_VALUE)) assertEquals(a * x + b, run(x))
                assertEquals(code, ExampleSearch.from(spec(listOf(-50, 10 + step, 10), a, b, 57))?.program?.code)
                val spoiled = r.examples.mapIndexed { i, c -> if (i == 1) c.copy(expected = c.expected + 1) else c }
                val altered = IntExamples.Spec(goal, "", spoiled, emptyList())
                if (ExampleSearch.from(altered)?.formula != null) bad++
                gain++
            }
        }
        println("Без соседей. Сохранено $kept, получено $gain, отказ $silent, ложных $bad, максимум $peak")
        assertEquals(6273, kept + gain + silent)
        assertTrue(kept > 0 && gain > 0 && silent > 0)
        assertEquals(0, bad)
    }
}
