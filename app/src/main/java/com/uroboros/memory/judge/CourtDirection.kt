package com.uroboros.memory.judge

import com.uroboros.memory.judge.lab.CourtBoards
import com.uroboros.memory.nav.LemmaDictionary
import com.uroboros.memory.nav.MeaningVectors
import com.uroboros.memory.nav.SemanticFeatures
import java.math.BigDecimal

/**
 * Спектрометр отбирает тему. Даже ближайшее слово может означать
 * противоположное. Знак берём только из независимых числовых наблюдений.
 * Все кэши ограничены одним снимком наблюдателя.
 */
internal class CourtDirection(private val words: LemmaDictionary, private val vectors: MeaningVectors) {
    enum class Relation { OPPOSITE, SAME, ORDERED }
    // Пороги и отрыв от соседних тем пробные. От них зависит только отбор для наблюдения.
    enum class Mode(
        val high: Set<String>, val low: Set<String>, val neutral: List<String>, val minimum: Double,
    ) {
        CHANGE(
            setOf("расти", "повыситься", "увеличиться", "подняться"),
            setOf("падать", "понизиться", "уменьшиться", "опуститься"),
            listOf("измениться", "остаться", "стабилизироваться", "колебаться", "сохраниться", "измерить",
                "восстановиться", "начаться", "закончиться", "удвоиться", "утроиться"),
            0.50
        ),
        LEVEL(
            setOf("теплый", "жаркий", "горячий"), setOf("прохладный", "морозный", "холодный"),
            listOf("мокрый", "сухой", "влажный", "красный", "белый", "черный", "старый", "новый",
                "сладкий", "соленый", "кислый", "горький"),
            0.55
        )
    }

    data class Item(
        val noun: String, val predicate: String, val mode: Mode,
        val unit: String?, val end: BigDecimal?, val start: BigDecimal? = null,
    )

    private val features = SemanticFeatures(vectors, words)
    private val terms = mutableMapOf<String, SemanticFeatures.Word>()
    private val scores = mutableMapOf<Pair<String, Mode>, Boolean>()
    private fun term(s: String) = terms.getOrPut(s) {
        SemanticFeatures.Word(s, s, vectors.vector(s), false, false)
    }
    private fun accepts(item: Item) = scores.getOrPut(item.predicate to item.mode) {
        val w = term(item.predicate)
        fun best(list: Collection<String>) = list.maxOf { features.score(w, term(it)) }
        if (w.vector == null) return@getOrPut false
        val score = maxOf(best(item.mode.high), best(item.mode.low))
        score >= item.mode.minimum && score - best(item.mode.neutral) >= 0.08
    }

    private fun number(s: String) = s.removeSuffix("%").replace(',', '.').toBigDecimal().stripTrailingZeros()

    fun read(text: String): Item? {
        val level = temperature.matchEntire(text)
        val fields = (level ?: change.matchEntire(text) ?: return null).groupValues
        val noun = fields[1]
        val names = words.analyze(noun)
        if (names.none { it.partOfSpeech == "NOUN" && it.lemma == noun && "sing" in it.tags } ||
            names.any { "Name" in it.tags || "Surn" in it.tags || "Geox" in it.tags }) return null
        val lemma = words.analyze(fields[2]).filter {
            "sing" in it.tags && if (level != null) it.partOfSpeech == "ADJF"
                else it.partOfSpeech == "VERB" && "past" in it.tags
        }.map { it.lemma }.distinct().singleOrNull() ?: return null
        if (level != null) return Item(noun, lemma, Mode.LEVEL, "градус", number(fields[3]))
        if (fields[3].isEmpty()) return Item(noun, lemma, Mode.CHANGE, null, null)
        val from = number(fields[3])
        val to = number(fields[4])
        // Неполные единицы не дают нового прогноза. В контроле оставляем
        // такое измерение как запрет, чтобы не подбирать вместо него пятое.
        val unit = if (fields[3].endsWith('%') || fields[4].endsWith('%')) {
            if (!fields[3].endsWith('%') || !fields[4].endsWith('%') || fields[5].isNotEmpty() ||
                from !in BigDecimal.ZERO..hundred || to !in BigDecimal.ZERO..hundred) null else "%"
        } else {
            words.analyze(fields[5]).filter { it.partOfSpeech == "NOUN" }.map { it.lemma }
                .distinct().singleOrNull()?.takeIf { it in units }
        }
        return Item(noun, lemma, Mode.CHANGE, unit, to, from)
    }

    fun match(a: Item?, b: Item?): Pattern? {
        if (a == null || b == null || a.noun != b.noun || a.mode != b.mode || a.unit != b.unit ||
            a.end != null && a.unit == null || b.end != null && b.unit == null ||
            a.predicate == b.predicate || !accepts(a) || !accepts(b)) return null
        return if (a.predicate < b.predicate) Pattern(a, b) else Pattern(b, a)
    }

    class Pattern(private val a: Item, private val b: Item) {
        val key = "измерение-1/${a.mode}/${a.noun}/${a.unit.orEmpty()}/${a.predicate}/${b.predicate}"
        fun relevant(item: Item) = item.noun == a.noun && item.mode == a.mode && item.end != null
        fun side(item: Item) = when (item.predicate) {
            a.predicate -> false
            b.predicate -> true
            else -> null
        }

        // Для известных слов явное противоречие важнее повтора.
        // «Выросла с 20 до 15» не подтверждается ещё одной такой ошибкой.
        private fun contradicts(x: Item, other: Item, higher: Boolean): Boolean {
            val mode = x.mode
            if (mode == Mode.LEVEL) {
                val lowerWord = if (higher) other.predicate else x.predicate
                val higherWord = if (higher) x.predicate else other.predicate
                return (lowerWord in mode.high || lowerWord == "знойный") &&
                    (higherWord in mode.low || higherWord == "ледяной")
            }
            return if (higher) x.predicate in mode.low || x.predicate in falls
                else x.predicate in mode.high || x.predicate in rises
        }

        /** В каждой двойке закрепляем место за словом до сравнения чисел.
         * Сортировка по знаку скрыла бы обмен направлениями на контроле. */
        fun verify(rows: List<Item>, sources: List<String>): Relation? {
            if (rows.size != 4 || sources.size != 4 || sources.distinct().size != 4 ||
                rows.any { !relevant(it) || it.unit == null || it.unit != rows.first().unit ||
                    a.unit != null && a.unit != it.unit }) return null
            val ordered = rows.indices.chunked(2).flatMap { pair -> pair.sortedBy { rows[it].predicate } }
            val items = ordered.map { rows[it] }
            if (items.indices.any { side(items[it]) != (it % 2 == 1) }) return null
            val levels = a.mode == Mode.LEVEL
            fun sign(x: Item, other: Item): Boolean? {
                val reference = (if (levels) other.end else x.start) ?: return null
                val value = x.end ?: return null
                return if (value.compareTo(reference) == 0) null else value > reference
            }
            val facts = items.mapIndexed { i, item ->
                CourtBoards.Fact(i, sign(item, items[i xor 1]) ?: return null, sources[ordered[i]])
            }
            val result = CourtBoards.examine(versions, listOf(0, 1), facts.take(2), facts.drop(2))
            if (result.stop != CourtBoards.Stop.FIT ||
                contradicts(a, b, facts[0].yes) || contradicts(b, a, facts[1].yes)) return null
            // Исходная пара может опровергнуть вывод, но не заменить контроль.
            if (a.end != null && (sign(a, b) != facts[0].yes || sign(b, a) != facts[1].yes)) return null
            if (levels) {
                val left = listOfNotNull(a.end, items[0].end, items[2].end)
                val right = listOfNotNull(b.end, items[1].end, items[3].end)
                if (left.max() >= right.min() && right.max() >= left.min()) return null
                return Relation.ORDERED
            }
            return if (facts[0].yes == facts[1].yes) Relation.SAME else Relation.OPPOSITE
        }
    }

    companion object {
        private const val N = """-?(?:0|[1-9]\d{0,6})(?:[.,]\d{1,4})?"""
        private val temperature = Regex("""([а-я]+) ([а-я]+), ($N) градус(?:а|ов)?""")
        private val change = Regex("""([а-я]+) ([а-я]+)(?: с ($N%?) до ($N%?)(?: ([а-я]+))?)?""")
        private val hundred = BigDecimal(100)
        private val units = setOf("градус", "рубль", "метр", "ватт", "килограмм", "литр", "секунда")
        private val rises = setOf("вырасти", "возрасти", "возрастать", "увеличиваться", "нарастать")
        private val falls = setOf("упасть", "снизиться", "снижаться", "сократиться", "уменьшаться")
        private val versions = listOf("0000", "1111", "0101", "1010").map { CourtBoards.Version(it, it) }
    }
}
