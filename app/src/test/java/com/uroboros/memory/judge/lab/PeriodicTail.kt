package com.uroboros.memory.judge.lab

/** Кратчайший дважды пройденный отрезок в конце переданного окна.
 * Совпадение описывает прошлое. Оно не даёт права остановить работу. */
internal fun <T> repeatedPeriod(window: List<T>): Int? {
    val end = window.size
    return (1..end / 2).firstOrNull { p ->
        (end - p until end).all { i -> window[i] == window[i - p] }
    }
}

/** На стенде в одном потоке с контролем по порядку. Учитываем смещение
 * незакрытых задач. При разрыве в наблюдениях за ним нельзя сжимать время. */
internal fun <T : Any> nextPhase(known: List<T>, position: Int): T? {
    require(position >= known.size)
    val period = repeatedPeriod(known) ?: return null
    if (period == 1) return null // Постоянную причину уже учитывает LessonHistory.
    return known[known.size - period + (position - known.size) % period]
}
