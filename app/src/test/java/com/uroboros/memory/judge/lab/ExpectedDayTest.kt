package com.uroboros.memory.judge.lab

import com.uroboros.memory.judge.lab.CourtBoards.Fact
import com.uroboros.memory.judge.lab.CourtBoards.Stop
import com.uroboros.memory.judge.lab.ExpectedDay.Sheet
import com.uroboros.memory.nav.PersonKey
import java.time.DayOfWeek
import org.junit.Test

class ExpectedDayTest {
    private fun schedule() = ShadowCourt.Schedule(PersonKey.OWNER, "chat", null, 2L,
        setOf(1L, 2L), "работа", DayOfWeek.SATURDAY, CourtStudy.may)
    private val s = schedule()
    private val loop = ExpectedDay(s)
    private val control = listOf(Fact(4, true, "контроль-4"), Fact(5, true, "контроль-5"))
    private fun sheet(i: Int) = Sheet(s.subject, s.pattern, s.dates[i], true, true, true, true)

    @Test fun pendingDoesNotEliminateVersionsOrRepeatQuestion() {
        val before = loop.plan()
        val i = checkNotNull(before.next).probe
        val open = sheet(i).copy(closed = false, marked = false)
        check(loop.observe(s, open, 1))
        val next = loop.plan()
        check(next.board.remaining == before.board.remaining && i in next.gaps)
        check(checkNotNull(next.next).probe != i)
        check(loop.observe(s, open.copy(closed = true), 2))
        check(loop.plan().board.remaining.toSet() == checkNotNull(before.next).expectsEmpty)
        check(!loop.observe(s, open, 1))
        check(!loop.observe(s, sheet(i), 2))
    }

    @Test fun unresolvedOrCopiedWitnessCannotConfirm() {
        check(loop.observe(s, sheet(0).copy(readable = false), 1))
        for (i in s.open - 0) check(loop.observe(s, sheet(i), 1))
        check(loop.verify(control).stop != Stop.FIT)
        check(loop.observe(s, sheet(0), 2))
        val before = loop.plan()
        check(before.recheck == setOf(0))
        val fact = Fact(0, true, "другой источник")
        check(loop.verify(control).stop != Stop.FIT)
        check(loop.verify(control, listOf(fact.copy(source = "табель-${s.dates[0]}"))).stop != Stop.FIT)
        check(loop.verify(control, listOf(fact.copy(probe = 2))).stop != Stop.FIT)
        check(loop.verify(control, listOf(fact.copy(yes = false))).stop == Stop.CONFLICT)
        check(loop.verify(control.take(1), listOf(fact)).stop != Stop.FIT)
        check(loop.verify(control, listOf(fact)).stop == Stop.FIT)
        check(loop.plan() == before)
    }

    @Test fun foreignScopeAndControlCannotSupplyOpenEvidence() {
        val day = sheet(0)
        check(!loop.observe(schedule(), day, 1))
        for (bad in listOf(day.copy(subject = PersonKey.AGENT), day.copy(activity = "другая"),
            day.copy(required = false), sheet(4), day.copy(date = day.date.plusDays(1)))) {
            check(!loop.observe(s, bad, 1))
        }
        check(loop.plan().gaps == s.open.toSet())
    }

    @Test fun correctedFactRebuildsTheSetAfterRefutation() {
        for (i in s.open) check(loop.observe(s, sheet(i).copy(marked = i != 0), 1))
        check(loop.plan().board.stop == Stop.REFUTED)
        check(loop.observe(s, sheet(0), 2))
        check(loop.plan().recheck == setOf(0))
        check(loop.verify(control, listOf(Fact(0, true, "сверка"))).stop == Stop.FIT)
    }
}
