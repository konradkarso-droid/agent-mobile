package com.uroboros.will.forge

import org.junit.Assert.*
import org.junit.Test

class ForgeWitnessTest {
    private val mobile = ForgeCore.Profile.MOBILE

    @Test fun onlyDisagreementsAskForEvidenceAndAllSurvivorsReceiveIt() {
        val questions = mutableListOf<Int>()
        val visits = mutableListOf<Pair<Int, Int>>()
        val result = ForgeCore.distinguish(
            listOf(4), mobile, possible = { true }, inputs = sequenceOf(3, 0, 1, 2),
            predict = { path, bit ->
                visits += bit to path.single()
                (path.single() shr bit) and 1
            },
            required = { bit -> questions += bit; 1 },
        )
        assertEquals(ForgeCore.Decision.UNIQUE, result.selection.decision)
        assertEquals(listOf(3), result.selection.picks)
        assertEquals(listOf(0, 1), questions)
        assertEquals(listOf(2, 1), result.witnesses.map { it.left })
        assertEquals(listOf(1, 3), visits.filter { it.first == 1 }.map { it.second })
        assertEquals(3, result.probes)
        assertEquals(12, result.evaluations)
    }

    @Test fun agreementDoesNotProveUniquenessAndMajorityCannotChoose() {
        fun run(answer: Int?) = ForgeCore.distinguish(
            listOf(3), mobile, possible = { true }, inputs = sequenceOf(0, 1),
            predict = { path, input -> if (path.single() == 2) input else 0 },
            required = { assertEquals(1, it); answer },
        )
        assertEquals(listOf(2), run(1).selection.picks)
        val tied = run(0)
        assertEquals(ForgeCore.Decision.AMBIGUOUS, tied.selection.decision)
        assertTrue(tied.selection.picks.isEmpty())
        val unknown = run(null)
        assertTrue(unknown.witnesses.isEmpty())
        assertEquals(ForgeCore.Decision.AMBIGUOUS, unknown.selection.decision)
        val neither = run(2)
        assertEquals(ForgeCore.Decision.EXHAUSTED, neither.selection.decision)
        assertTrue(neither.selection.picks.isEmpty())
    }

    @Test fun predictionAndVerdictShareTheTreeBudget() {
        for (limit in 0..6) {
            var calls = 0
            val trial = ForgeCore.distinguish(
                listOf(2), mobile, budget = limit, possible = { true }, inputs = sequenceOf(1),
                predict = { path, _ -> calls++; path.single() },
                required = { calls++; 0 },
            )
            assertEquals(calls, trial.evaluations)
            assertTrue(trial.selection.nodes + calls <= limit)
            if (limit == 6) {
                assertEquals(listOf(0), trial.selection.picks)
                assertEquals(1, trial.witnesses.size)
            } else {
                assertEquals(ForgeCore.Decision.BUDGET, trial.selection.decision)
                assertTrue(trial.selection.picks.isEmpty())
                assertTrue(trial.witnesses.isEmpty())
            }
        }
    }

    @Test fun clearWinnerNeverStartsSecondBoard() {
        val trial = ForgeCore.distinguish<Int, Int>(
            listOf(3), mobile, possible = { it.isEmpty() || it.single() == 1 },
            inputs = sequence { error("no input") },
            predict = { _, _ -> error("no forecast") }, required = { error("no verdict") },
        )
        assertEquals(listOf(1), trial.selection.picks)
        assertEquals(0, trial.probes)
        assertEquals(0, trial.evaluations)
    }

    @Test fun exhaustiveSeparationForEveryTargetAndOrdering() {
        // Любой из восьми вариантов можно выделить тремя бинарными вопросами.
        for (winner in 0..7) for (order in listOf(listOf(0, 1, 2), listOf(2, 1, 0))) {
            val result = ForgeCore.distinguish(
                listOf(8), mobile, possible = { true }, inputs = order.asSequence(),
                predict = { p, bit -> p.single() and (1 shl bit) },
                required = { bit -> winner and (1 shl bit) },
            )
            assertEquals(listOf(winner), result.selection.picks)
            assertEquals(listOf(4, 2, 1), result.witnesses.map { it.left })
        }
    }
}
