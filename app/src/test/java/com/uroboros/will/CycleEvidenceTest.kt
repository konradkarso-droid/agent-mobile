package com.uroboros.will

import com.uroboros.memory.judge.lab.CourtStudy
import com.uroboros.memory.judge.lab.ExpectedDay
import com.uroboros.memory.judge.lab.nextPhase
import com.uroboros.memory.judge.lab.ShadowCourt
import com.uroboros.memory.nav.PersonKey
import com.uroboros.safety.SafetyZone
import com.uroboros.safety.SafetyZoneSource
import com.uroboros.will.CycleEvidence.Change
import java.time.DayOfWeek
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Test

class CycleEvidenceTest {
    private val safe = object : SafetyZoneSource { override val zone = MutableStateFlow(SafetyZone.COMFORT) }

    @Test fun lengthAloneDoesNotDecideProgress() = runBlocking {
        for (period in 2..16) for (advances in listOf(false, true)) {
            val cap = 2 * period
            val watch = CycleEvidence(cap)
            val readings = mutableListOf<CycleEvidence.Reading>()
            val engine = ToteEngine<Int>(
                test = { i ->
                    val phase = "шаг-${i % period}"
                    val facts = if (advances && i >= period) setOf("проверено") else emptySet()
                    watch.observe(phase, facts)?.let(readings::add)
                    // Один флаг для обоих вариантов, чтобы отделить показание
                    // прибора от расхода энергии на неподтверждённый шаг.
                    StepOutcome(false, true, phase)
                },
                operate = { i, _ -> i + 1 },
                maxIterations = cap, watchdog = safe,
            )
            val result = engine.run(0)
            check(result is ToteResult.HardStopped && result.iterations == cap)
            check(readings.single() == CycleEvidence.Reading(period, if (advances) Change.GAIN else Change.REPEATED))
        }
    }

    @Test fun identicalPrefixCanPrecedeSuccessOrExhaustion() = runBlocking {
        for (eventually in listOf(true, false)) {
            val watch = CycleEvidence(10)
            var seen = false
            val result = ToteEngine<Int>(
                test = { i ->
                    val phase = "шаг-${i % 3}"
                    if (i < 6) seen = seen || watch.observe(phase, emptySet())?.change == Change.REPEATED
                    StepOutcome(eventually && i == 6, true, phase)
                }, operate = { i, _ -> i + 1 }, watchdog = safe,
            ).run(0)
            check(seen && (result is ToteResult.Success) == eventually)
            if (!eventually) check(result is ToteResult.HardStopped && result.iterations == 10)
        }
    }

    @Test fun lengthBeyondBudgetAndIncompleteObservationRemainUnknown() {
        val watch = CycleEvidence(10)
        repeat(24) { check(watch.observe("шаг-${it % 6}", emptySet()) == null) }
        check(watch.observe("", emptySet()) == null)
        check(watch.observe("а", setOf("1")) == null)
        check(watch.observe("а", null) == null)
        check(watch.observe("а", setOf("1")) == null)
    }

    @Test fun sameCountDoesNotHideReplacementOrRollback() {
        val watch = CycleEvidence(10)
        val facts = mutableSetOf("а")
        watch.observe("чтение", facts)
        facts.clear()
        facts.add("б")
        check(watch.observe("чтение", facts)?.change == Change.MIXED)
        watch.observe("чтение", setOf("а"))
        check(watch.observe("чтение", facts) == CycleEvidence.Reading(2, Change.REPEATED))
    }

    @Test fun revisedSheetCanBringBackAnExcludedVersion() {
        val s = ShadowCourt.Schedule(PersonKey.OWNER, "chat", null, 2L,
            setOf(1L, 2L), "работа", DayOfWeek.SATURDAY, CourtStudy.may)
        val loop = ExpectedDay(s)
        val watch = CycleEvidence(10)
        fun sample(): Change? {
            val remaining = loop.plan().board.remaining
            val excluded = s.versions.map { it.name }.toSet() - remaining.toSet()
            return watch.observe("отбор", excluded)?.change
        }
        check(sample() == null)
        val row = ExpectedDay.Sheet(s.subject, s.pattern, s.dates[0], true, true, true, true)
        check(loop.observe(s, row, 1) && sample() == Change.GAIN)
        check(loop.observe(s, row.copy(readable = false), 2) && sample() == Change.LOSS)
        check(loop.observe(s, row, 3) && sample() == Change.REPEATED)
    }

    @Test fun onlyCompletedPeriodsPredictAndDelayKeepsItsPosition() {
        check(nextPhase(emptyList<Int>(), 0) == null)
        check(nextPhase(listOf(1, 2, 1), 3) == null)
        check(nextPhase(listOf(1, 1), 2) == null)
        for (p in 2..16) {
            val evidence = List(2 * p) { it % p }
            for (lag in 0..32) check(nextPhase(evidence, evidence.size + lag) == lag % p)
            check(nextPhase(evidence + 99, evidence.size + 1) == null)
        }
    }

    @Test fun independentNextCauseHasNoAdvantage() {
        var offered = 0
        var correct = 0
        for (n in 0 until 729) {
            val block = n.toString(3).padStart(6, '0').map { it.digitToInt() }
            val predicted = nextPhase(block, block.size) ?: continue
            for (actual in 0..2) {
                offered++
                if (predicted == actual) correct++
            }
        }
        check(offered > 0 && correct * 3 == offered)
    }
}
