package com.uroboros.will.forge

/**
 * Ищем опровержения сразу нескольких допущений о цепочке. Меняем только
 * одно условие за раз. Наблюдатель каждый раз начинает с исходного состояния
 * и работает только на данных. Не вызываем рабочие действия и не выдаём допуск.
 */
internal object SequenceProbe {
    enum class Change { SWAP, OMIT, REPEAT }
    data class Edit(val kind: Change, val index: Int) {
        fun <S> apply(steps: List<S>) = steps.toMutableList().apply {
            when (kind) {
                Change.SWAP -> add(index, removeAt(index + 1))
                Change.OMIT -> removeAt(index)
                Change.REPEAT -> add(index, get(index))
            }
        }
    }

    data class Witness<I, O>(val edit: Edit, val input: I, val before: O, val after: O)
    data class Report<I, O>(val found: List<Witness<I, O>>, val spent: Int, val cut: Boolean, val unknown: Int)

    /** Не более одного свидетельства на вид изменения. Одинаковые ответы
     * на выбранных входах никогда не дают права выкинуть или переставить шаг. */
    fun <S, I : Any, O : Any> inspect(
        steps: List<S>, inputs: List<I>, kinds: Set<Change>,
        budget: Int = ForgeCore.Profile.MOBILE.budget,
        relevant: (Edit) -> Boolean = { true },
        observe: (List<S>, I) -> O?
    ): Report<I, O> {
        require(budget in 0..ForgeCore.Profile.MOBILE.budget)
        var spent = 0
        var unknown = 0
        val found = linkedMapOf<Change, Witness<I, O>>()
        fun finish(cut: Boolean) = Report(found.values.toList(), spent, cut, unknown)
        if (steps.isEmpty() || inputs.isEmpty() || kinds.isEmpty()) return finish(false)
        if (steps.size > budget) return finish(true)
        val edits = steps.indices.flatMap { i ->
            kinds.mapNotNull { kind ->
                if (kind == Change.SWAP && i == steps.lastIndex) null else Edit(kind, i).takeIf(relevant)
            }
        }
        if (edits.isEmpty()) return finish(false)
        val possible = edits.map { it.kind }.toSet()
        for (input in inputs) {
            if (spent >= budget) return finish(true)
            spent++
            val before = observe(steps, input)
            if (before == null) { unknown++; continue }
            for (edit in edits) {
                if (edit.kind in found) continue
                if (spent >= budget) return finish(true)
                spent++
                val changed = edit.apply(steps)
                val after = observe(changed, input)
                if (after == null) { unknown++; continue }
                if (before == after) continue
                // Перепроверяем обе стороны. Обрыв пары не считается свидетельством.
                if (budget - spent < 2) return finish(true)
                spent += 2
                val repeatBefore = observe(steps, input)
                val repeatAfter = observe(changed, input)
                if (before != repeatBefore || after != repeatAfter) { unknown++; continue }
                found[edit.kind] = Witness(edit, input, before, after)
                if (found.keys.containsAll(possible)) return finish(false)
            }
        }
        return finish(false)
    }
}
