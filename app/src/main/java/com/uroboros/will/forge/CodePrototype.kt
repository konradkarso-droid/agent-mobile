package com.uroboros.will.forge

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * L1. Экспериментальная оценка направления вектора, без переноса порогов
 * прямого судьи памяти. Масштаб при косинусном сравнении сокращается.
 * Совпадение формы, паспорта или направления не является проверкой поведения.
 */
internal object CodePrototype {
    const val LAYER = 2
    const val TOKENS = 16
    const val FORMAT = "forge-repair-v1/output-mean/$LAYER/$TOKENS/q8"
    const val MAX_WIDTH = 16384

    data class Signal(val model: String, val values: ByteArray)
    data class Draft(val text: String?, val signal: Signal? = null, val reason: String? = null)
    data class Pattern(
        val model: String, val signature: String, val shape: String, val lexical: String,
        val vector: ByteArray,
    )
    data class Example(val run: String, val pattern: Pattern, val compiled: Boolean)
    data class Match(val previous: Example, val cosine: Double, val sameShape: Boolean, val sameLexical: Boolean)

    /** Для разобранной пары чистых функций достаточно формы операций и
     * позиции изменённой константы. Вектор модели и нативный разбор не нужны.
     * Только prepare получает внешний вход без преобразования. Для finish
     * перенос по одной функции потерял бы зависимость от первой части. */
    data class ProbeKey(val plan: String, val fragment: String? = null)

    private val literals = Regex("""'[^']'|-?[0-9]+""")
    fun probeKey(revision: String, line: Int, plan: String, current: String): ProbeKey {
        val expected = plan.lines()[line]
        val same = literals.replace(current, "#") == literals.replace(expected, "#")
        val slot = if (same) {
            literals.findAll(expected).zip(literals.findAll(current)).withIndex()
                .singleOrNull { it.value.first.value != it.value.second.value }?.index
        } else null
        val whole = ForgeIntake.checklistRef("probes-1/$revision/$line/$slot/" + literals.replace(plan, "#"))
        val textEdit = !same && expected.startsWith("private fun prepare(text: String)")
        if (line != 2 || (slot == null && !textEdit)) return ProbeKey(whole)

        // Сохраняем знак множителя. Он может поменять местами концы диапазона.
        // Для строк сохраняем порядок и имена операций с обеих сторон правки.
        fun shape(expression: String) = literals.replace(expression) {
            when (it.value.first()) {
                '-' -> "-#"
                '\'' -> "'#'"
                else -> "#"
            }
        }
        val fragment = ForgeIntake.checklistRef("prepare-1/$revision/$slot/" +
            shape(current) + "\n" + shape(expected))
        return ProbeKey(whole, fragment)
    }

    /** Только после разбора обеих цепочек. Оставляем порядок операций,
     * места правок, равенство и порядок чисел во всём исходнике и копии.
     * Ноль и единицы меняют действие умножения. Для символов важны
     * повторяемость и категория, например регистр или пробел. */
    fun pairShape(scope: String, source: List<String>, target: List<String>): String {
        val both = (source + target).joinToString("\n")
        val numbers = pairLiteral.findAll(both).mapNotNull { it.value.toIntOrNull() }
            .distinct().sorted().withIndex().associate { it.value to it.index }
        val chars = mutableMapOf<String, Int>()
        val pattern = pairLiteral.replace(both) { match ->
            val literal = match.value
            val n = literal.toIntOrNull()
            when {
                literal.startsWith("'") -> "'#${literal[1].category}/${chars.getOrPut(literal) { chars.size }}'"
                n == null || n in -1..1 -> literal
                else -> (if (n < 0) "-#" else "#") + numbers.getValue(n)
            }
        }
        return ForgeIntake.checklistRef("pair-shape-1/$scope/$pattern")
    }

    private val pairLiteral = Regex("""'[^'\\]'|(?<![\p{L}0-9_])-?[0-9]+""")

    fun quantize(mean: FloatArray): ByteArray? {
        if (mean.size !in 1..MAX_WIDTH || mean.any { !it.isFinite() }) return null
        val peak = mean.maxOf { abs(it) }
        if (peak == 0f) return null
        return ByteArray(mean.size) { (mean[it] / peak * 127).roundToInt().toByte() }
    }

    private fun cosine(a: ByteArray, b: ByteArray): Double? {
        if (a.size != b.size || a.size !in 1..MAX_WIDTH) return null
        var dot = 0L
        var aa = 0L
        var bb = 0L
        for (i in a.indices) {
            val x = a[i].toInt()
            val y = b[i].toInt()
            if (x == -128 || y == -128) return null
            dot += x * y
            aa += x * x
            bb += y * y
        }
        if (aa == 0L || bb == 0L) return null
        return dot / sqrt(aa.toDouble() * bb)
    }

    /** Источник, версия проекта и формат уже отобраны хранилищем.
     * Равенство лучших оценок оставляет вопрос открытым. */
    fun nearest(query: Pattern, prior: Sequence<Example>): Match? {
        if (query.signature.isBlank() || query.model.isBlank()) return null
        var best: Match? = null
        var tie = false
        for (example in prior) {
            val other = example.pattern
            if (other.model != query.model || other.signature != query.signature) continue
            val score = cosine(query.vector, other.vector) ?: continue
            val current = best
            if (current == null || score > current.cosine) {
                best = Match(example, score, query.shape == other.shape, query.lexical == other.lexical)
                tie = false
            } else if (score == current.cosine) tie = true
        }
        return best.takeUnless { tie }
    }
}
