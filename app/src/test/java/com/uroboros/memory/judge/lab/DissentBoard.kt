package com.uroboros.memory.judge.lab

import com.uroboros.memory.judge.lab.CourtBoards.Fact
import com.uroboros.memory.judge.lab.CourtBoards.Stop
import com.uroboros.memory.judge.lab.ExpectedDay.Sheet
import com.uroboros.memory.judge.lab.ShadowCourt.Schedule
import java.time.LocalDate

/** Стенд. Доска Б сохраняет возможность единичного исключения вне списка
 * версий А. Сомнение не даёт факта. При общей ошибке двух записей нужен
 * отдельный первичный след события, а не ещё один голос. Происхождение
 * в опыте задано извне, из текста оно не выводится. */
internal class DissentBoard private constructor(
    private val loop: ExpectedDay,
    private val witnesses: List<Fact>,
    val opinions: List<Opinion>,
    private val reserved: Set<String>,
) {
    data class Opinion(val version: String, val date: LocalDate, val alternative: Boolean)
    data class Trace(val sheet: Sheet, val source: String, val origin: String, val direct: Boolean)
    enum class State { PREPARED, OPEN, CHALLENGED, CLEARED, CANCELLED, STALE }

    companion object {
        // От каждой записи известен адрес и корень происхождения.
        // В самом табеле корнем служит адрес исходного листа.
        fun open(loop: ExpectedDay, origins: Map<Fact, String>): DissentBoard? {
            val witnesses = origins.keys.toList()
            val facts = loop.hearing(witnesses) ?: return null
            val s = loop.schedule
            if (witnesses.isEmpty() || origins.values.any { it.isBlank() }) return null
            val board = CourtBoards.examine(s.versions, s.open, facts)
            if (board.stop != Stop.NO_CONTROL) return null
            val winner = s.versions.single { it.name == board.remaining.single() }
            val opinions = witnesses.sortedBy { it.probe }.map {
                Opinion(winner.name, s.dates[it.probe], !winner.predicts(it.probe))
            }
            return DissentBoard(loop, witnesses, opinions, facts.map { it.source }.toSet() + origins.values)
        }
    }

    private val generation = loop.generation
    private val replies = mutableMapOf<LocalDate, Trace>()
    private fun used() = reserved + controlSources + replies.values.flatMap { listOf(it.source, it.origin) }

    private var gate: Stop? = null
    private var controlSources = emptySet<String>()

    /** Альтернативы уже зафиксированы. Контроль может только прекратить
     * дело целиком. Его ответы нельзя использовать для выбора новой даты. */
    fun screen(control: List<Fact>): Boolean {
        if (state() != State.PREPARED) return false
        controlSources = control.map { it.source }.toSet()
        gate = if (controlSources.any { it in reserved }) Stop.NO_CONTROL else loop.verify(control, witnesses).stop
        return gate == Stop.FIT
    }

    fun state(): State = when {
        loop.generation != generation -> State.STALE
        gate == null -> State.PREPARED
        gate != Stop.FIT -> State.CANCELLED
        opinions.any { replies[it.date]?.sheet?.marked == it.alternative } -> State.CHALLENGED
        replies.size == opinions.size -> State.CLEARED
        else -> State.OPEN
    }

    fun next(): Opinion? = if (state() == State.OPEN) opinions.first { it.date !in replies } else null

    /** Один ответ на вопрос в рамках текущей редакции. Чужой ответ,
     * пересказ и пустое незакрытое окно оставляют вопрос открытым. */
    fun receive(scope: Schedule, trace: Trace): Boolean {
        val question = next() ?: return false
        if (scope !== loop.schedule || trace.sheet.date != question.date || !trace.direct ||
            trace.source.isBlank() || trace.origin.isBlank() || trace.source in used() || trace.origin in used() ||
            ExpectedDay.fact(scope, trace.sheet) == null) return false
        replies[question.date] = trace
        return true
    }

    fun verdict(): Stop = when (state()) {
        State.PREPARED -> Stop.NO_CONTROL
        State.CANCELLED -> checkNotNull(gate)
        State.STALE -> Stop.UNKNOWN
        State.CHALLENGED -> Stop.CONFLICT
        State.OPEN -> Stop.QUESTION
        State.CLEARED -> Stop.FIT
    }
}
