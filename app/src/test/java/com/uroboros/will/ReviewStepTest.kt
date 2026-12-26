package com.uroboros.will

import com.uroboros.memory.ConfidenceLevel
import com.uroboros.memory.SourceKind
import com.uroboros.memory.judge.lab.CourtBoards.Fact
import com.uroboros.memory.judge.lab.CourtBoards.Stop
import com.uroboros.memory.judge.lab.CourtStudy
import com.uroboros.memory.judge.lab.DissentBoard.Trace
import com.uroboros.memory.judge.lab.ExpectedDay
import com.uroboros.memory.judge.lab.ShadowCourt
import com.uroboros.memory.nav.PersonForm
import com.uroboros.memory.nav.TestVerbs
import com.uroboros.safety.SafetyZone
import com.uroboros.safety.SafetyZoneSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test

class ReviewStepTest {
    private val saved = Triple(PersonForm.verbs, PersonForm.words, PersonForm.lemmas)
    private val court by lazy { ShadowCourt(TestVerbs.lemmas) }
    private val s by lazy { checkNotNull(court.read(CourtStudy.row(1, CourtStudy.FIRST),
        CourtStudy.row(2, CourtStudy.SECOND), "44", CourtStudy.may).schedule) }
    private val safety = object : SafetyZoneSource { override val zone = MutableStateFlow(SafetyZone.COMFORT) }
    private val queries = SimplePendingQuerySource()
    private val loop by lazy { ExpectedDay(s) }
    private fun sheet(i: Int) = ExpectedDay.Sheet(s.subject, s.pattern, s.dates[i], true, true, true, true)
    private val trace by lazy { Trace(sheet(0), "проходная", "турникет", true) }
    private val witness by lazy { CourtStudy.row(3, "Я работал ${s.dates[0]}.") }
    private val control = listOf(Fact(4, true, "контроль-4"), Fact(5, true, "контроль-5"))
    private val step by lazy { checkNotNull(ReviewStep.prepare(court, loop, witness, "табель-${s.dates[0]}", control)) }

    @Before fun init() {
        TestVerbs.install()
        check(loop.observe(s, sheet(0).copy(closed = false), 1))
        for (i in s.open) check(loop.observe(s, sheet(i), 2))
    }

    @After fun reset() {
        PersonForm.verbs = saved.first
        PersonForm.words = saved.second
        PersonForm.lemmas = saved.third
    }

    private fun cycle(gate: BudgetVerdict = BudgetVerdict.Allow, change: () -> Unit = {},
                      read: () -> Trace? = { trace }) = runBlocking {
        step.run(safety, queries, { _, _, _, _ -> change() }, { _, _ -> gate }) {
            check(it.date == s.dates[0])
            read()
        }
    }

    @Test fun ordinaryRecordsRemainSignals() {
        val copy = witness.copy(id = 4, createdAt = 4)
        check(step.inspect(copy) == ReviewStep.Signal.REPEATED)
        check(step.inspect(copy.copy(content = "Я работал ${s.dates[0]}")) == ReviewStep.Signal.AGREES)
        check(step.inspect(copy.copy(content = "Я не работал ${s.dates[0]}.")) == ReviewStep.Signal.OBJECTS)
        for (bad in listOf(witness, copy.copy(basedOnId = 3), copy.copy(source = SourceKind.AGENT_INFERRED.name),
            copy.copy(source = SourceKind.OCR_EXTRACTED.name), copy.copy(chat = "другой"),
            copy.copy(confidence = ConfidenceLevel.UNCERTAIN.name), copy.copy(reviewPending = true),
            copy.copy(rejectedAt = 5L), copy.copy(speaker = "tg:user:2"), copy.copy(addressRing = "unknown"),
            copy.copy(content = "Я работал ${s.dates[1]}."), copy.copy(content = "Я работал ${s.dates[4]}."),
            copy.copy(content = "Он сказал, что я работал ${s.dates[0]}."))) {
            check(step.inspect(bad) == ReviewStep.Signal.OUTSIDE)
        }
        check(step.verdict() == Stop.QUESTION)
    }

    @Test fun preparationRequiresAnAdmissibleRecordAndControl() {
        for (row in listOf(witness.copy(basedOnId = 1), witness.copy(id = 0), witness.copy(createdAt = 1),
            witness.copy(reviewPending = true), witness.copy(chat = "другая ветка"),
            witness.copy(content = "Я не работал ${s.dates[0]}."))) {
            check(ReviewStep.prepare(court, loop, row, "опора", control) == null)
        }
        check(ReviewStep.prepare(court, loop, witness, " ", control) == null)
        check(ReviewStep.prepare(court, loop, witness, "опора", emptyList()) == null)
        check(ReviewStep.prepare(court, loop, witness, "опора", control.map { it.copy(yes = false) }) == null)
    }

    @Test fun lastPollCannotTurnAnUnverifiedAnswerIntoSuccess() {
        val result = cycle(change = { check(step.receive(trace)) }) {
            check(queries.submit("Поздний ответ"))
            null
        }
        check(result.cycle is ToteResult.HardStopped && result.status == Stop.FIT && !result.confirmed)
    }

    @Test fun textIsNotAPrimaryReceipt() {
        check(queries.submit("Пояснение"))
        val result = cycle(change = {
            check(step.inspect(witness.copy(id = 10, createdAt = 10)) == ReviewStep.Signal.REPEATED)
        })
        check(result.reads == 1 && result.confirmed)
    }

    @Test fun correctionAfterTestCancelsPreparedRead() {
        check(queries.submit("Поправка"))
        val result = cycle(change = { check(loop.observe(s, sheet(0).copy(marked = false), 3)) })
        check(result.reads == 0 && result.status == Stop.UNKNOWN && !result.confirmed)
    }

    @Test fun lateReceiptReplacesScheduledRead() {
        check(queries.submit("Ответ"))
        val result = cycle(change = { check(step.receive(trace)) })
        check(result.reads == 0 && result.confirmed)
    }

    @Test fun lateContradictionStopsWithoutRetry() {
        check(queries.submit("Ответ"))
        val result = cycle(change = { check(step.receive(trace.copy(sheet = sheet(0).copy(marked = false)))) })
        check(result.reads == 0 && result.status == Stop.CONFLICT && !result.confirmed)
    }

    @Test fun lastPollCanInvalidateEvenSuccessfulTest() {
        val result = cycle(change = { check(loop.observe(s, sheet(0), 3)) }) {
            check(queries.submit("Изменились условия"))
            trace
        }
        check(result.cycle is ToteResult.Success && result.status == Stop.UNKNOWN && !result.confirmed)
    }

    @Test fun sameOriginIsNotAnotherAttempt() {
        val result = cycle { trace.copy(origin = "табель-${s.dates[0]}") }
        check(result.reads == 1 && !result.confirmed && result.status == Stop.QUESTION)
        check(runCatching { cycle() }.exceptionOrNull() is IllegalStateException)
    }

    @Test fun heatPreventsConsumption() {
        safety.zone.value = SafetyZone.CRITICAL
        check(queries.submit("Остановись"))
        val result = cycle()
        check(result.reads == 0 && result.cycle is ToteResult.Evacuated && queries.poll() == "Остановись")
    }

    @Test fun budgetStillBlocks() {
        val result = cycle(BudgetVerdict.Reject("нет допуска"))
        check(result.reads == 0 && result.cycle is ToteResult.Evacuated && !result.confirmed)
    }

    @Test fun oneReadIsEnough() {
        val result = cycle()
        check(result.reads == 1 && result.confirmed)
    }

    @Test fun missingResultStaysOpen() {
        val result = cycle { null }
        check(result.reads == 1 && result.status == Stop.QUESTION && !result.confirmed)
    }
}
