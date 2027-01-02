package com.uroboros.will.forge

/**
 * Ищем постоянную на одной стороне пар, которую не принимает другая.
 * Только выборы, явно приведённые в этой же просьбе. Успех сборки,
 * порядок показа и собственная подсказка выбором владельца не считаются.
 */
internal object StepPreference {
    val size = 3..12
    data class Choice(val kept: IntChain, val declined: IntChain)
    data class Hint(val option: Int?, val rule: String?, val alternatives: Int)

    private data class Expr(val text: String, val read: (List<Int>) -> Long)

    // Два действия над числами до 999 помещаются в Long.
    private fun label(op: String, a: Expr, b: Expr) =
        if (op == "min" || op == "max") "$op(" + a.text + ", " + b.text + ")"
        else "(" + a.text + " $op " + b.text + ")"

    private fun combine(op: String, a: Expr, b: Expr) = Expr(label(op, a, b)) {
        val x = a.read(it)
        val y = b.read(it)
        when (op) {
            "+" -> x + y
            "-" -> x - y
            "*" -> x * y
            "min" -> minOf(x, y)
            else -> maxOf(x, y)
        }
    }

    private fun expressions() = sequence {
        val leaves = listOf(Expr("a") { it[0].toLong() }, Expr("b") { it[1].toLong() },
            Expr("0") { 0L }, Expr("1") { 1L })
        val ops = listOf("+", "-", "*", "min", "max")
        yieldAll(leaves)
        val pairs = mutableListOf<Expr>()
        for (x in leaves) for (y in leaves) for (op in ops)
            if (op == "-" || x.text <= y.text) pairs.add(combine(op, x, y))
        yieldAll(pairs)
        for (x in pairs) for (y in leaves) {
            for (op in ops) yield(combine(op, x, y))
            yield(combine("-", y, x))
        }
    }

    private fun fields(chain: IntChain): List<Int>? {
        if (chain.steps.size != 2 || chain.steps.any { it.op != IntChain.Op.ADD }) return null
        return chain.steps.map { it.n }
    }

    /** Минимум три разных итога, ещё один оставляем для проверки.
     * При расхождении правил или неполном переборе победителя нет. */
    fun suggest(history: List<Choice>, options: List<IntChain>, budget: Int = 1500): Hint? {
        if (history.size !in size || options.size != 2) return null
        val seen = mutableSetOf<Pair<Int, Int>>()
        fun pair(a: IntChain, b: IntChain): Pair<List<Int>, List<Int>>? {
            val result = a.affineAfter() ?: return null
            if (result != b.affineAfter() || !seen.add(result) || a.steps == b.steps) return null
            return (fields(a) ?: return null) to (fields(b) ?: return null)
        }
        val test = pair(options[0], options[1]) ?: return null
        // При смене направления сдвига прежняя поправка может сменить
        // знак, а предпочтение автора — измениться независимо от неё.
        // Сначала проверяем всю историю, включая повторы и чужие итоги.
        fun direction(row: Pair<List<Int>, List<Int>>) = row.first.sum().compareTo(0)
        val rows = history.map { pair(it.kept, it.declined) ?: return null }
            .filter { direction(it) == direction(test) }
        if (rows.size !in size) return null
        var votes = 0
        var first: String? = null
        var count = 0
        for ((index, expr) in expressions().withIndex()) {
            if (index >= budget) return null
            val yes = expr.read(rows.first().first)
            val no = expr.read(rows.first().second)
            if (yes == no) continue
            for (value in listOf(yes, no)) {
                val keep = value == yes
                if (!rows.all { (a, b) ->
                    (expr.read(a) == value) == keep && (expr.read(b) == value) != keep
                }) continue
                count++
                val left = expr.read(test.first) == value
                val right = expr.read(test.second) == value
                votes = votes or when {
                    left == right -> 4
                    left == keep -> 1
                    else -> 2
                }
                if (first == null) first = expr.text + (if (keep) " = " else " ≠ ") + value
            }
        }
        val index = when (votes) { 1 -> 0; 2 -> 1; else -> null }
        return Hint(index, first.takeIf { index != null }, count)
    }
}
