package com.uroboros.memory.judge.lab

import com.uroboros.memory.SourceKind
import com.uroboros.memory.judge.MemoryJudge.Judgement
import com.uroboros.memory.judge.MemoryJudge.Verdict
import com.uroboros.memory.judge.lab.KnowledgeForge.Stage
import com.uroboros.memory.judge.lab.KnowledgeForge.Ticket
import com.uroboros.memory.judge.lab.LateCourt.Cause
import com.uroboros.memory.judge.lab.LateCourt.Finding
import com.uroboros.memory.judge.lab.LateCourt.Observation
import com.uroboros.memory.judge.lab.LateCourt.Step
import com.uroboros.memory.nav.PersonForm
import com.uroboros.memory.nav.TestVerbs
import java.time.YearMonth
import org.junit.Test

class LateCourtTest {
    private val key = StreamKey("автор", "чат", "расписание")
    private val alarm = Ticket(Stage.READ, "", judgement = Judgement('1', '1', Verdict.DISPUTE))
    private val noAlarm = Ticket(Stage.READ, "", judgement = Judgement('1', '2', Verdict.NO_DISPUTE))
    private val x = Observation("автор", "октябрь", "работа", true)
    private val y = x.copy(period = "ноябрь", yes = false)
    private val change = "До ноября я работал по субботам, а с ноября не работаю."
    private val correction = "Первая запись ошибочна, вторая верна."
    private fun LateCourt.start(first: Long = 1, second: Long = first + 1,
                                scope: StreamKey = key, ticket: Ticket = alarm) =
        watch(scope, first, second, CourtStudy.FIRST, CourtStudy.SECOND, ticket)

    @Test fun weakClueIsNotProofAndWaitingIsNotFailure() {
        val loop = LateCourt()
        val before = checkNotNull(loop.start())
        val clue = checkNotNull(loop.hear(3, key, null, "С ноября у меня пятидневка.", 3))
        check(before.step == Step.WAIT && before.first == Cause.PERSON)
        check(clue.remaining == before.remaining && clue.next == Cause.PERIOD && !clue.learned)
        check(loop.hear(4, key, null, change.replace("субботам", "пятницам"), 4) == null)
        check(loop.hear(5, key, null, change.replace("с ноября", "с июля"), 5) == null)
        val pending = checkNotNull(loop.hear(1000, key, null, change, 1000))
        check(pending.step == Step.NEED_CONTROL && pending.finding == null && !pending.learned)
        check(loop.verify(1001, key, 2, 1000, x, y) == null)
        val done = checkNotNull(loop.verify(1002, key, 2, 1002, x, y))
        check(done.finding == Finding.FALSE_ALARM && done.learned && done.cause == Cause.PERIOD)
        check(loop.verify(1003, key, 1, 1003, x, y) == null)
        check(before.remaining == 5 && before.cause == null && pending.cause == null)
    }

    @Test fun datedMessagesCanCheckTheChangeWithoutAProvidedAnswer() {
        val saved = Triple(PersonForm.verbs, PersonForm.words, PersonForm.lemmas)
        try {
            TestVerbs.install()
            fun begin(): LateCourt {
                val loop = LateCourt(ShadowCourt(TestVerbs.lemmas))
                val ticket = Ticket(Stage.READ, "", judgement = Judgement('4', '4', Verdict.NO_DISPUTE))
                check(loop.watch(key, 1, 2, CourtStudy.FIRST, CourtStudy.SECOND, ticket,
                    YearMonth.of(2026, 10))?.step == Step.WAIT)
                return loop
            }
            val loop = begin()
            check(loop.hear(3, key, null, change.replace("ноября", "августа"), 3) == null)
            check(loop.hear(4, key, null, "Я работал 2026-10-17.", 4)?.step == Step.WAIT)
            check(loop.hear(5, key, null, "Я не работал 2026-11-21.", 5)?.step == Step.WAIT)
            val done = checkNotNull(loop.hear(6, key, null, change, 6))
            check(done.learned && done.cause == Cause.PERIOD)
            val wrong = begin()
            check(wrong.hear(3, key, null, change, 3)?.step == Step.NEED_CONTROL)
            check(wrong.verify(4, key, 2, 4, x, y) == null)
            check(wrong.hear(5, key, null, "Я работал 2026-10-18.", 5) == null)
            check(wrong.hear(6, key, null, "Я работал 2026-10-17.", 6)?.step == Step.NEED_CONTROL)
            check(wrong.hear(7, key, null, "Я работал 2026-10-17.", 7) == null)
            check(wrong.hear(8, key, null, "Я не работал 2026-11-21.", 6) == null)
            val veto = checkNotNull(wrong.hear(9, key, null, "Я работал 2026-11-21.", 9))
            check(veto.step == Step.ABSTAIN && !veto.learned && veto.finding == null)
        } finally {
            PersonForm.verbs = saved.first
            PersonForm.words = saved.second
            PersonForm.lemmas = saved.third
        }
    }

    @Test fun hiddenEvidenceDoesNotPredictTheOpenAnswer() {
        fun run(sameTime: Boolean): Pair<LateCourt.Snapshot, LateCourt.Snapshot> {
            val loop = LateCourt()
            val first = loop.start()
            val z = if (sameTime) x.copy(yes = false) else y
            val held = checkNotNull(loop.verify(3, key, 2, 3, x, z))
            check(held == first)
            return held to checkNotNull(loop.hear(4, key, 2, change, 4))
        }
        val yes = run(false)
        val no = run(true)
        check(yes.first == no.first && yes.second.step == Step.VERIFIED)
        check(no.second.step == Step.ABSTAIN && !no.second.learned && no.second.finding == null)
    }

    @Test fun onlyOriginalStatementsInTheRightConversationCanWakeTheCase() {
        val loop = LateCourt()
        loop.start()
        check(loop.hear(3, key.copy(author = "другой"), 2, change, 3) == null)
        check(loop.hear(4, key.copy(conversation = "ветка"), 2, change, 4) == null)
        check(loop.hear(5, key.copy(topic = "отдых"), 2, change, 5) == null)
        check(loop.hear(6, key, 2, change, 6, SourceKind.AGENT_INFERRED) == null)
        check(loop.hear(7, key, 2, "Он сказал: «$change»", 7) == null)
        check(loop.hear(8, key, 2, change, null) == null)
        check(loop.hear(9, key, 2, change, 6) == null)
        check(loop.hear(10, key, 99, change, 10) == null)
        check(loop.hear(11, key, null, correction, 11) == null)
        check(runCatching { loop.hear(11, key, 2, change, 11) }.isFailure)
        check(loop.verify(12, key, 2, 12, x, y)?.step == Step.WAIT)
    }

    @Test fun sharedStatementOrSeveralSchedulesNeedAnExactAddress() {
        val loop = LateCourt()
        loop.start()
        loop.start(1, 3)
        check(loop.hear(4, key, null, change, 4) == null)
        check(loop.hear(5, key, 1, change, 5) == null)
        check(loop.hear(6, key, 2, change, 6)?.pair == 2L)
        check(loop.verify(7, key, 2, 7, x, y)?.learned == true)
        check(loop.hear(8, key, 3, change, 8)?.pair == 3L)
        check(loop.verify(9, key, 3, 9, x, y)?.learned == false)
    }

    @Test fun doNotTeachOnMissingOrMultipleCoordinatesOrCompetingExplanations() {
        val loop = LateCourt()
        loop.start()
        check(loop.verify(3, key, 2, 3, x, y.copy(subject = "")) == null)
        check(loop.verify(4, key, 2, 4, x, y.copy(actor = "коллега")) == null)
        check(loop.verify(5, key, 2, 5, x, y.copy(yes = true)) == null)
        check(loop.hear(6, key, 1, "Речь об одном человеке.", 6)?.remaining == 4)
        check(loop.hear(7, key, 1, "Речь об одном человеке.", 7) == null)
        check(loop.hear(8, key, 2, change, 8)?.step == Step.NEED_CONTROL)
        check(loop.hear(9, key, 1, correction, 9)?.step == Step.ABSTAIN)
        check(loop.verify(10, key, 2, 10, x, y) == null)
    }

    @Test fun distinguishSelectionLayerAndTextWithoutChangingTheTicket() {
        for ((ticket, expected) in listOf(Ticket(Stage.OUTSIDE, "") to Finding.QUEUE,
            Ticket(Stage.DROP, "") to Finding.SIEVE, noAlarm to Finding.MISSED, alarm to Finding.AGREES)) {
            val loop = LateCourt()
            val original = ticket.copy()
            loop.start(ticket = ticket)
            check(loop.hear(3, key, 1, correction, 3)?.step == Step.NEED_CONTROL)
            val report = checkNotNull(loop.verify(4, key, 2, 4, x, x.copy(yes = false)))
            check(report.finding == expected && report.cause == Cause.CONFLICT && !report.learned)
            check(ticket == original)
        }
        for (stage in listOf(Stage.UNREADABLE, Stage.STOP, Stage.INVALID)) {
            val loop = LateCourt()
            check(loop.start(ticket = Ticket(stage, "")) == null)
            check(loop.hear(3, key, 1, correction, 3) == null)
        }
    }

    @Test fun benefitRequiresDistinctChecksAndOneLossRemovesIt() {
        val loop = LateCourt()
        fun pair(at: Long, who: Boolean = false, scope: StreamKey = key): Cause {
            val before = checkNotNull(loop.start(at, scope = scope))
            val text = if (who) "Это были разные люди." else change
            check(loop.hear(at + 2, scope, at, text, at + 2)?.step == Step.NEED_CONTROL)
            val z = if (who) x.copy(actor = "коллега", yes = false) else y
            check(loop.verify(at + 3, scope, at, at + 3, x, z)?.learned == true)
            return before.first
        }
        for (at in listOf(1L, 11L, 21L)) check(pair(at) == Cause.PERSON)
        check(pair(31, scope = key.copy(author = "коллега")) == Cause.PERSON)
        check(pair(41) == Cause.PERIOD)
        check(pair(51, who = true) == Cause.PERIOD)
        check(pair(61) == Cause.PERSON && pair(71) == Cause.PERSON)
    }
}
