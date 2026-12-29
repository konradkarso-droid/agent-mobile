package com.uroboros.will.forge

import java.math.BigInteger

/** Ровно одна целочисленная формула. Обрабатываем только перечисленные операции,
 * без загрузки Python, импорта, вызова кода по имени и преобразования в Kotlin. */
internal object PythonExpression {
    // Объявленные ограничения на работу с длинными числами и глубину разбора.
    private const val BITS = 256
    private const val TOKENS = 160
    private const val DEPTH = 12
    private const val NAME = "[a-zA-Z_][a-zA-Z_0-9]*"
    private val function = Regex(
        """def[ \t]+($NAME)[ \t]*\([ \t]*($NAME)(?:[ \t]*:[ \t]*int)?[ \t]*\)""" +
            """(?:[ \t]*->[ \t]*int)?[ \t]*:[ \t]*(?:\r?\n[ \t]+)?return[ \t]+([^\r\n]+)"""
    )
    private val token = Regex("""$NAME|[0-9]+|//|[+*%(),-]""")
    private val reserved = ("False None True and as assert async await break class continue def del elif else " +
        "except finally for from global if import in is lambda nonlocal not or pass raise return try while " +
        "with yield __debug__ abs min max int").split(" ").toSet()

    fun operation(source: String): ((Int) -> Int?)? {
        if (source.length > ProbePlan.SOURCE_LIMIT) return null
        val (name, parameter, body) = function.matchEntire(source.trimEnd(' ', '\t', '\r', '\n'))?.destructured ?: return null
        if (name in reserved || parameter in reserved) return null
        val parts = mutableListOf<String>()
        var index = 0
        while (index < body.length) {
            if (body[index] == ' ' || body[index] == '\t') { index++; continue }
            if (parts.size == TOKENS) return null
            val part = token.matchAt(body, index) ?: return null
            parts.add(part.value)
            index = part.range.last + 1
        }
        return { input ->
            try {
                Reader(parts, parameter, BigInteger.valueOf(input.toLong())).read()
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }

    private class Reader(val parts: List<String>, val parameter: String, val input: BigInteger) {
        private var position = 0
        private fun next() = requireNotNull(parts.getOrNull(position++))
        private fun bounded(x: BigInteger) = x.also { require(it.abs().bitLength() <= BITS) }

        fun read(): Int {
            val result = expression(0)
            require(position == parts.size && result.bitLength() <= 31)
            return result.toInt()
        }

        private fun expression(depth: Int): BigInteger {
            var n = product(depth)
            while (true) {
                when (parts.getOrNull(position)) {
                    "+" -> { position++; n = bounded(n + product(depth)) }
                    "-" -> { position++; n = bounded(n - product(depth)) }
                    else -> return n
                }
            }
        }

        private fun product(depth: Int): BigInteger {
            var n = atom(depth)
            while (true) {
                val op = parts.getOrNull(position)
                if (op != "*" && op != "//" && op != "%") return n
                position++
                val divisor = atom(depth)
                n = bounded(when (op) {
                    "*" -> n * divisor
                    else -> {
                        require(divisor.signum() != 0)
                        val (q, r) = n.divideAndRemainder(divisor)
                        // Для Python неполное частное округляется вниз, остаток имеет знак делителя.
                        val adjust = r.signum() != 0 && r.signum() != divisor.signum()
                        if (op == "//") { if (adjust) q - BigInteger.ONE else q }
                        else { if (adjust) r + divisor else r }
                    }
                })
            }
        }

        private fun atom(depth: Int): BigInteger {
            require(depth <= DEPTH)
            return when (val word = next()) {
                parameter -> input
                "-" -> -atom(depth + 1)
                "+" -> atom(depth + 1)
                "(" -> expression(depth + 1).also { require(next() == ")") }
                "abs", "min", "max" -> {
                    require(next() == "(")
                    val x = expression(depth + 1)
                    val value = if (word == "abs") x.abs() else {
                        require(next() == ",")
                        val y = expression(depth + 1)
                        if (word == "min") x.min(y) else x.max(y)
                    }
                    require(next() == ")")
                    value
                }
                else -> {
                    require(word.first().isDigit() && (word == "0" || !word.startsWith("0")))
                    bounded(BigInteger(word))
                }
            }
        }
    }
}
