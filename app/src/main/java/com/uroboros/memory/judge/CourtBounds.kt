package com.uroboros.memory.judge

import com.uroboros.memory.RiskTrigger
import com.uroboros.memory.nav.LemmaDictionary

/** Наблюдаем непересекающиеся множества целых количеств. Четыре
 * совместимо с «не более четырёх». Возраст, вес и время могут быть
 * дробными, поэтому строгие границы для них не округляем до целого. */
internal class CourtBounds(private val words: LemmaDictionary) {
    private data class Range(val from: Int, val to: Int?) {
        fun before(other: Range) = to != null && to < other.from
    }
    private data class Reading(val topic: String, val values: Range)
    private val cache = mutableMapOf<List<String>, Reading?>()
    private fun read(t: List<String>): Reading? {
        if (t !in cache) cache[t] = parse(t)
        return cache[t]
    }

    /** Запятую разрешаем только внутри полного оборота с процентом
     * остатка. Такой ключ нельзя ввести обычным словом. */
    fun remainder(plain: String): List<String>? {
        val (device, percent) = remaining.matchEntire(plain)?.destructured ?: return null
        return listOf(CHARGE, device.substringBefore(' '), percent)
    }

    fun explicit(t: List<String>) = t.first() == CHARGE || t.any { it in comparisons }

    fun compare(x: List<String>, y: List<String>): CourtPhrases.Contrast? {
        val a = read(x) ?: return null
        val b = read(y) ?: return null
        if (a.topic != b.topic) return null
        val (low, high) = when {
            a.values.before(b.values) -> a.values to b.values
            b.values.before(a.values) -> b.values to a.values
            else -> return null
        }
        val key = "границы-1/${a.topic}/${low.from}/${low.to}/${high.from}/${high.to}"
        return CourtPhrases.Contrast(key) { t ->
            val r = read(t)
            when {
                r?.topic != a.topic -> null
                r.values == low -> CourtPhrases.Value.FIRST
                r.values == high -> CourtPhrases.Value.SECOND
                else -> CourtPhrases.Value.OTHER
            }
        }
    }

    private fun noun(s: String) = words.analyze(s).filter {
        it.partOfSpeech == "NOUN" && "Name" !in it.tags && "Surn" !in it.tags
    }.map { it.lemma }.distinct().singleOrNull()

    private fun integer(s: String): Int? {
        s.toIntOrNull()?.let { return it.takeIf { it in 0..999999999 } }
        collective[s]?.let { return it }
        return words.analyze(s).filter { it.partOfSpeech == "NUMR" }
            .mapNotNull { RiskTrigger.wordNumber(it.lemma) }.distinct().singleOrNull()
    }

    private fun parse(t: List<String>): Reading? {
        if (t.size !in 2..9) return null
        if (t.last().endsWith('%')) {
            val n = t.last().dropLast(1).toIntOrNull()?.takeIf { it in 0..100 } ?: return null
            val key = when {
                t.size == 3 && t[0] == CHARGE -> "батарея/${t[1]}"
                t.size == 4 && t[0] in devices && t[1] in listOf("заряжен", "заряжена") && t[2] == "на" ->
                    "батарея/${t[0]}"
                t.size == 4 && t[0] in devices && t[1] in listOf("разрядился", "разрядилась") && t[2] == "до" ->
                    "батарея/${t[0]}"
                t.size == 3 && t[0] == "сейчас" -> noun(t[1])?.let { "сейчас/$it" }
                t.size == 3 && t[1] == "сейчас" -> noun(t[0])?.let { "сейчас/$it" }
                else -> null
            } ?: return null
            return Reading(key, Range(n, n))
        }
        // У кого именно есть предмет. «Нет двух» и «ни у кого»
        // не тождественны нулю у говорящего.
        val holder = when {
            t[0] == "у" && t[1] in owners -> t[1]
            t.size == 4 && t[1] == "у" && t[2] in owners && t[3] == "нет" -> t[2]
            else -> null
        }
        if (holder != null) {
            val none = when {
                t.size != 4 -> null
                t[0] != "у" -> t[0]
                t[2] == "нет" -> t[3]
                t[3] == "нет" -> t[2]
                else -> null
            }
            if (none != null) {
                val thing = noun(none) ?: return null
                return Reading("у/$holder/$thing", Range(0, 0))
            }
            return count("у/$holder", t.drop(2))
        }

        // «В папке пять файлов» / «Папка — три файла».
        // При омонимии вроде «цветов» годится только тот же оборот.
        if (t.size >= 4 && (t[0] == "в" || t[1] == "—")) {
            val container = noun(if (t[0] == "в") t[1] else t[0]) ?: return null
            return count("в/$container", t.drop(2))
        }
        return null
    }

    private fun count(subject: String, tail: List<String>): Reading? {
        if (tail.size !in 2..4) return null
        val unit = tail.last()
        val name = noun(unit) ?: if (words.analyze(unit).any { it.partOfSpeech == "NOUN" }) "=$unit" else return null
        val amount = tail[tail.lastIndex - 1]
        val n = integer(amount) ?: return null
        val prefix = tail.dropLast(2)
        if (amount in collective && name !in people) return null
        val interval = when (prefix) {
            emptyList<String>() -> Range(n, n)
            listOf("не", "больше"), listOf("не", "более"), listOf("максимум") -> Range(0, n)
            listOf("не", "меньше"), listOf("не", "менее"), listOf("минимум") -> Range(n, null)
            listOf("больше"), listOf("более") -> if (name in discrete) Range(n + 1, null) else return null
            listOf("меньше"), listOf("менее") -> if (n > 0 && name in discrete) Range(0, n - 1) else return null
            else -> return null
        }
        return Reading("$subject/$name", interval)
    }

    companion object {
        private const val CHARGE = "#остаток"
        private val devices = setOf("батарея", "аккумулятор")
        private val remaining = Regex("""(батарея почти села|аккумулятор почти сел), осталось ((?:0|[1-9]\d?|100)%)""")
        private val owners = setOf("меня", "тебя")
        private val comparisons = setOf("больше", "более", "меньше", "менее", "минимум", "максимум")
        private val collective = mapOf("двое" to 2, "трое" to 3, "четверо" to 4, "пятеро" to 5)
        private val people = setOf("ребенок", "человек", "брат", "друг", "сотрудник", "пассажир", "ученик")
        private val discrete = setOf("ребенок", "задача", "ошибка", "файл", "папка", "запись", "коробка", "копия")
    }
}
