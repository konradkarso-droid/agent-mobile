package com.uroboros.will.forge

/**
 * Вместе с одним прогнозом для x считаем участок, где ответ имеет вид
 * value + slope * (вход − x). У границ Int и ограничений участок обрезаем.
 * За его пределы формулу не продолжаем, даже если итоговый наклон нулевой.
 */
internal class IntRegions(private val rows: List<IntExamples.Case>) {
    internal class Line(private val x: Int) {
        var value = x
            private set
        var slope = 1L
            private set
        private var left = x.toLong() - Int.MIN_VALUE
        private var right = Int.MAX_VALUE.toLong() - x
        val range get() = (x - left).toInt()..(x + right).toInt()

        // Оба расстояния неотрицательны. При убывании низ и верх меняются местами.
        private fun restrict(low: Int, high: Int) {
            if (slope == 0L) return
            val down = value.toLong() - low
            val up = high.toLong() - value
            left = minOf(left, if (slope > 0) down / slope else up / -slope)
            right = minOf(right, if (slope > 0) up / slope else down / -slope)
            if (left == 0L && right == 0L) slope = 0L
        }

        fun apply(step: IntChain.Step) {
            if (step.op == IntChain.Op.CLAMP) {
                when {
                    value <= step.n -> { restrict(Int.MIN_VALUE, step.n); slope = 0L }
                    value >= step.high -> { restrict(step.high, Int.MAX_VALUE); slope = 0L }
                    else -> restrict(step.n, step.high)
                }
                value = step.apply(value)
                return
            }
            // На участке хотя бы из двух точек наклон по модулю не больше
            // размаха Int. Произведение с одним Int помещается в Long.
            if (step.op == IntChain.Op.MULTIPLY) slope *= step.n
            value = step.apply(value)
            // Переполнение в самом x уже учтено. Оставляем ту же ветвь переноса.
            restrict(Int.MIN_VALUE, Int.MAX_VALUE)
        }
    }

    private val lines = mutableListOf<Line>()

    private val plateaus = mutableMapOf<List<IntFragment>, MutableList<Line>>()

    fun known(path: List<IntFragment>, x: Int): Int? {
        val line = plateaus[path]?.firstOrNull { x in it.range } ?: return null
        lines += line
        return line.value
    }

    fun predict(path: List<IntFragment>, x: Int): Int {
        val line = Line(x)
        for (part in path) for (step in part.chain.steps) line.apply(step)
        if (line.slope == 0L && line.range.first != line.range.last)
            plateaus.getOrPut(path) { mutableListOf() } += line
        lines += line
        return line.value
    }

    // resolve возвращается за следующим входом лишь после равных ответов
    // ВСЕХ вариантов. Если бюджет кончился на полпути, участок не принимаем.
    fun questions() = sequence {
        val covered = mutableListOf<IntRange>()
        var saved = 0
        for (x in IntSearch.questions(rows)) {
            if (covered.any { x in it }) {
                saved++
                continue
            }
            lines.clear()
            yield(x)
            val same = lines.size > 1 && lines.all {
                it.slope == lines.first().slope && it.value == lines.first().value
            }
            covered += if (same) lines.maxOf { it.range.first }..lines.minOf { it.range.last } else x..x
        }
        // Прежняя очередь исчерпана. За каждый пропуск можно проверить
        // ещё один вход. Само совпадение не доказывает тождество программ.
        if (saved == 0) return@sequence
        val edges = covered.flatMap { listOf(it.last + 1L, it.first - 1L) }
        for (edge in edges.distinct().sortedByDescending { kotlin.math.abs(it) }) {
            if (edge !in Int.MIN_VALUE..Int.MAX_VALUE) continue
            val x = edge.toInt()
            if (covered.any { x in it } || rows.any { it.input == x }) continue
            lines.clear()
            yield(x)
            if (--saved == 0) break
        }
    }
}
