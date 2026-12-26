package com.uroboros.memory.judge.lab

import com.uroboros.memory.judge.lab.AdvanceQueue.Kind
import com.uroboros.memory.judge.lab.AdvanceQueue.PairId
import com.uroboros.memory.judge.lab.ContextQueue.Scope
import org.junit.Test

class ContextQueueTest {
    private val rows = (1L..4L).map { PairId(it, Kind.NOUN) }
    private val confirmed = rows.associate { it.id to Scope(true, true) }

    @Test fun delayedChallengerAndReturnOfOriginal() {
        val changed = confirmed + (3L to Scope(null, true))
        val calls = mutableListOf<Long>()
        val queue = ContextQueue(rows, { it >= 3 }) { calls.add(it); true }
        check(queue.choose(changed).ids == listOf(1L, 4L))
        check(calls == listOf(4L))
        check(queue.choose(confirmed).ids == listOf(1L, 3L))
        check(queue.choose(changed).ids == listOf(1L, 4L))
        check(calls == listOf(4L, 3L))
        check(queue.choose(confirmed).reads == 0)
    }

    @Test fun knownStateDoesNotOverrideScope() {
        val queue = ContextQueue(rows.map { it.copy(kind = Kind.STATE) },
            { error("Не нужен разбор формы") }, { error("Состояние уже известно") })
        val changed = confirmed + (1L to Scope(null, true)) + (2L to Scope(true, false))
        check(queue.choose(changed).ids == listOf(1L, 3L))
        check(queue.choose(changed + (3L to Scope(false, true))).ids == listOf(1L, 4L))
        check(queue.choose(changed + (2L to Scope(true, true))).ids == listOf(1L, 2L))
    }

    @Test fun changesInAnyOrderMatchFreshQueue() {
        for (mask in 0..15) {
            fun matches(id: Long) = (mask and (1 shl (id.toInt() - 1))) != 0
            val visited = mutableSetOf<Long>()
            val queue = ContextQueue(rows, { true }) {
                check(visited.add(it))
                matches(it)
            }
            for (step in (0..15) + (15 downTo 0)) {
                val scope = confirmed.mapValues { (id, value) ->
                    if ((step and (1 shl (id.toInt() - 1))) != 0) Scope(true, null) else value
                }
                val match = rows.firstOrNull { scope.getValue(it.id).confirmed && matches(it.id) }
                val second = match?.id?.takeIf { it > 2L } ?: 2L
                check(queue.choose(scope).ids == listOf(1L, second))
            }
        }
    }

    @Test fun incompleteOrForeignScopeIsRejectedBeforeReading() {
        val queue = ContextQueue(rows, { error("Нет привязки") }, { error("Нет привязки") })
        for (bad in listOf(confirmed - 1L, confirmed + (7L to Scope(true, true)))) {
            check(runCatching { queue.choose(bad) }.exceptionOrNull() is IllegalArgumentException)
        }
    }
}
