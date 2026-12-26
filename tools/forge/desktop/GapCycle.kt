package com.uroboros.will

import com.uroboros.safety.SafetyZone
import com.uroboros.safety.SafetyZoneSource

/** Один опыт на фиксированной карте версий. Числа в прогнозе кодируют
 * типизированные результаты. Скрытый ответ доступен только при чтении.
 * TOTE завершается при получении решения о дальнейших действиях.
 * Лишь UNIQUE означает распознанную версию, не одобрение исправления. */
internal object GapCycle {
    enum class Mode { LOCAL, WIDEN, PROJECT, FLEX, ONCE, EXPLORE }
    enum class Stop { UNIQUE, ANSWER, CONFLICT, NO_ANSWER, STALLED, UNKNOWN, LIMIT, STOPPED }

    data class State(
        val left: List<Int>,
        val used: List<Int> = emptyList(),
        val widened: Boolean = false,
        val offers: Int = 0,
        val stop: Stop? = null,
    )

    data class Probe(val index: Int, val pairs: Int)

    /** Прогноз по опыту второго языка. Цена одинакова для одного ответа.
     * Равенство охвата сохраняет исходный порядок. */
    class MapView(private val rows: List<List<Int>>, val entries: List<String>) {
        val versions = rows.indices.toList()
        val reserve get() = entries.size until rows.first().size

        init {
            require(rows.size in 2..32 && entries.size in 1..16)
            require(rows.all { it.size == rows.first().size && it.size in entries.size..128 })
        }

        fun extend(column: List<Int>): MapView {
            require(column.size == rows.size)
            return MapView(rows.mapIndexed { i, row -> row + column[i] }, entries)
        }

        fun best(left: List<Int>, indices: Iterable<Int>): Probe? {
            var best: Probe? = null
            for (i in indices) {
                val counts = left.groupingBy { rows[it][i] }.eachCount()
                val pairs = (left.size * left.size - counts.values.sumOf { it * it }) / 2
                if (pairs > (best?.pairs ?: 0)) best = Probe(i, pairs)
            }
            return best
        }

        fun compatible(left: List<Int>, index: Int, answer: Int) = left.filter { rows[it][index] == answer }
    }

    /** Любопытство получает только прогнозы и ещё не испробованные входы.
     * Оно может предложить одну пробу. Чтение и общий лимит остаются у цикла. */
    fun interface Curiosity {
        fun offer(view: MapView, left: List<Int>, available: List<Int>): Int?
    }

    val byCoverage = Curiosity { view, left, available -> view.best(left, available)?.index }

    private fun open(view: MapView, order: List<Int>, state: State, mode: Mode): Probe? {
        val available = order.filterNot { it in state.used }
        if (available.isEmpty()) return null
        if (state.widened || mode == Mode.PROJECT) return view.best(state.left, available)
        val entry = view.entries[order.first()]
        val local = view.best(state.left, available.filter { view.entries[it] == entry })
        if (mode == Mode.LOCAL || (local != null && mode == Mode.WIDEN)) return local
        val wide = view.best(state.left, available)
        return if ((wide?.pairs ?: 0) > (local?.pairs ?: 0)) wide else local
    }

    suspend fun run(
        view: MapView, order: List<Int>, mode: Mode, budget: Int, safety: SafetyZoneSource,
        energy: EnergyBudget = EnergyBudget(), curiosity: Curiosity = byCoverage,
        construct: ((List<Int>) -> List<Int>?)? = null,
        // Единый ответ на задачу может оказаться известен раньше версии.
        resolved: (List<Int>) -> Boolean = { false },
        read: (Int) -> Int?,
    ): State {
        require(budget in 0..16 && order.distinct() == order && order.all { it in view.entries.indices })
        var current = view
        val start = State(view.versions)
        if (resolved(start.left)) return start.copy(stop = Stop.ANSWER)
        if (budget == 0) return start.copy(stop = Stop.LIMIT)
        val maxOffers = when (mode) {
            Mode.ONCE -> 1
            Mode.EXPLORE -> budget
            else -> 0
        }

        fun step(before: State): State {
            check(before.stop == null && before.used.size < budget)
            var state = before
            val known = open(current, order, state, mode)
            val index = if (known != null) {
                if (mode != Mode.PROJECT && view.entries[known.index] != view.entries[order.first()]) {
                    state = state.copy(widened = true)
                }
                known.index
            } else {
                if (state.offers >= maxOffers) return state.copy(stop = Stop.STALLED)
                state = state.copy(offers = state.offers + 1)
                // Только после исчерпания доступных различий можно построить
                // новый вопрос. Следующая попытка увидит уже суженный список.
                if (construct != null && current.reserve.all { it in state.used }) {
                    val column = construct(state.left) ?: return state.copy(stop = Stop.UNKNOWN)
                    if (safety.zone.value == SafetyZone.CRITICAL) return state.copy(stop = Stop.STOPPED)
                    current = current.extend(column)
                }
                val available = current.reserve.filterNot { it in state.used }
                val proposed = curiosity.offer(current, state.left, available)
                if (proposed == null || proposed !in available || current.best(state.left, listOf(proposed)) == null)
                    return state.copy(stop = Stop.UNKNOWN)
                proposed
            }
            if (safety.zone.value == SafetyZone.CRITICAL) return state.copy(stop = Stop.STOPPED)
            check(index !in state.used)
            val used = state.used + index
            val answer = read(index) ?: return state.copy(used = used, stop = Stop.NO_ANSWER)
            val left = current.compatible(state.left, index, answer)
            check(left.size < state.left.size)
            val stop = when (left.size) {
                0 -> Stop.CONFLICT
                1 -> Stop.UNIQUE
                else -> if (resolved(left)) Stop.ANSWER else null
            }
            return state.copy(left = left, used = used, stop = stop)
        }

        val cycle = ToteEngine<State>(
            test = { s -> StepOutcome(s.stop != null, true, "осталось-${s.left.size}",
                awaitingFirstAttempt = s.used.isEmpty()) },
            operate = { s, _ -> step(s) },
            watchdog = safety, energyBudget = energy, maxIterations = budget, verifyLastOperation = true,
        )
        return when (val result = cycle.run(start)) {
            is ToteResult.Success -> result.finalState
            is ToteResult.HardStopped -> result.lastState.copy(stop = Stop.LIMIT)
            is ToteResult.Evacuated -> result.lastState.copy(stop = Stop.STOPPED)
        }
    }
}
