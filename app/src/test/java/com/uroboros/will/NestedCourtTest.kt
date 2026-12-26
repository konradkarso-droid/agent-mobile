package com.uroboros.will

import com.uroboros.safety.SafetyZone
import kotlinx.coroutines.runBlocking
import org.junit.Test

internal class NestedCourtTest : NestedCourt() {
    @Test fun splitKeepsBothLocalResultsAndTheCommonLimit() = runBlocking {
        val outcomes = mutableMapOf<State, Int>()
        for (bits in 0..63) {
            val task = Task(1, bits.toString(2).padStart(6, '0'))
            for (cap in 0..6) {
                val uninterrupted = Session(task, cap)
                val expected = uninterrupted.window(task, 3)
                val split = Session(task, cap)
                split.window(task, 1)
                val result = split.window(task, 2)
                check(result == expected && split.reads == uninterrupted.reads)
                check(split.reads.size <= cap && split.energy.energy.value == uninterrupted.energy.energy.value)
                check((result == State.FIT) == (cap == 6 && schedule.versions.any { it.answers == task.answers }))
                if (cap == 6) outcomes[result] = outcomes.getOrDefault(result, 0) + 1
                val before = split.reads.toList()
                check(split.window(task, 3) == result && split.reads == before)
            }
        }
        check(outcomes == mapOf(State.LOCAL_FAILURE to 28, State.INCOMPATIBLE to 16,
            State.VETO to 15, State.FIT to 5))
    }

    @Test fun twoLocalSuccessesStillNeedOneExplanation() = runBlocking {
        val task = Task(1, "111000")
        val run = Session(task, 6)
        check(run.window(task, 1) == State.NEXT_MONTH)
        check(run.window(task, 1) == State.INCOMPATIBLE)
        check(run.completed == 2 && run.reads == schedule.open)
    }

    @Test fun newWindowDoesNotRestoreExhaustedResources() = runBlocking {
        val task = Task(1, "111111")
        val run = Session(task, 4)
        check(run.window(task, 1) == State.NEXT_MONTH)
        check(run.window(task, 1) == State.CONTROL)
        check(run.window(task, 1) == State.LIMIT && run.reads.size == 4)
    }

    @Test fun pauseDoesNotRefillTheSharedEnergyBudget() = runBlocking {
        val task = Task(1, "111111")
        val run = Session(task, 6)
        check(run.window(task, 1) == State.NEXT_MONTH)
        repeat(9) { run.energy.applyDamage(ErrorSeverity.MEDIUM) }
        check(run.window(task, 2) == State.STOPPED && run.reads.size == 2)
    }

    @Test fun revisionChangeInTheSameTaskInvalidatesBothMonths() = runBlocking {
        val task = Task(1, "111111")
        val run = Session(task, 6)
        check(run.window(task, 2) == State.CONTROL)
        task.revision++
        check(run.window(task, 1) == State.STOPPED && run.reads == schedule.open)
    }

    @Test fun anotherTaskOrHeatStopsBeforeSecondMonth() = runBlocking {
        val task = Task(1, "111111")
        for (next in listOf(Task(1, task.answers), Task(2, "000000"), task)) {
            val run = Session(task, 6)
            check(run.window(task, 1) == State.NEXT_MONTH)
            if (next === task) run.safety.zone.value = SafetyZone.CRITICAL
            check(run.window(next, 2) == State.STOPPED && run.reads.size == 2)
        }
    }
}
