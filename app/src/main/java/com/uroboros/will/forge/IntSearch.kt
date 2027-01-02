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

    // На одних границах shifts доказал точный состав, а оба ключа
    // встречи пусты. На ±(2*SHIFT+1) диапазоны разных множителей не
    // пересекаются. Выбираем знак, при котором первое правило даёт
    // внутренний ответ. Две формы одной прямой различаются на другом знаке.
    private fun edgeQuestion(
        screen: ForgeCore.Screen?, ends: List<End>, rows: List<IntExamples.Case>, budget: Int,
        accepts: (Int, Int) -> Boolean, predict: (Int, Int, Int) -> Int,
    ): ForgeCore.Meeting<Int, Int>? {
        val review = screen?.review ?: return null
        val live = review.required - review.excluded
        if (live < 2 || review.cost + 4 > budget) return null
        val fromInput = factors.size <= ends.size
        val options = buildList {
            if (fromInput) {
                for (j in ends.indices) for (i in factors.indices)
                    if (screen.possible(i, j)) add(listOf(i, j))
            } else {
                for (i in factors.indices) for (j in ends.indices)
                    if (screen.possible(i, j)) add(listOf(i, j))
            }
        }
        if (options.size != live) return null
        val (i, j) = options.first()
        val (k, l) = options.last()
        val sameLine = i == k && ends[j].shift == ends[l].shift
        val distance = 2 * SHIFT + 1
        val x = if ((factors[i] > 0) != sameLine) distance else -distance
        if (rows.any { it.input == x }) return null
        return ForgeCore.confirmedQuestion(options, review, fromInput, budget, accepts,
            questions(rows), x, predict)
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
        require(budget in 0..ForgeCore.Profile.MOBILE.budget)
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
        val possibleShifts = if (exact.isNotEmpty() && factors.size <= right.size)
            mutableMapOf<Int, List<Int>>() else null
        val tight = factors.size + right.size + pairCost >= budget
        var matchingStarts = 0
        var viable = false
        fun forward(i: Int): List<Int> {
            val key = exact.map { it.input * factors[i] }
            if (possibleShifts != null) {
                val delta = exact[0].expected - key[0]
                if (delta in -SHIFT..SHIFT && exact.indices.all { exact[it].expected - key[it] == delta }) {
                    possibleShifts[delta] = key
                    matchingStarts++
                    // При выходе за диапазон уже все строки вошли в ключ.
                    if (!viable) viable = exact.size == rows.size || rows.all { (x, y) ->
                        y in 1..99 || (x * factors[i] + delta).coerceIn(0, 100) == y
                    }
                }
            }
            return key
        }
        // При нескольких началах с одним сдвигом (в том числе после
        // переполнения) ключ общий, но в индексе остаются все множители.
        // Отказ на границе одного начала не исключает другое.
        fun grouped() = viable && bounded && matchingStarts > 1
        val accepts: (Int, Int) -> Boolean = { i, j ->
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
        }
        val predict = { i: Int, j: Int, x: Int -> right[j].apply(x * factors[i]) }
        val meeting = edgeQuestion(screen, right, rows, budget, accepts, predict) ?: ForgeCore.meet(
            factors.size, right.size, ForgeCore.Profile.MOBILE, budget,
            screen = screen,
            // Когда места на пары уже нет, достаточно доказать общий
            // отказ. Иначе сохраняем сверки и порядок прежних квитанций.
            keepEnd = { j ->
                when {
                    possibleShifts == null -> true
                    pairCost > 0 && tight && !viable -> false
                    grouped() || pairCost > 0 && !tight -> right[j].shift in possibleShifts
                    else -> true
                }
            },
            endKey = { j -> if (grouped()) possibleShifts?.get(right[j].shift) else null },
            forward = ::forward,
            backward = { j -> exact.map { it.expected - right[j].shift } },
            accepts = accepts,
            inputs = questions(rows),
            predict = predict,
        )
        val pick = meeting.trial.selection
        val chain = if (pick.decision == ForgeCore.Decision.UNIQUE) {
            val end = right[pick.picks[1]]
            IntChain.compose(factors[pick.picks[0]], end.shift, end.clamp)
        } else null
        // Если пары и так помещались, экономия на втором индексе не
        // должна отменять более узкий план продолжений. У него сохраняем
        // прежнюю цену до выбора плана, затем остаток доступен полностью.
        val reserve = if (pairCost > 0 && !tight && possibleShifts != null && pick.decision == ForgeCore.Decision.EXHAUSTED)
            right.size - meeting.backward else 0
        return Result(meeting, chain, comparisons, skipped, reserve)
    }
}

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

        // Пара может участвовать в нескольких тройках. Уточняем только
        // копию, не сужая участок для соседних продолжений.
        fun then(part: IntFragment) = Line(x).also {
            it.left = left
            it.right = right
            it.value = value
            it.slope = slope
            for (step in part.chain.steps) it.apply(step)
        }

        fun apply(step: IntChain.Step) {
            if (step.op == IntChain.Op.CLAMP) {
                when {
                    value <= step.n -> {
                        restrict(Int.MIN_VALUE, step.n)
                        slope = 0L
                    }
                    value >= step.high -> {
                        restrict(step.high, Int.MAX_VALUE)
                        slope = 0L
                    }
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

    // Значение на открытом примере вычислено в ходе проверки тройки.
    // Для следующего входа годится только тот же путь и его постоянный
    // участок. Вопросом эта проверка не была, поэтому lines не меняем.
    fun record(path: List<IntFragment>, line: Line) {
        if (path.size == 3 && line.slope == 0L && line.range.first != line.range.last)
            plateaus.getOrPut(path) { mutableListOf() } += line
    }

    fun known(path: List<IntFragment>, x: Int): Int? {
        val line = plateaus[path]?.firstOrNull { x in it.range } ?: return null
        lines += line
        return line.value
    }

    fun predict(path: List<IntFragment>, x: Int): Int {
        val line = Line(x)
        for (part in path) for (step in part.chain.steps) line.apply(step)
        record(path, line)
        lines += line
        return line.value
    }

    // resolve возвращается за следующим входом лишь после равных ответов
    // всех вариантов. Если бюджет кончился на полпути, участок не принимаем.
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
        // Начинаем с внешних границ, где возможен перенос Int.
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
