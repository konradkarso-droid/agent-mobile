package com.uroboros.will.forge

/**
 * Конечный набор гипотез телефона. На вход подаются только открытые пары.
 * Нельзя подбирать правило вместо явно сформулированной задачи. Единственность
 * относится к этому набору и не означает, что намерение человека угадано.
 */
internal object IntSearch {
    private val factors = listOf(1, 2, 3, 4, 5, -1, -2, -3)
    private data class End(val shift: Int, val clamp: Boolean) {
        fun apply(middle: Int): Int {
            val value = middle + shift
            return if (clamp) value.coerceIn(0, 100) else value
        }
    }

    private val ends = (-5..5).flatMap { listOf(End(it, false), End(it, true)) }
    private val probes = listOf(-10, 101, 0, 1, -1, 10, 50, -100, 100, -2, 2, 20)
    fun questions(rows: List<IntExamples.Case>) = probes.asSequence().filter { x -> rows.none { it.input == x } }

    data class Result(val meeting: ForgeCore.Meeting<Int, Int>, val chain: IntChain?, val comparisons: Int) {
        val decision get() = meeting.trial.selection.decision
        val spent get() = meeting.trial.selection.nodes + meeting.trial.evaluations
    }

    fun find(
        rows: List<IntExamples.Case>, budget: Int = ForgeCore.Profile.MOBILE.budget, first: Int? = null,
    ): Result {
        require(rows.size in 2..12 && rows.distinctBy { it.input }.size == rows.size)
        // Ноль сразу ограничивает окончания. За пределами диапазона отсекается
        // вся группа с ограничением. После этого выбираем, кому начинать.
        val zero = rows.firstOrNull { it.input == 0 }
        val bounded = rows.all { it.expected in 0..100 }
        val right = ends.filter { (!it.clamp || bounded) && (zero == null || it.apply(0) == zero.expected) }
        // Внутренние значения можно точно прокрутить назад через сдвиг.
        // У границ 0 и 100 после coerceIn прообраз не единственный. Не делаем
        // ложного отсечения, оставляем их для полной проверки каждой встречи.
        val exact = rows.filter { !bounded || it.expected in 1..99 }
        // При ремонте сначала проверяем границы, не вошедшие в ключ встречи.
        // Когда есть две внутренние точки для множителя и сдвига, среди границ
        // начинаем с ошибки исходника. Это подсказка, а не повод снять проверку.
        val checks = if (first == null || exact.isEmpty() || exact.size == rows.size) rows else {
            val edges = rows.filterTo(mutableListOf()) { it.expected == 0 || it.expected == 100 }
            val failed = rows[first]
            if (exact.size >= 2 && edges.remove(failed)) edges.add(0, failed)
            edges + exact
        }
        var comparisons = 0
        val meeting = ForgeCore.meet(
            factors.size, right.size, ForgeCore.Profile.MOBILE, budget,
            forward = { i -> exact.map { it.input * factors[i] } },
            backward = { j -> exact.map { it.expected - right[j].shift } },
            accepts = { i, j ->
                checks.all { row ->
                    comparisons++
                    right[j].apply(row.input * factors[i]) == row.expected
                }
            },
            inputs = questions(rows),
            predict = { i, j, x -> right[j].apply(x * factors[i]) },
        )
        val pick = meeting.trial.selection
        val chain = if (pick.decision == ForgeCore.Decision.UNIQUE) {
            val end = right[pick.picks[1]]
            IntChain.compose(factors[pick.picks[0]], end.shift, end.clamp)
        } else null
        return Result(meeting, chain, comparisons)
    }
}
