package com.uroboros.memory.judge.lab

/**
 * Только для дополнительных пар стенда. Предсказываем, какой вид пары
 * стоит дождаться в пределах одного прохода. Прогноз делается до входа
 * первой пары и не получает ни её текста, ни будущих ответов.
 */
internal object AdvanceQueue {
    enum class Kind { NOUN, PERSON, SIMILAR, STATE }
    data class Past(val root: Long, val kind: Kind, val conflict: Boolean?, val basis: PairGround.Basis? = null)
    data class PairId(val id: Long, val kind: Kind, val basis: PairGround.Basis? = null)
    enum class Mode { FIFO, ONE, TWO, GUARDED, STATE_ONLY, EVIDENCE, REPEATED }
    enum class Outcome { NONE, RELEASED, ALREADY, PROTECTED, REPLACED }
    data class Booking(val kind: Kind?, val replaceable: Set<Kind> = Kind.entries.toSet(),
                       val bases: Set<PairGround.Basis> = emptySet()) {
        fun matches(row: PairId) = row.kind == kind || row.basis in bases
    }
    data class Result(val rows: List<PairId>, val outcome: Outcome)

    /** Четыре последних разных источника одного опыта. Последняя
     * редакция того же источника заменяет старую, отзыв снимает голос.
     * Пределы в одну и две проверки объявлены для сравнения на стенде. */
    fun forecast(history: List<Past>, mode: Mode): Booking? {
        if (mode == Mode.FIFO) return null
        val latest = history.asReversed().filter { it.root > 0 }.distinctBy { it.root }.take(4)
        // Сравниваем постоянную бронь с прогнозом по прошлым проверкам.
        // Решение о брони принимается до поступления новых пар.
        if (mode == Mode.STATE_ONLY) return Booking(Kind.STATE)
        if (mode == Mode.EVIDENCE) return Booking(null, bases = PairGround.Basis.entries.toSet())
        if (mode == Mode.REPEATED) {
            val supported = PairGround.Basis.entries.filter { basis ->
                latest.firstOrNull { it.basis == basis }?.conflict == true
            }
            return if (supported.isEmpty()) null else Booking(null, bases = supported.toSet())
        }
        if (mode == Mode.GUARDED) {
            // До прохода должны быть известны обе стороны замены.
            // Отсутствие оценки не означает неудачу конкурента.
            val groups = latest.groupBy { it.kind }
            val weaker = groups.filterValues { it.first().conflict == false }.keys
            if (weaker.isEmpty()) return null
            val strong = groups.filterValues { rows ->
                rows.size >= 2 && rows.take(2).all { it.conflict == true }
            }.keys.singleOrNull() ?: return null
            return Booking(strong, weaker)
        }
        val last = latest.firstOrNull() ?: return null
        if (last.conflict != true) return null
        if (mode == Mode.ONE) return Booking(last.kind)
        val previous = latest.drop(1).firstOrNull { it.kind == last.kind }
        return Booking(last.kind).takeIf { previous?.conflict == true }
    }

    /** Первое место общее. Второй по порядку остаётся запасным до
     * конца прохода. При отмене владелец отбрасывает весь проход. */
    class Window(private val booked: Booking?) {
        private var first: PairId? = null
        private var second: PairId? = null
        private var match: PairId? = null
        private var closed = false

        fun offer(row: PairId) {
            check(!closed)
            require(row.id > 0)
            if (first?.id == row.id || second?.id == row.id || match?.id == row.id) return
            if (first == null) first = row else if (second == null) second = row
            if (match == null && booked?.matches(row) == true) match = row
        }

        fun finish(): Result {
            check(!closed)
            closed = true
            val outcome = when {
                booked == null -> Outcome.NONE
                match == null -> Outcome.RELEASED
                match == first || match == second -> Outcome.ALREADY
                second?.kind !in booked.replaceable -> Outcome.PROTECTED
                else -> Outcome.REPLACED
            }
            return Result(listOfNotNull(first, if (outcome == Outcome.REPLACED) match else second), outcome)
        }
    }
}
