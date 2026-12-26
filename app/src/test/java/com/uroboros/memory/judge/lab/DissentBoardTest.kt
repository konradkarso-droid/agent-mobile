package com.uroboros.memory.judge.lab

import com.uroboros.memory.judge.lab.CourtBoards.Fact
import com.uroboros.memory.judge.lab.CourtBoards.Stop
import com.uroboros.memory.judge.lab.DissentBoard.State
import com.uroboros.memory.judge.lab.DissentBoard.Trace
import com.uroboros.memory.judge.lab.ExpectedDay.Sheet
import com.uroboros.memory.nav.PersonKey
import java.time.DayOfWeek
import org.junit.Test

class DissentBoardTest {
    private fun schedule() = ShadowCourt.Schedule(PersonKey.OWNER, "chat", null, 2L,
        setOf(1L, 2L), "работа", DayOfWeek.SATURDAY, CourtStudy.may)
    private val s = schedule()
    private val loop = ExpectedDay(s)
    private val control = listOf(Fact(4, true, "контроль-4"), Fact(5, true, "контроль-5"))
    private fun sheet(i: Int) = Sheet(s.subject, s.pattern, s.dates[i], true, true, true, true)
    private fun trace(i: Int) = Trace(sheet(i), "запись-$i", "журнал-$i", true)
    private val witness = Fact(0, true, "пересказ")

    private fun prepare(vararg delayed: Int) {
        for (i in s.open) {
            if (i in delayed) check(loop.observe(s, sheet(i).copy(closed = false), 1))
            check(loop.observe(s, sheet(i), 2))
        }
    }

    private fun open() = checkNotNull(DissentBoard.open(loop, mapOf(witness to "сводка")))

    @Test fun noOpinionWithoutAgreementAndDisputedDate() {
        check(DissentBoard.open(loop, mapOf(witness to "сводка")) == null)
        prepare()
        check(DissentBoard.open(loop, emptyMap()) == null)
        check(DissentBoard.open(loop, mapOf(witness to "сводка")) == null)
    }

    @Test fun conflictsAndInvalidOriginsStayOutside() {
        prepare(0)
        check(DissentBoard.open(loop, mapOf(witness to " ")) == null)
        check(DissentBoard.open(loop, mapOf(witness.copy(yes = false) to "сводка")) == null)
        check(DissentBoard.open(loop, mapOf(witness.copy(probe = 4) to "сводка")) == null)
    }

    @Test fun dissentIsNotEvidenceAndCannotUseCopies() {
        prepare(0)
        val before = loop.plan()
        val board = open()
        check(board.next() == null && board.verdict() == Stop.NO_CONTROL)
        check(!board.receive(s, trace(0)) && board.screen(control))
        val t = trace(0)
        check(board.next() == DissentBoard.Opinion("Каждый раз", s.dates[0], false))
        check(!board.receive(schedule(), t))
        for (bad in listOf(trace(1), trace(4), t.copy(direct = false), t.copy(origin = " "),
            t.copy(origin = "контроль-4"), t.copy(source = "пересказ"), t.copy(origin = "сводка"), t.copy(origin = "табель-${s.dates[0]}"),
            t.copy(sheet = sheet(0).copy(readable = false)), t.copy(sheet = sheet(0).copy(required = false)),
            t.copy(sheet = sheet(0).copy(subject = PersonKey.AGENT)), t.copy(sheet = sheet(0).copy(closed = false)))) {
            check(!board.receive(s, bad))
            check(board.verdict() == Stop.QUESTION && board.next()?.date == s.dates[0])
        }
        check(board.receive(s, t.copy(sheet = sheet(0).copy(marked = false))))
        check(board.verdict() == Stop.CONFLICT && board.next() == null)
        check(!board.receive(s, t) && loop.plan() == before)
    }

    @Test fun independentRecordDoesNotReplaceControlOrSurviveRevision() {
        prepare(0)
        val board = open()
        check(board.screen(control) && board.receive(s, trace(0)))
        check(board.verdict() == Stop.FIT)
        check(!loop.observe(s, sheet(0), 2) && board.state() == State.CLEARED)
        check(loop.observe(s, sheet(0).copy(marked = false), 3))
        check(board.state() == State.STALE && board.verdict() == Stop.UNKNOWN)
        check(!board.receive(s, trace(0)))
    }

    @Test fun vetoCancelsDeliveryWithoutErasingTheOpinionOrRetrying() {
        prepare(0)
        for (bad in listOf(emptyList(), control.map { it.copy(source = "сводка") },
            control.map { it.copy(yes = false) })) {
            val board = open()
            val before = board.opinions.toList()
            check(!board.screen(bad) && !board.screen(control))
            check(board.state() == State.CANCELLED && board.opinions == before)
            check(board.next() == null && !board.receive(s, trace(0)))
            check(board.verdict() == if (bad.any { !it.yes }) Stop.VETO else Stop.NO_CONTROL)
        }
    }

    @Test fun twoDisputedDaysRequireSeparateAnswers() {
        prepare(0, 1)
        val board = checkNotNull(DissentBoard.open(loop,
            mapOf(Fact(1, true, "другой") to "сводка", witness to "сводка")))
        check(board.screen(control))
        check(board.receive(s, trace(0)) && board.verdict() == Stop.QUESTION)
        check(!board.receive(s, trace(1).copy(origin = trace(0).origin)))
        check(board.receive(s, trace(1)) && board.verdict() == Stop.FIT)
    }
}
