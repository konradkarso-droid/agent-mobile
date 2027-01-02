package com.uroboros.memory.judge.lab

import com.uroboros.will.forge.ForgeCore.LessonPriority

/** Один автор, разговор и тема. Порядок открытия пар и порядок прихода
 * проверок могут различаться. Пересчёт меняет только будущую подсказку. */
internal class LessonHistory<T : Any>(
    private val key: StreamKey, private val axes: List<T>, private val teachable: Set<T>,
) {
    init { require(axes.size >= 2 && axes.distinct().size == axes.size && axes.containsAll(teachable)) }
    private sealed interface Event {
        data class Open(val pair: Long, val source: Event.Result?) : Event
        data class Result(val pair: Long, val index: Int?) : Event
        data class Veto(val pair: Long) : Event
    }

    private val chronology = mutableListOf<Event>()
    private val active = mutableMapOf<Long, Event.Result>()
    private val suspended = mutableSetOf<Long>()
    private var state = State()

    private inner class State {
        private val priority = LessonPriority<StreamKey, T>(teachable)
        private val turns = mutableMapOf<Long, LessonPriority<StreamKey, T>.Turn>()
        private val comparable = mutableSetOf<Long>()
        var source: Event.Result? = null
        val first = mutableMapOf<Long, Int>()

        fun open(event: Event.Open): List<Int> {
            // Нельзя задним числом приписать выигрыш подсказке, которой
            // при открытии не было или которую дал другой урок.
            if (source == event.source) comparable.add(event.pair)
            source = null
            val turn = priority.Turn(key, axes)
            turns[event.pair] = turn
            first[event.pair] = turn.order.first()
            return turn.order
        }

        fun finish(event: Event.Result): Boolean {
            val cause = event.index?.let { axes[it] } ?: return false
            val learned = turns.getValue(event.pair).verified(cause,
                startedEmpty = event.pair in comparable)
            if (learned) source = event
            return learned
        }

        fun veto(pair: Long) {
            source = null
            turns.getValue(pair).veto()
        }
    }

    /** Предложение до проверки, в том числе ещё не заслужившее приоритет.
     * При восстановлении передаём фактическое предложение на том ходу. */
    data class Hint<T>(val pair: Long, val value: T)
    val hint: Hint<T>? get() = state.source?.let { Hint(it.pair, axes[checkNotNull(it.index)]) }

    private fun index(value: T) = axes.indexOf(value).also { require(it >= 0) }

    fun open(pair: Long, original: Hint<T>? = hint): List<Int> {
        val event = Event.Open(pair, original?.let { Event.Result(it.pair, index(it.value)) })
        chronology.add(event)
        return state.open(event)
    }

    fun finish(pair: Long, cause: T?): Boolean {
        val event = Event.Result(pair, cause?.let(::index))
        chronology.add(event)
        active[pair] = event
        return state.finish(event)
    }

    fun veto(pair: Long) {
        chronology.add(Event.Veto(pair))
        state.veto(pair)
    }

    fun suspendLesson(pair: Long): List<Long> {
        check(pair in active && suspended.add(pair))
        return rebuild()
    }

    /** Возврат прежнего основания не выдаёт повторного голоса. Поправка
     * меняет вклад своей проверки и не вытесняет более свежую подсказку. */
    fun resolve(pair: Long, replacement: Boolean, cause: T?): List<Long> {
        check(suspended.remove(pair))
        if (replacement) active[pair] = Event.Result(pair, cause?.let(::index))
        return rebuild()
    }

    private fun rebuild(): List<Long> {
        val previous = state.first
        state = State()
        for (event in chronology) when (event) {
            is Event.Open -> state.open(event)
            is Event.Veto -> state.veto(event.pair)
            is Event.Result -> if (event.pair !in suspended) state.finish(active.getValue(event.pair))
        }
        return previous.keys.filter { previous[it] != state.first[it] }
    }
}
