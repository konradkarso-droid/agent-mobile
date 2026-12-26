package com.uroboros.memory.judge.lab

import com.uroboros.memory.judge.lab.PredicateStudy.Line
import com.uroboros.memory.nav.LemmaDictionary
import com.uroboros.util.TextFold
import java.math.BigDecimal

/** Какое конкретное расхождение можно проверить на втором месте очереди.
 * Стенд отдельно задаёт отнесённость к одному объекту и моменту. Даже
 * одинаковая подпись измерения не подтверждает это тождество. */
internal class PairGround(private val words: LemmaDictionary) {
    enum class Basis { STATE, PROPERTY, RANGE }
    private val states = PredicateStudy(words)
    private val property = Regex("""([а-я]+) ([а-я]+)[.!]?""")
    private val quantity = Regex(
        """([а-я]+) (?:(ровно|меньше|больше|не меньше|не больше) )?([0-9]{1,9}(?:[.,][0-9]{1,4})?) (кг|г|см|мм|м|л|мл)\.?"""
    )

    fun predict(a: Line, b: Line, sameMoment: Boolean?, sameObject: Boolean?): Basis? {
        if (a.stream != b.stream || sameMoment != true || sameObject != true) return null
        if (a.text.length > 1500 || b.text.length > 1500) return null
        if (states.pick(a, b, true) == PredicateStudy.Pick.CANDIDATE) return Basis.STATE
        val x = TextFold.fold(a.text)
        val y = TextFold.fold(b.text)
        val first = quantity.matchEntire(x)
        val second = quantity.matchEntire(y)
        if (first != null && second != null) {
            val (what, op, n, unit) = first.destructured
            val (other, relation, m, scale) = second.destructured
            if (what != other || unit != scale || !subject(what)) return null
            val left = bounds(op, n.replace(',', '.').toBigDecimal())
            val right = bounds(relation, m.replace(',', '.').toBigDecimal())
            if (left.before(right) || right.before(left)) return Basis.RANGE
            return null
        }
        val (noun, firstWord) = property.matchEntire(x)?.destructured ?: return null
        val (other, secondWord) = property.matchEntire(y)?.destructured ?: return null
        if (noun != other || !subject(noun)) return null
        val (plain, negative) = listOf(firstWord, secondWord).sortedBy { it.length }
        if (plain.startsWith("не") || negative != "не$plain") return null
        val lemma = adjective(plain) ?: return null
        return Basis.PROPERTY.takeIf { adjective(negative) == "не$lemma" }
    }

    // В мобильном словаре у нарицательных нет полного падежа.
    // Берём только единственное число в точном написании леммы.
    private fun subject(word: String) = words.analyze(word).any {
        it.partOfSpeech == "NOUN" && it.lemma == word && "sing" in it.tags &&
            it.tags.none { tag -> tag in setOf("Name", "Surn", "Patr", "Geox") }
    }

    private fun adjective(word: String) = words.analyze(word)
        .filter { it.partOfSpeech == "ADJS" && "sing" in it.tags }
        .map { it.lemma }.distinct().singleOrNull()

    private data class Interval(val low: BigDecimal?, val high: BigDecimal?, val strict: Boolean) {
        fun before(other: Interval): Boolean {
            if (high == null || other.low == null) return false
            val order = high.compareTo(other.low)
            return order < 0 || (order == 0 && (strict || other.strict))
        }
    }

    private fun bounds(op: String, n: BigDecimal) = when (op) {
        "меньше", "не больше" -> Interval(null, n, op == "меньше")
        "больше", "не меньше" -> Interval(n, null, op == "больше")
        "", "ровно" -> Interval(n, n, false)
        else -> error("Неизвестная граница")
    }
}
