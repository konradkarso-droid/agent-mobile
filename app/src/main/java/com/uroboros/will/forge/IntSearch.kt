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

    private const val SHIFT = 5
    private val ends = (-SHIFT..SHIFT).flatMap { listOf(End(it, false), End(it, true)) }
    private val probes = listOf(-10, 101, 0, 1, -1, 10, 50, -100, 100, -2, 2, 20)
    fun questions(rows: List<IntExamples.Case>) = probes.asSequence().filter { x -> rows.none { it.input == x } }

    private class Shifts(val low: Int, val high: Int, val plain: Int?) {
        val count get() = maxOf(0, high - low + 1) + if (plain == null) 0 else 1
        fun allows(e: End) = if (e.clamp) e.shift in low..high else e.shift == plain
    }

    /** При одних границах все ключи совпадают. Для каждого множителя
     * получаем допустимый интервал сдвигов с ограничением и единственный
     * возможный сдвиг без него. Само умножение уже выполнено в Int. */
    private fun shifts(rows: List<IntExamples.Case>, factor: Int): Shifts {
        var low = -SHIFT
        var high = SHIFT
        val plain = rows.first().let { it.expected - it.input * factor }
        var exact = plain in -SHIFT..SHIFT
        for ((x, y) in rows) {
            val v = x * factor
            if (v + plain != y) exact = false
            val start = v - SHIFT
            val end = v + SHIFT
            if (start > end) {
                // На разрыве Int положительная часть даёт 100, отрицательная
                // даёт 0. Вычитание в той же разрядности даёт малый сдвиг.
                if (y == 0) low = maxOf(low, Int.MIN_VALUE - v)
                else high = minOf(high, Int.MAX_VALUE - v)
            } else if (y == 0) {
                if (start > 0) return Shifts(1, 0, null)
                if (end > 0) high = minOf(high, -v)
            } else {
                if (end < 100) return Shifts(1, 0, null)
                if (start < 100) low = maxOf(low, 100 - v)
            }
        }
        return Shifts(low, high, plain.takeIf { exact })
    }

    data class Result(
        val meeting: ForgeCore.Meeting<Int, Int>, val chain: IntChain?,
        val comparisons: Int, val skipped: Int, val reserve: Int,
    ) {
        val decision get() = meeting.trial.selection.decision
        val spent get() = meeting.trial.selection.nodes + meeting.trial.evaluations
    }

    fun find(
        rows: List<IntExamples.Case>, budget: Int = ForgeCore.Profile.MOBILE.budget, first: Int? = null, relay: Boolean = true,
        pairCost: Int = 0,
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
        // Встречная сторона получает доказанный отказ одного множителя
        // только в рамках текущих открытых примеров. Бюджет узлов прежний.
        val blocked = if (relay && first != null && exact.size < rows.size) BooleanArray(factors.size) else null
        var skipped = 0
        var comparisons = 0
        val screen = if (exact.isNotEmpty()) null else ForgeCore.Screen.prepare(
            factors.size * right.size, budget - factors.size - right.size, factors.size,
        ) {
            val byFactor = factors.map { shifts(rows, it) }
            ForgeCore.Remaining(byFactor.sumOf { it.count }) { i, j -> byFactor[i].allows(right[j]) }
        }
        // Из оплаченных прямых ключей собираем допустимые сдвиги. На
        // одних границах точного ключа нет. Вычитание намеренно в Int.
        val possibleShifts = if (pairCost > 0 && exact.isNotEmpty() && factors.size <= right.size)
            mutableSetOf<Int>() else null
        val tight = factors.size + right.size + pairCost >= budget
        fun forward(i: Int): List<Int> {
            val key = exact.map { it.input * factors[i] }
            if (possibleShifts != null) {
                val delta = exact[0].expected - key[0]
                if (delta in -SHIFT..SHIFT && exact.indices.all { exact[it].expected - key[it] == delta } &&
                    (!tight || exact.size == rows.size || rows.all { (x, y) ->
                        y in 1..99 || (x * factors[i] + delta).coerceIn(0, 100) == y
                    })) possibleShifts.add(delta)
            }
            return key
        }
        val meeting = ForgeCore.meet(
            factors.size, right.size, ForgeCore.Profile.MOBILE, budget,
            screen = screen,
            // Когда места на пары уже нет, достаточно доказать общий
            // отказ. Иначе сохраняем сверки и порядок прежних квитанций.
            keepEnd = if (possibleShifts == null) null else { j ->
                if (tight) possibleShifts.isNotEmpty() else right[j].shift in possibleShifts
            },
            forward = ::forward,
            backward = { j -> exact.map { it.expected - right[j].shift } },
            accepts = { i, j ->
                if (blocked != null && blocked[i]) {
                    skipped++
                    false
                } else checks.all { row ->
                    comparisons++
                    val v = row.input * factors[i]
                    val end = right[j]
                    val passed = end.apply(v) == row.expected
                    if (!passed && blocked != null) {
                        // На внутреннем входе равенство в ключе уже фиксирует
                        // сдвиг (в том числе при переполнении Int). Остаются
                        // две формы одного ответа, с ограничением и без него.
                        blocked[i] = if (exact.isNotEmpty()) {
                            val raw = v + end.shift
                            (row.expected == 0 && raw > 0) || (row.expected == 100 && raw < 100)
                        } else {
                            // На одних границах проверяем весь диапазон сдвигов.
                            // Если возможно переполнение, этот вывод недопустим.
                            v in (Int.MIN_VALUE + SHIFT)..(Int.MAX_VALUE - SHIFT) &&
                                ((row.expected == 0 && v > SHIFT) || (row.expected == 100 && v < 100 - SHIFT))
                        }
                    }
                    passed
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
        // Если пары и так помещались, экономия на втором индексе не
        // должна отменять более узкий план продолжений. У него сохраняем
        // прежнюю цену до выбора плана, затем остаток доступен полностью.
        val reserve = if (!tight && possibleShifts != null && pick.decision == ForgeCore.Decision.EXHAUSTED)
            right.size - meeting.backward else 0
        return Result(meeting, chain, comparisons, skipped, reserve)
    }
}
