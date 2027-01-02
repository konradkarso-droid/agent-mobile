package com.uroboros.will.forge

/**
 * Ищем дополнительный вход для проверки скрытого ограничения прямой.
 * Сторону выбираем по результатам учебных задач. Числа для ответа
 * сообщает человек. Произвольное точечное исключение проба может пропустить.
 */
internal object BoundaryProbe {
    enum class Rule { LEFT, RIGHT, SMALLER, LARGER, ACROSS }

    private data class Span(val low: Int, val high: Int, val slope: Int, val first: Int) {
        // Объявленный масштаб поиска. Две дополнительные десятичные позиции
        // за первым круглым числом вне примеров. Не выходим за Int в расчёте.
        val edge get() = maxOf(kotlin.math.abs(low.toLong()), kotlin.math.abs(high.toLong()),
            kotlin.math.abs(first.toLong()))
        fun radius(): Long {
            var scale = 1L
            while (scale <= edge) scale *= 10
            return scale * 100
        }

        fun positive(rule: Rule) = when (rule) {
            Rule.LEFT -> false
            Rule.RIGHT -> true
            Rule.SMALLER -> slope < 0
            Rule.LARGER -> slope > 0
            Rule.ACROSS -> first.toLong() * 2 <= low.toLong() + high
        }
    }

    private data class Trial(val span: Span, val shift: Int, val floor: Boolean, val bound: Int)
    fun study(series: ProbeCuriosity.Series): ProbeCuriosity.Finding<Rule>? {
        fun sample(a: Int, b: Int, start: Int, floor: Boolean, bound: Int) =
            Trial(Span(start, start + 10, a, IntChain.CONTROL_INPUT), b, floor, bound)
        val rows = listOf(sample(7, 36, 2, false, 500), sample(9, -11, -25, true, -300),
            sample(-8, 24, 3, true, -400))
        val fresh = listOf(sample(-11, 13, -30, false, 700), sample(17, 3, 5, false, 900))
        return series.run("Контроль. С какой стороны искать скрытое ограничение?",
            rows.map { listOf(it) }, fresh, Rule.entries, { it.span.first },
            { row, rule -> row.span.radius().toInt() * if (row.span.positive(rule)) 1 else -1 },
            { when (it) {
                Rule.LEFT -> "меньший вход"
                Rule.RIGHT -> "больший вход"
                Rule.SMALLER -> "меньший результат"
                Rule.LARGER -> "больший результат"
                Rule.ACROSS -> "другая сторона относительно первой проверки"
            } }) { row, x, left ->
            if (left < 2) return@run ProbeResearch.Measurement(null, 0, true)
            val line = IntChain.compose(row.span.slope, row.shift, false)
            fun limit(y: Int) = if (row.floor) maxOf(row.bound, y) else minOf(row.bound, y)
            val y = line.apply(x)
            if (limit(y) == y) return@run ProbeResearch.Measurement(false, 2)
            if (left < 4) return@run ProbeResearch.Measurement(null, 2, true)
            val again = IntExamples.operation(line.code)?.invoke(x)
            ProbeResearch.Measurement(again == y && limit(again) != again, 4)
        }
    }

    // В диалоге до одиннадцати открытых пар. Сохраняем прежний порядок.
    fun first(rows: List<IntExamples.Case>) =
        (IntChain.CONTROL_INPUT..5).first { x -> rows.none { it.input == x } }

    /** Первая точка обязательна. Остальные можно передать в том же ответе.
     * Ремонт, подбор по фрагментам и контроль заказчика сюда не попадают. */
    fun extra(result: ExampleSearch.Result, rows: List<IntExamples.Case>, first: Int): List<Int> {
        val chain = result.construction ?: return emptyList()
        val rule = SequenceReview.controlRule() ?: return emptyList()
        if (rows.size !in 3..10 || rows.any { it.input == first }) return emptyList()
        val (a, b) = chain.affineAfter() ?: return emptyList()
        if (a == 0) return emptyList()
        val span = Span(rows.minOf { it.input }, rows.maxOf { it.input }, a, first)
        val run = IntExamples.operation(chain.code) ?: return emptyList()
        val left = ForgeCore.Profile.MOBILE.budget - result.spent
        val count = minOf(11 - rows.size, left / 3, 2)
        if (count < 1) return emptyList()
        // Проверяем прямую по коэффициентам, по шагам и по её записи.
        // Если на дальнем входе возможен перенос, уменьшаем масштаб.
        var radius = span.radius()
        while (radius > span.edge) {
            if (radius <= Int.MAX_VALUE && radius * kotlin.math.abs(a.toLong()) +
                kotlin.math.abs(b.toLong()) <= Int.MAX_VALUE) break
            radius /= 10
        }
        if (radius <= span.edge) return emptyList()
        val x = radius.toInt() * if (span.positive(rule)) 1 else -1
        val points = listOf(x, -x).take(count)
        return points.takeIf { inputs -> inputs.all {
            val exact = (a.toLong() * it + b).toInt()
            chain.apply(it) == exact && run(it) == exact
        } }.orEmpty()
    }
}
