package com.uroboros.memory.judge.lab

import com.uroboros.memory.judge.lab.CourtBoards.Fact
import com.uroboros.memory.judge.lab.CourtBoards.Stop
import com.uroboros.memory.judge.lab.DissentBoard.Trace
import com.uroboros.memory.judge.lab.ExpectedDay.Sheet

/** Одинаковые видимые показания при разных скрытых событиях. Ключ
 * правильного ответа служит только для оценки и имитации нового следа. */
internal object DissentStudy {
    fun run(court: ShadowCourt): String = buildString {
        val s = checkNotNull(court.read(CourtStudy.row(1, CourtStudy.FIRST),
            CourtStudy.row(2, CourtStudy.SECOND), "44", CourtStudy.may).schedule)
        for (error in listOf(false, true)) {
            var questions = 0
            var accepted = 0
            var challenged = 0
            var cleared = 0
            var repeated = 0
            var veto = 0
            for (bits in 0..63) for (delay in s.open) {
                val truth = bits.toString(2).padStart(6, '0')
                fun sheet(i: Int) = Sheet(s.subject, s.pattern, s.dates[i], true, true, true, truth[i] == '1')
                val row = sheet(delay)
                val late = row.copy(marked = row.marked xor error)
                val loop = ExpectedDay(s)
                while (true) {
                    val i = loop.plan().next?.probe ?: break
                    check(loop.observe(s, if (i == delay) row.copy(closed = false) else sheet(i), 1))
                }
                if (loop.plan().board.stop == Stop.REFUTED) continue
                check(loop.observe(s, late, 2))
                val witness = Fact(delay, late.marked, "свидетель")
                val root = "табель-${row.date}"
                fun opinion() = DissentBoard.open(loop, mapOf(witness to root))
                val board = opinion() ?: continue
                questions++
                check(board.opinions.single().date == row.date && board.opinions.single().alternative == !late.marked)
                val copy = Trace(late, "сводка", root, true)
                val other = checkNotNull(opinion())
                val trace = Trace(row, "первичный журнал", "проходная", true)
                // Закрытые дни не участвуют ни в выборе, ни в ответе.
                val control = listOf(4, 5).map { Fact(it, truth[it] == '1', "контроль-$it") }
                val baseline = loop.verify(control, listOf(witness)).stop
                val released = board.screen(control)
                check(released == other.screen(control))
                if (baseline == Stop.FIT) {
                    check(released && board.next()?.date == row.date)
                    check(!board.receive(s, copy) && board.verdict() == Stop.QUESTION)
                    check(board.receive(s, trace) && other.receive(s, trace.copy(sheet = late)))
                    accepted++
                    if (board.verdict() == Stop.CONFLICT) challenged++
                    if (board.verdict() == Stop.FIT) cleared++
                    if (other.verdict() == Stop.FIT) repeated++
                } else {
                    check(!released && board.next() == null && baseline == Stop.VETO && board.verdict() == Stop.VETO)
                    veto++
                }
            }
            check(accepted == 20 && challenged == (if (error) accepted else 0))
            check(cleared + challenged == accepted && repeated == accepted)
            appendLine(if (error) "Общая ошибка" else "Верное согласие")
            appendLine("Подготовлено $questions · отменено контролем $veto · " +
                "вопросов после контроля $accepted · верный след выявил конфликт $challenged · " +
                "подтверждено $cleared · при повторении исходного ответа допущено $repeated")
        }
    }
}
