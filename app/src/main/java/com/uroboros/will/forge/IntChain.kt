package com.uroboros.will.forge

/**
 * Последовательность над одним Int. Читаем каждую часть целиком, в порядке
 * упоминания. Условия, ссылки на исходное число во втором шаге и пропуски
 * требуют уточнения. В Kotlin попадают только разобранные целые и операции.
 * До четырёх шагов на функцию и три цифры на число.
 */
internal class IntChain private constructor(val steps: List<Step>) {
    enum class Op { ADD, SUBTRACT, MULTIPLY, CLAMP }

    data class Step(val op: Op, val n: Int, val high: Int = n) {
        fun describe() = when (op) {
            Op.ADD -> "прибавить $n"
            Op.SUBTRACT -> "вычесть $n"
            Op.MULTIPLY -> "умножить на $n"
            Op.CLAMP -> "ограничить от $n до $high"
        }

        fun render(previous: String) = when (op) {
            Op.ADD -> "($previous + $n)"
            Op.SUBTRACT -> "($previous - $n)"
            Op.MULTIPLY -> "($previous * $n)"
            Op.CLAMP -> "$previous.coerceIn($n, $high)"
        }

        // Примеры считаем по шагам до записи Kotlin. Расставленные скобки и
        // приоритет операций независимо проверяет существующий IntExamples.
        fun apply(x: Int) = when (op) {
            Op.ADD -> x + n
            Op.SUBTRACT -> x - n
            Op.MULTIPLY -> x * n
            Op.CLAMP -> x.coerceIn(n, high)
        }
    }

    val description get() = steps.joinToString(" → ") { it.describe() }
    val code get() = "fun transform(n: Int): Int = " + expression("n")
    fun expression(parameter: String) = steps.fold(parameter) { expr, step -> step.render(expr) }

    fun program() = ExampleSearch.Program("n", "Int", description, intOperation = ::apply, expression = ::expression)

    fun individual() = steps.map { IntChain(listOf(it)) }
    fun apply(input: Int) = steps.fold(input) { value, step -> step.apply(value) }

    /** Для сложения, вычитания и умножения на константу всю связку
     * определяют коэффициенты a*x+b с тем же переполнением Int, что у Kotlin.
     * При любом ограничении диапазона это доказательство неприменимо. */
    fun affineAfter(vararg prefix: IntChain): Pair<Int, Int>? {
        var a = 1
        var b = 0
        for (step in prefix.flatMap { it.steps } + steps) {
            when (step.op) {
                Op.CLAMP -> return null
                Op.MULTIPLY -> a *= step.n
                Op.ADD, Op.SUBTRACT -> Unit
            }
            b = step.apply(b)
        }
        return a to b
    }

    /** На каждом шаге храним границы, включающие все возможные значения.
     * Если на отрезке возможен перенос Int, возвращаем полный диапазон.
     * Совпадение двух широких диапазонов ещё не означает равенства функций.
     * Доказательство даёт только сжатие до единственного значения. */
    fun fixedResult(): Int? {
        var low = Int.MIN_VALUE
        var high = Int.MAX_VALUE
        for (step in steps) {
            if (low != high && step.op != Op.CLAMP) {
                val line = IntRegions.Line(low).also { it.apply(step) }
                if (line.range.last < high) {
                    low = Int.MIN_VALUE
                    high = Int.MAX_VALUE
                    continue
                }
            }
            val a = step.apply(low)
            val b = step.apply(high)
            low = minOf(a, b)
            high = maxOf(a, b)
        }
        return low.takeIf { it == high }
    }

    // Между двумя ограничениями весь участок имеет вид a*x+b. Сохраняем
    // каждую границу и порядок участков. Шаги выбранного плана не меняются.
    private data class Block(val scale: Int, val offset: Int, val clamp: Step?)
    private fun blocks(): List<Block> = buildList {
        var start = 0
        for (i in 0..steps.size) {
            val step = steps.getOrNull(i)
            if (step != null && step.op != Op.CLAMP) continue
            val (scale, offset) = checkNotNull(IntChain(steps.subList(start, i)).affineAfter())
            add(Block(scale, offset, step))
            start = i + 1
        }
    }

    sealed class Comparison {
        object Equal : Comparison()
        data class Different(val input: Int, val left: Int, val right: Int) : Comparison()
        object Unknown : Comparison()
    }

    /** Каждый участок Line учитывает перенос Int и границы coerceIn.
     * Равенство на всём пересечении следует из равенства значения и наклона.
     * На единственной точке наклон не важен. Пропускать промежутки нельзя. */
    fun compareResult(other: IntChain, budget: Int = ForgeCore.Profile.MOBILE.budget): Comparison {
        require(budget in 1..ForgeCore.Profile.MOBILE.budget)
        if (steps == other.steps) return Comparison.Equal
        val affine = affineAfter()
        if (affine != null && affine == other.affineAfter()) return Comparison.Equal
        val constant = fixedResult()
        if (constant != null && constant == other.fixedResult()) return Comparison.Equal

        fun difference(x: Int): Comparison.Different? {
            val left = apply(x)
            val right = other.apply(x)
            return if (left == right) null else Comparison.Different(x, left, right)
        }
        // Сначала ищем простой пример для уточнения. Совпадение на пробах
        // само по себе никогда не считается доказательством.
        for (x in listOf(0, 1, -1, Int.MAX_VALUE, Int.MIN_VALUE)) difference(x)?.let { return it }
        val l = blocks()
        val r = other.blocks()
        if (l == r) return Comparison.Equal
        // y = factor*x. Выбираем множитель с меньшим числом нулей
        // на конце двоичной записи. Тогда любой из двух коэффициентов
        // делится на ту же степень двойки. Порядок вариантов не влияет на y.
        val factor = minOf(l.first().scale, r.first().scale,
            compareBy<Int>({ it.countTrailingZeroBits() }, { kotlin.math.abs(it.toLong()) }, { it }))
        if (factor == 0) return Comparison.Equal // оба постоянны, вход 0 уже проверен
        val shift = factor.countTrailingZeroBits()
        val stride = 1L shl shift
        val inverse = inverseOdd(factor ushr shift)
        fun witness(y: Int) = difference((y ushr shift) * inverse) ?: Comparison.Unknown
        // Для первого блока нужен множитель k, дающий k*y = scale*x.
        // Умножение на обратную нечётную часть оставляет точное кратное
        // шага. Знаковый сдвиг выбирает малый коэффициент без лишних
        // переносов. Остальные блоки уже работают на собственных входах.
        fun project(parts: List<Block>) = buildList {
            for ((i, part) in parts.withIndex()) {
                val k = if (i == 0) (part.scale * inverse) shr shift else part.scale
                if (k != 1) add(Step(Op.MULTIPLY, k))
                if (part.offset != 0) add(Step(Op.ADD, part.offset))
                if (part.clamp != null) add(part.clamp)
            }
        }
        val lhs = project(l)
        val rhs = project(r)
        fun line(ops: List<Step>, y: Int) = IntRegions.Line(y).also { row -> ops.forEach(row::apply) }
        var y = Int.MIN_VALUE
        repeat(budget) {
            val left = line(lhs, y)
            val right = line(rhs, y)
            if (left.value != right.value) return witness(y)
            val end = minOf(left.range.last, right.range.last).toLong()
            if (y + stride <= end && left.slope != right.slope) return witness((y + stride).toInt())
            val next = y + ((end - y) / stride + 1) * stride
            if (next > Int.MAX_VALUE) return Comparison.Equal
            y = next.toInt()
        }
        return Comparison.Unknown
    }

    /** Верхняя граница |выхода| для любого входа по модулю не больше
     * bound. Перенос в Int не увеличивает модуль, а ограничение может
     * поднять его до ближайшего к нулю конца отрезка. */
    fun magnitude(bound: Long): Long = steps.fold(bound) { limit, step ->
        val n = kotlin.math.abs(step.n.toLong())
        val next = when (step.op) {
            Op.MULTIPLY -> limit * n
            Op.ADD, Op.SUBTRACT -> limit + n
            Op.CLAMP -> maxOf(limit, kotlin.math.abs(step.apply(0).toLong()))
        }
        minOf(next, -Int.MIN_VALUE.toLong())
    }

    /** После умножения на ноль или сжатия до точки вход больше не влияет
     * на результат. Остаток вычисляем в Int, включая ограничение на краю. */
    fun constantOutput(): Int? {
        val reset = steps.indexOfLast { (it.op == Op.MULTIPLY && it.n == 0) ||
            (it.op == Op.CLAMP && it.n == it.high) }
        if (reset < 0) return null
        return steps.drop(reset).fold(0) { value, step -> step.apply(value) }
    }

    /** Внутри интервала последнее ограничение не могло изменить значение.
     * Равенство верно только на этом выходе, для склейки программ не годится. */
    fun beforeClamp(output: Int): Pair<Int, Int>? {
        val last = steps.last()
        if (last.op != Op.CLAMP || output <= last.n || output >= last.high) return null
        return IntChain(steps.dropLast(1)).affineAfter()
    }

    /** Заведомо невозможные входы последнего ограничения. Для нижней
     * границы исключаем только n < a*x+b <= MAX, для верхней только
     * MIN <= a*x+b < high. При возможном переносе Int вывод не делаем. */
    fun excludedAtBoundary(output: Int): LongRange {
        val last = steps.last()
        if (last.op != Op.CLAMP || last.n == last.high) return LongRange.EMPTY
        val low = if (output == last.n) output + 1L else Int.MIN_VALUE.toLong()
        val high = if (output == last.high) output - 1L else Int.MAX_VALUE.toLong()
        if (output != last.n && output != last.high) return LongRange.EMPTY
        val (factor, shift) = IntChain(steps.dropLast(1)).affineAfter() ?: return LongRange.EMPTY
        if (factor == 0) return LongRange.EMPTY // constantOutput уже проверен
        // ceil(u / d) = -floor(-u / d), d > 0. При отрицательном
        // множителе меняются знак и порядок концов отрезка.
        val d = kotlin.math.abs(factor.toLong())
        val left = if (factor > 0) low - shift else shift - high
        val right = if (factor > 0) high - shift else shift - low
        return -((-left).floorDiv(d))..right.floorDiv(d)
    }

    fun examples(): FirstDraft.Preset {
        fun example(x: Int) = "$x → " + apply(x)
        val inputs = if (steps.any { it.op == Op.CLAMP }) listOf(3, 0, -1000, 1000) else listOf(3, 0)
        return FirstDraft.Preset(inputs.joinToString(", ", transform = ::example), example(CONTROL_INPUT), code)
    }

    companion object {
        /** Для a*x+b после удаления общих степеней двойки остаётся нечётный
         * множитель. Находим обратный в арифметике Int. При каждом уточнении
         * ошибка 1−a*x возводится в квадрат. Из одного верного младшего бита
         * за пять шагов получаем 32. Старшие разряды, потерянные при умножении
         * на степень двойки, не участвуют в ключе, сохраняем все их варианты. */
        fun inverseOdd(a: Int): Int {
            var x = 1
            repeat(5) { x *= 2 - a * x }
            return x
        }

        const val CONTROL_INPUT = -7
        private val lead = setOf("в", "кузнице", "кузница", "мне", "бы", "такую", "такая", "я", "хочу",
            "нужна", "напиши", "создай", "сделай", "функция", "функцию", "которая", "чтобы", "пожалуйста",
            "простую", "простая", "сначала", "сперва", "kotlin")
        private val separator = Regex("""(?:, ?| )(?:а затем |а потом |затем |потом |после этого |и затем |и потом |и )""")
        private val spaces = Regex("""\s+""")
        private val digits = Regex("""-?(?:0|[1-9][0-9]{0,2})""")
        private val names = listOf("ноль", "один", "два", "три", "четыре", "пять", "шесть",
            "семь", "восемь", "девять", "десять")
        private fun number(s: String) = if (digits.matches(s)) s.toInt()
            else names.indexOf(s).takeIf { it >= 0 }

        private fun step(part: String, first: Boolean): Step? {
            val verb = part.substringBefore(' ')
            val rest = part.substringAfter(' ', "")
            val subject = if (first) listOf("целое число", "число") else listOf("результат", "его")
            val arg = subject.firstOrNull { rest.startsWith("$it ") }?.let { rest.removePrefix("$it ") } ?: rest
            return when (verb) {
                "удвой", "удвоить", "удваивает", "удваивала" -> {
                    if (rest.isNotEmpty() && rest !in subject) return null
                    Step(Op.MULTIPLY, 2)
                }
                "прибавь", "прибавить", "прибавляет", "прибавляла",
                "добавь", "добавить", "добавляет", "добавляла" ->
                    Step(Op.ADD, number(arg.removePrefix(if (first) "к числу " else "к результату ")) ?: return null)
                "вычти", "вычесть", "вычитает", "вычитала" ->
                    Step(Op.SUBTRACT, number(arg.removePrefix(if (first) "из числа " else "из результата ")) ?: return null)
                "умножь", "умножить", "умножает", "умножала" -> {
                    if (!arg.startsWith("на ")) return null
                    Step(Op.MULTIPLY, number(arg.removePrefix("на ")) ?: return null)
                }
                "ограничь", "ограничить", "ограничивает", "ограничивала" -> {
                    val range = arg.removePrefix("диапазоном ").removePrefix("в диапазоне ")
                    if (!range.startsWith("от ") || " до " !in range) return null
                    val low = number(range.substringAfter("от ").substringBefore(" до ")) ?: return null
                    val high = number(range.substringAfter(" до ")) ?: return null
                    if (low >= high) return null
                    Step(Op.CLAMP, low, high)
                }
                else -> null
            }
        }

        fun compose(factor: Int, shift: Int, clamp: Boolean): IntChain {
            val steps = mutableListOf<Step>()
            if (factor != 1) steps += Step(Op.MULTIPLY, factor)
            if (shift > 0) steps += Step(Op.ADD, shift)
            if (shift < 0) steps += Step(Op.SUBTRACT, -shift)
            if (clamp) steps += Step(Op.CLAMP, 0, 100)
            if (steps.isEmpty()) steps += Step(Op.MULTIPLY, 1)
            return IntChain(steps)
        }

        fun forChecks(goal: String) = read(goal, 1..limit)

        fun segment(goal: String) = read(goal, 1..4)?.let(::IntChain)

        fun parse(goal: String) = read(goal, 2..4)?.let(::IntChain)

        // Объявленный предел на длину явной цепочки. Один шаг — одно
        // распознанное действие. Лимиты на текст задачи и файла действуют отдельно.
        val limit = ForgeCore.Profile.MOBILE.budget
        fun tooLong(goal: String) = goal.length > limit && read(goal, (limit + 1)..goal.length) != null
        fun longExamples(goal: String) = read(goal, 5..limit)?.let(::IntChain)?.examples()

        fun split(goal: String): List<IntChain>? {
            val steps = read(goal, 5..limit) ?: return null
            val result = mutableListOf<IntChain>()
            var start = 0
            // Минимум частей по 2–4 действия. Сохраняем место для всех следующих
            // частей. Приоритет у ограничения диапазона, затем у ровного деления.
            for (remaining in (steps.size + 3) / 4 downTo 1) {
                val left = steps.size - start
                val length = (2..4).filter { left - it in 2 * (remaining - 1)..4 * (remaining - 1) }
                    .minWith(compareBy<Int> { steps[start + it - 1].op != Op.CLAMP }
                        .thenBy { kotlin.math.abs(left - remaining * it) })
                result += IntChain(steps.subList(start, start + length))
                start += length
            }
            return result
        }

        private fun read(goal: String, size: IntRange): List<Step>? {
            val text = goal.trim().lowercase().replace('−', '-').replace(spaces, " ")
                .removeSuffix(".").removeSuffix("!")
            val start = text.split(' ').dropWhile { it.removeSuffix(",") in lead }.joinToString(" ")
            val parts = separator.replace(start, ",").split(',', limit = size.last + 1)
            if (parts.size !in size) return null
            return parts.mapIndexed { i, part -> step(part.trim(), i == 0) ?: return null }
        }
    }
}
