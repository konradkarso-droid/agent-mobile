package com.uroboros.will

import org.junit.Assert.*
import org.junit.Test

class ActionTrajectoryTest {
    private val confirmed = ActionTrajectory.Outcome.CONFIRMED
    private val fallback = ActionTrajectory.Outcome.FALLBACK
    private val unconfirmed = ActionTrajectory.Outcome.UNCONFIRMED
    private val interrupted = ActionTrajectory.Outcome.INTERRUPTED

    @Test fun noHistoryAndTieAreNotPredictions() {
        assertNull(ActionTrajectory.forecast("web", emptyList()).expected)
        val tied = ActionTrajectory.forecast("web", listOf(
            ActionTrajectory.Sample("web", confirmed), ActionTrajectory.Sample("web", unconfirmed)))
        assertEquals(2, tied.count)
        assertNull(tied.expected)
        assertEquals(ActionTrajectory.Comparison.NO_FORECAST, ActionTrajectory.compare(tied, confirmed))
    }

    @Test fun onlyComparableCompletedOutcomesCount() {
        val history = listOf(ActionTrajectory.Sample("web", confirmed), ActionTrajectory.Sample("memory", unconfirmed),
            ActionTrajectory.Sample("web", interrupted), ActionTrajectory.Sample("web", fallback),
            ActionTrajectory.Sample("web", fallback))
        val expectation = ActionTrajectory.forecast("web", history)
        assertEquals(ActionTrajectory.Forecast(1, 2, 0), expectation)
        assertEquals(fallback, expectation.expected)
        assertEquals(ActionTrajectory.Comparison.MATCH, ActionTrajectory.compare(expectation, fallback))
        assertEquals(ActionTrajectory.Comparison.DEVIATION, ActionTrajectory.compare(expectation, confirmed))
        assertEquals(ActionTrajectory.Comparison.INTERRUPTED, ActionTrajectory.compare(expectation, interrupted))
        assertEquals(ActionTrajectory.Comparison.PENDING, ActionTrajectory.compare(expectation, null))
        assertEquals(unconfirmed, ActionTrajectory.forecast("memory", history).expected)
    }

    @Test fun newFactsDoNotRewritePriorForecast() {
        val history = mutableListOf(ActionTrajectory.Sample("web", confirmed))
        val before = ActionTrajectory.forecast("web", history)
        history += ActionTrajectory.Sample("web", unconfirmed)
        history += ActionTrajectory.Sample("web", unconfirmed)
        assertEquals(confirmed, before.expected)
        assertEquals(unconfirmed, ActionTrajectory.forecast("web", history).expected)
        assertEquals(ActionTrajectory.Comparison.DEVIATION, ActionTrajectory.compare(before, unconfirmed))
    }
}
