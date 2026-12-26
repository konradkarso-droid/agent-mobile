package com.uroboros.will

import com.uroboros.memory.judge.lab.repeatedPeriod

/** Только наблюдение в пределах одного запуска стенда. Сравниваем одинаковые
 * этапы двух полных оборотов. Опоры — ключи действующих проверенных результатов
 * одной задачи, без времени, номеров попыток и текстов ответов. */
internal class CycleEvidence(private val limit: Int) {
    enum class Change { REPEATED, GAIN, LOSS, MIXED }
    data class Reading(val period: Int, val change: Change)
    private data class Point(val phase: String, val facts: Set<String>)
    private val history = mutableListOf<Point>()

    init { require(limit > 0) }

    /** Пропуск нельзя считать ни пустым результатом, ни продолжением
     * предыдущей последовательности. Для другого заказа нужен новый прибор. */
    fun observe(phase: String, confirmed: Set<String>?): Reading? {
        if (phase.isBlank() || confirmed == null || confirmed.any { it.isBlank() }) {
            history.clear()
            return null
        }
        if (history.size == limit) history.removeAt(0)
        history.add(Point(phase, confirmed.toSet()))
        // Под одной подписью может скрываться откат A → Б → A → Б.
        repeatedPeriod(history)?.let { return Reading(it, Change.REPEATED) }
        val period = repeatedPeriod(history.map { it.phase }) ?: return null
        var gain = false
        var loss = false
        for (i in history.size - period until history.size) {
            val before = history[i - period].facts
            val after = history[i].facts
            gain = gain || !before.containsAll(after)
            loss = loss || !after.containsAll(before)
        }
        return Reading(period, when {
            gain && loss -> Change.MIXED
            gain -> Change.GAIN
            else -> Change.LOSS
        })
    }
}
