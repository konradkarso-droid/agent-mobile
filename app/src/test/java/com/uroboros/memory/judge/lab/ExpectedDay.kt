package com.uroboros.memory.judge.lab

import com.uroboros.memory.judge.lab.CourtBoards.Fact
import com.uroboros.memory.judge.lab.CourtBoards.Stop
import com.uroboros.memory.judge.lab.ShadowCourt.Schedule
import com.uroboros.memory.nav.PersonKey
import java.time.LocalDate

/** Стенд. Один источник на открытую дату. Только его новая редакция
 * заменяет ответ. Независимые свидетельства нельзя объединять таким способом. */
internal class ExpectedDay(val schedule: Schedule) {
    data class Sheet(
        val subject: PersonKey, val activity: String, val date: LocalDate,
        val required: Boolean, val closed: Boolean, val readable: Boolean, val marked: Boolean,
    )

    companion object {
        // Отсутствие отметки значимо только в закрытом обязательном листе.
        fun fact(s: Schedule, row: Sheet): Fact? {
            val i = s.dates.indexOf(row.date)
            if (!row.required || !row.closed || !row.readable || i !in s.open ||
                row.subject != s.subject || row.activity != s.pattern) return null
            return Fact(i, row.marked, "табель-${row.date}")
        }
    }

    data class Prediction(val probe: Int, val expectsMark: Set<String>, val expectsEmpty: Set<String>)
    data class Plan(val board: CourtBoards.Result, val next: Prediction?, val gaps: Set<Int>, val recheck: Set<Int>)
    private data class Entry(val revision: Long, val value: Fact?)
    var generation = 0L
        private set
    private val delayed = mutableSetOf<Int>()
    private val latest = mutableMapOf<Int, Entry>()

    fun observe(scope: Schedule, row: Sheet, revision: Long): Boolean {
        val i = schedule.dates.indexOf(row.date)
        if (scope !== schedule || row.subject != schedule.subject || row.activity != schedule.pattern ||
            i !in schedule.open || !row.required || revision <= 0) return false
        val old = latest[i]
        if (old != null && revision <= old.revision) return false
        val value = fact(schedule, row)
        if (value == null || (old != null && old.value != value)) delayed += i
        latest[i] = Entry(revision, value)
        generation++
        return true
    }

    private fun facts() = latest.values.mapNotNull { it.value }

    fun plan(): Plan {
        val open = facts()
        val gaps = schedule.open.toSet() - open.map { it.probe }.toSet()
        // Вопрос без ответа отложен до поступления новой редакции.
        val asked = latest.keys.toSet()
        val board = CourtBoards.examine(schedule.versions, schedule.open, open, asked = asked)
        val probe = when (board.stop) {
            Stop.QUESTION -> board.question
            // Даже единственная версия обязана предсказать остальные дни.
            Stop.NO_CONTROL -> schedule.open.firstOrNull { it !in asked }
            else -> null
        }
        val next = probe?.let { i ->
            val versions = schedule.versions.filter { it.name in board.remaining }
            val (yes, no) = versions.partition { it.predicts(i) }
            Prediction(i, yes.map { it.name }.toSet(), no.map { it.name }.toSet())
        }
        val recheck = if (gaps.isEmpty() && board.stop == Stop.NO_CONTROL) delayed.toSet() else emptySet()
        return Plan(board, next, gaps, recheck)
    }

    /** Открытые показания для обеих досок. Отдельный адрес записи ещё
     * не доказывает независимость её происхождения. */
    fun hearing(witnesses: List<Fact>): List<Fact>? {
        val current = plan()
        if (current.gaps.isNotEmpty() || current.board.stop != Stop.NO_CONTROL) return null
        val sources = facts().map { it.source }.toSet()
        if (witnesses.size != current.recheck.size || witnesses.map { it.probe }.toSet() != current.recheck ||
            witnesses.map { it.source }.distinct().size != witnesses.size ||
            witnesses.any { it.source.isBlank() || it.source in sources }) return null
        return facts() + witnesses
    }

    /** Только заключительная сверка. Контроль не меняет прогноз или журнал. */
    fun verify(control: List<Fact>, witnesses: List<Fact> = emptyList()): CourtBoards.Result {
        val open = hearing(witnesses) ?: return plan().board
        val required = schedule.dates.indices.filter { it !in schedule.open }
        if (control.map { it.probe }.sorted() != required) return plan().board
        return CourtBoards.examine(schedule.versions, schedule.open, open, control)
    }
}
