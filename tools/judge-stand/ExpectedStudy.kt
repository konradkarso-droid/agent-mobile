package com.uroboros.memory.judge.lab

import com.uroboros.memory.judge.lab.CourtBoards.Fact
import com.uroboros.memory.judge.lab.CourtBoards.Stop
import com.uroboros.memory.judge.lab.ExpectedDay.Sheet

/** Старый опыт с полным ответом дополняют задержка и ошибочная редакция.
 * Дата сбоя задана до выбора вопросов. Вопросы в чат не отправляются. */
internal object ExpectedStudy {
    fun run(court: ShadowCourt): String = buildString {
        val s = checkNotNull(court.read(CourtStudy.row(1, CourtStudy.FIRST),
            CourtStudy.row(2, CourtStudy.SECOND), "44", CourtStudy.may).schedule)
        for (known in listOf(true, false)) {
            var runs = 0
            var asked = 0
            var postponed = 0
            var continued = 0
            var stopped = 0
            var falseFit = 0
            var lost = 0
            var recovered = 0
            var predicted = 0
            var challenged = 0
            var conflicts = 0
            var sharedError = 0
            for (bits in 0..63) {
                val trace = bits.toString(2).padStart(6, '0')
                val truth = s.versions.singleOrNull { it.answers == trace }
                if ((truth != null) != known) continue
                fun sheet(i: Int) = Sheet(s.subject, s.pattern, s.dates[i], true, true, true, trace[i] == '1')
                fun control() = listOf(4, 5).map { Fact(it, trace[it] == '1', "контроль-$it") }
                for (delay in s.open) {
                    runs++
                    val loop = ExpectedDay(s)
                    val seen = mutableSetOf<Int>()
                    while (true) {
                        val plan = loop.plan()
                        val next = plan.next ?: break
                        val i = next.probe
                        check(seen.add(i) && i in s.open)
                        asked++
                        val row = sheet(i)
                        if (i == delay) {
                            postponed++
                            check(loop.observe(s, row.copy(closed = false, marked = false), 1))
                            check(loop.plan().board.remaining == plan.board.remaining)
                            if (loop.plan().next != null) continued++
                        } else {
                            check(loop.observe(s, row, 1))
                            val expected = if (row.marked) next.expectsMark else next.expectsEmpty
                            check(loop.plan().board.remaining.toSet() == expected)
                            if (!row.marked && next.expectsMark.isNotEmpty()) predicted++
                        }
                    }
                    if (delay !in seen) {
                        check(loop.plan().board.stop == Stop.REFUTED && !known)
                        stopped++
                        continue
                    }
                    check(loop.verify(control()).stop != Stop.FIT)
                    val row = sheet(delay)
                    // Неверный, но формально полный лист. Затем поправка того же источника.
                    check(loop.observe(s, row.copy(marked = !row.marked), 2))
                    val wrongPlan = loop.plan()
                    // Эталон старого правила сравниваем отдельно. Его вывод
                    // не попадает в выбор дня для встречной проверки.
                    fun witness(marked: Boolean): List<Fact> {
                        val text = "Я " + (if (marked) "" else "не ") + "работал ${s.dates[delay]}."
                        return listOf(checkNotNull(court.evidence(s, CourtStudy.row(100L + delay, text))))
                    }
                    val facts = seen.mapNotNull { i ->
                        val entry = if (i == delay) row.copy(marked = !row.marked) else sheet(i)
                        ExpectedDay.fact(s, entry)
                    }
                    val wrong = if (wrongPlan.gaps.isEmpty()) CourtBoards.examine(s.versions, s.open, facts, control())
                                else wrongPlan.board
                    check(loop.verify(control()).stop != Stop.FIT)
                    if (wrongPlan.recheck.isNotEmpty()) {
                        check(wrongPlan.recheck == setOf(delay))
                        challenged++
                        if (loop.verify(control(), witness(row.marked)).stop == Stop.CONFLICT) conflicts++
                        if (loop.verify(control(), witness(!row.marked)).stop == Stop.FIT) sharedError++
                    }
                    if (wrong.stop == Stop.FIT && wrong.remaining.single() != truth?.name) falseFit++
                    if (known && wrong.stop != Stop.FIT) lost++
                    check(loop.observe(s, row, 3))
                    check(!loop.observe(s, row.copy(marked = !row.marked), 2))
                    val final = loop.verify(control(), witness(row.marked))
                    if (known) {
                        check(final.stop == Stop.FIT && final.remaining.single() == truth?.name)
                        recovered++
                    } else check(final.stop != Stop.FIT)
                }
            }
            check(challenged == conflicts)
            appendLine(if (known) "Известное расписание" else "Вне списка")
            appendLine("Проходов $runs · вопросов $asked · отложено $postponed · продолжили $continued · " +
                "всё опровергнуто до задержки $stopped · пустой лист исключил версию $predicted")
            appendLine("Встречных проверок $challenged · конфликтов при верном свидетельстве $conflicts · " +
                "ложных допусков при общей ошибке $sharedError")
            appendLine("Ошибочный лист · ложных допусков $falseFit · потеряно верных $lost · " +
                "после исправления подтверждено $recovered")
        }
    }
}
