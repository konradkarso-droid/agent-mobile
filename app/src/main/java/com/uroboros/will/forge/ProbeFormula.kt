package com.uroboros.will.forge

/**
 * Строим выражения из двух пар наблюдений. Внутри пары пробуем
 * арифметические шаги IntChain без ограничения диапазона. Две ветви
 * соединяем суммой, произведением или точным отношением в обе стороны.
 * В отличие от выполняемой программы, метод измерения не допускает
 * переполнения. Здесь нет готового выражения или искомых констант.
 */
internal data class ProbeFormula(val left: IntChain.Op, val right: IntChain.Op, val join: Join) {
    enum class Join { ADD, MULTIPLY, DIVIDE, REVERSE_DIVIDE }

    private fun branch(op: IntChain.Op, a: Int, b: Int): Long = when (op) {
        IntChain.Op.ADD -> a.toLong() + b
        IntChain.Op.SUBTRACT -> a.toLong() - b
        IntChain.Op.MULTIPLY -> a.toLong() * b
        IntChain.Op.CLAMP -> error("Ограничение не является арифметической операцией")
    }

    private fun ratio(a: Long, b: Long): Long? =
        if (b == 0L || a % b != 0L) null else a / b

    fun evaluate(a: Int, b: Int, c: Int, d: Int): Long? {
        val x = branch(left, a, b)
        val y = branch(right, c, d)
        return try {
            when (join) {
                Join.ADD -> Math.addExact(x, y)
                Join.MULTIPLY -> Math.multiplyExact(x, y)
                Join.DIVIDE -> ratio(x, y)
                Join.REVERSE_DIVIDE -> ratio(y, x)
            }
        } catch (_: ArithmeticException) { null }
    }

    fun describe(a: String, b: String, c: String, d: String): String {
        fun part(op: IntChain.Op, u: String, v: String) = when (op) {
            IntChain.Op.ADD -> "($u + $v)"
            IntChain.Op.SUBTRACT -> "($u − $v)"
            IntChain.Op.MULTIPLY -> "($u × $v)"
            IntChain.Op.CLAMP -> error("Нет такого шага")
        }
        val x = part(left, a, b)
        val y = part(right, c, d)
        return when (join) {
            Join.ADD -> "$x + $y"
            Join.MULTIPLY -> "$x × $y"
            Join.DIVIDE -> "$x / $y"
            Join.REVERSE_DIVIDE -> "$y / $x"
        }
    }

    companion object {
        private val steps = IntChain.Op.entries.filter { it != IntChain.Op.CLAMP }
        val candidates = steps.flatMap { a -> steps.flatMap { b -> Join.entries.map { ProbeFormula(a, b, it) } } }
    }
}
