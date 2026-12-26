package com.uroboros.memory.judge.lab

import com.uroboros.memory.judge.lab.AdvanceQueue.Kind
import com.uroboros.memory.judge.lab.AdvanceQueue.PairId

/** Одна неизменная четвёрка текстов одного потока. Поправки касаются только
 * предмета и момента. При смене текста, адресата или автора нужен новый проход.
 * Сохраняются признаки текста, но не право на место в очереди. */
internal class ContextQueue(
    candidates: List<PairId>,
    private val compatible: (Long) -> Boolean,
    private val textGround: (Long) -> Boolean,
) {
    data class Scope(val sameObject: Boolean?, val sameMoment: Boolean?) {
        val confirmed get() = sameObject == true && sameMoment == true
    }
    data class Choice(val ids: List<Long>, val reads: Int, val reused: Int)
    private val rows = candidates.toList()
    private val shapes = mutableMapOf<Long, Boolean>()
    private val grounds = mutableMapOf<Long, Boolean>()

    init {
        require(rows.size in 1..4 && rows.all { it.id > 0 && it.basis == null })
        require(rows.map { it.id }.distinct().size == rows.size)
    }

    fun choose(scope: Map<Long, Scope>): Choice {
        require(scope.keys == rows.map { it.id }.toSet())
        // Даже уже распознанное состояние нуждается в общей привязке.
        // Без подтверждения пара сохраняет обычное место, но не получает бронь.
        val eligible = scope.filterValues { it.confirmed }.keys
        val current = rows.map {
            if (it.kind == Kind.STATE && it.id !in eligible) it.copy(kind = Kind.NOUN) else it
        }
        var reads = 0
        var reused = 0
        val pick = ProbeOrder.choose(current, { id ->
            id in eligible && shapes.getOrPut(id) { compatible(id) }
        }, { 0.5 }) { id ->
            check(id in eligible)
            if (id in grounds) reused++ else reads++
            grounds.getOrPut(id) { textGround(id) }
        }
        return Choice(pick.ids, reads, reused)
    }
}
