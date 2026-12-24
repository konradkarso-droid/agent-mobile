package com.uroboros.memory.judge

import com.uroboros.memory.RiskTrigger
import com.uroboros.memory.nav.ChoiceTrace
import com.uroboros.memory.nav.LemmaDictionary
import com.uroboros.memory.nav.PersonForm

/**
 * Различие двух коротких утверждений, за которым можно наблюдать.
 * Одинаковые части остаются в ключе. Один и тот же разбор применяется
 * к спору, первым наблюдениям и контролю. Наличие двух вариантов
 * не доказывает противоречия и не устанавливает, какой из них верен.
 */
internal class CourtPhrases(private val words: LemmaDictionary) {
    // null вместо Value означает другой предмет. OTHER означает третье
    // значение на том же месте. Его нельзя молча обойти ради удобной пары.
    enum class Value(val sign: Boolean?) { FIRST(false), SECOND(true), OTHER(null) }
    class Contrast(val key: String, val read: (List<String>) -> Value?)

    private val bounds = CourtBounds(words)
    private val sense = CourtSense(words)

    fun tokens(plain: String): List<String>? {
        if (", " in plain) (bounds.remainder(plain) ?: sense.annotated(plain))?.let { return it }
        val raw = plain.removeSuffix("!").split(' ')
        if (raw.size !in 2..10) return null
        val tokens = raw.map {
            val suffix = amount.matchEntire(it)?.groupValues?.get(1)
            when {
                suffix != null -> it.removeSuffix(suffix).replace(',', '.')
                    .toBigDecimal().stripTrailingZeros().toPlainString() + suffix
                word.matches(it) || scale.matches(it) || it == "—" -> it
                else -> return null
            }
        }
        return arrange(counted(tokens))
    }

    /** Перемещаем целый оборот при явном подлежащем. «Не» остаётся
     * при своём сказуемом. Перестановка участников, свободная сортировка
     * и восстановление пропущенного лица здесь недопустимы. */
    private fun arrange(t: List<String>): List<String> {
        fun predicate(s: List<String>): Boolean {
            if (s.size != 1 && !(s.size == 2 && s.first() == "не")) return false
            return words.analyze(s.last()).any { it.partOfSpeech in predicates && "impr" !in it.tags }
        }
        fun noun(s: String) = words.analyze(s).any { it.partOfSpeech == "NOUN" }
        fun adjective(s: String) = words.analyze(s).any { it.partOfSpeech == "ADJF" }

        // «Я с тобой согласен», «В городе я живу». Целое дополнение
        // состоит из предлога и одного слова. Отрицание перед предлогом
        // не перемещается.
        if (t.size in 4..5) {
            val head = t.indexOfFirst { it == "я" || it == "ты" }
            val prep = when (head) {
                0 -> 1
                2 -> 0
                else -> -1
            }
            if (prep >= 0 && t[prep] in prepositions && predicate(t.drop(3))) {
                val obj = t[prep + 1]
                if (obj in objects || noun(obj) || latin.matches(obj))
                    return listOf(t[head]) + t.drop(3) + t.subList(prep, prep + 2)
            }
        }
        // «Твой юмор мне не нравится». Местоимение в дательном падеже
        // задаёт того, кто оценивает. Оно остаётся частью ключа.
        if (t.last() in likes) {
            val who = t.indexOfFirst { it == "мне" || it == "тебе" }
            if (who in 1..2 && (who == 1 || adjective(t[0])) && noun(t[who - 1]) &&
                predicate(t.drop(who + 1))) return t.drop(who) + t.take(who)
        }
        // Для цвета известна узкая форма «синего цвета». Обладатель
        // может быть выражен словом «мой» либо оборотом «у меня».
        val end = t.lastIndex - (if (t.last() == "цвета") 1 else 0)
        if (end < 1) return t
        val colour = words.analyze(t[end]).filter { it.partOfSpeech == "ADJF" }
            .map { it.lemma }.distinct().singleOrNull() ?: return t
        if (!ChoiceTrace.isColourLemma(colour)) return t
        val before = t.take(if (t[end - 1] == "—") end - 1 else end)
        val possessive = when (before.takeLast(2)) {
            listOf("у", "меня") -> "мой"
            listOf("у", "тебя") -> "твой"
            else -> null
        }
        // Разрешено только название свойства. «Автомобиль у меня»
        // может означать временное нахождение чужой вещи.
        val subject = if (possessive != null && before.getOrNull(before.size - 3) == "цвет")
            listOf(possessive) + before.dropLast(2) else before
        return if (subject.isNotEmpty() && noun(subject.last())) subject + colour else t
    }

    /** Числа словами объединяются только перед существительным. Форма
     * существительного нужна дальше для встречной сверки. */
    private fun counted(t: List<String>): List<String> {
        val out = mutableListOf<String>()
        var i = 0
        while (i < t.size) {
            val first = t[i]
            val spoken = RiskTrigger.wordNumber(first)
            val n = spoken ?: first.toIntOrNull()
            if (n != null) {
                val next = t.getOrNull(i + 1)?.let(RiskTrigger::wordNumber)
                val compound = spoken != null && n in 20..90 && n % 10 == 0 && next != null && next in 1..9
                val at = i + if (compound) 2 else 1
                val count = if (compound) n + checkNotNull(next) else n
                val unit = t.getOrNull(at)
                if (unit != null && words.analyze(unit).any { it.partOfSpeech == "NOUN" }) {
                    if (out.lastOrNull() == "в" && count in 1..11 && (unit == "утра" || unit == "вечера")) {
                        out.add("@" + (if (unit == "вечера") count + 12 else count))
                    } else {
                        out.add(count.toString())
                        out.add(unit)
                    }
                    i = at + 1
                    continue
                }
            }
            out.add(first)
            i++
        }
        return out
    }

    private val polarity = CourtPolarity(words)
    private val links = CourtLinks(words)
    private val roles = CourtRoles(words)

    fun compare(x: List<String>, y: List<String>): Contrast? =
        if (x == y || sense.equivalent(x, y)) null
        else if (bounds.explicit(x) || bounds.explicit(y)) bounds.compare(x, y)
        else literal(x, y) ?: polarity.compare(x, y) ?: bounds.compare(x, y)
            ?: links.compare(x, y) ?: roles.compare(x, y) ?: paraphrase(x, y)

    private fun paraphrase(x: List<String>, y: List<String>): Contrast? {
        val a = sense.read(x) ?: return null
        val b = sense.read(y) ?: return null
        if (a.frame != b.frame || a.value == b.value) return null
        return choice("пересказ-1/${a.frame}", a.value, b.value) { t ->
            sense.read(t)?.takeIf { it.frame == a.frame }?.value
        }
    }

    private fun literal(x: List<String>, y: List<String>): Contrast? {
        if (x.any { it in ambiguous } || y.any { it in ambiguous }) return null
        fun people(t: List<String>) = t.filter { it in PersonForm.FIRST_PRONOUNS || it in PersonForm.SECOND_PRONOUNS }
        if (people(x) != people(y)) return null
        if (x.size != y.size) return if (x.size < y.size) negation(x, y) else negation(y, x)
        val numbers = x.indices.filter { amount.matches(x[it]) || amount.matches(y[it]) }
        if (numbers.size > 1) return null
        val i = numbers.singleOrNull()
        if (i != null && i < x.lastIndex && (isNoun(x[i + 1]) || isNoun(y[i + 1]))) {
            // Общий счёт предметов требует целых чисел. Доли и проценты
            // допускаем при дословном совпадении остальных частей.
            if (x[i].toIntOrNull() != null && y[i].toIntOrNull() != null) return quantity(x, y, i)
            if (x[i + 1] != y[i + 1]) return null
        }
        val pos = x.indices.singleOrNull { x[it] != y[it] } ?: return null
        if (pos == 0 || !x.indices.any { j -> j != pos && words.analyze(x[j]).any {
                it.partOfSpeech == "NOUN" || it.partOfSpeech == "VERB" } }) return null
        val type = category(x, pos) ?: return null
        if (type != category(y, pos)) return null
        val frame = x.toMutableList().apply { set(pos, "_") }.joinToString(" ")
        return choice("слово/$frame", x[pos], y[pos]) { t ->
            if (t.size == x.size && x.indices.all { it == pos || x[it] == t[it] }) t[pos] else null
        }
    }

    private fun choice(frame: String, a: String, b: String, read: (List<String>) -> String?): Contrast {
        val (first, second) = listOf(a, b).sorted()
        return Contrast("$frame/$first/$second") { t ->
            when (read(t)) {
                null -> null
                first -> Value.FIRST
                second -> Value.SECOND
                else -> Value.OTHER
            }
        }
    }

    private fun isNoun(s: String) = words.analyze(s).any { it.partOfSpeech == "NOUN" }

    // Кэш живёт только в одном ограниченном снимке CourtWitness. Одно
    // слово при разных числах может иметь разные допустимые разборы.
    private val unitForms = mutableMapOf<Pair<Int, String>, Set<String>>()

    /** «Часов» допускает и «час», и «часы». Только одна общая начальная
     * форма для двух исходных количеств даёт предмет наблюдения. */
    private fun quantity(x: List<String>, y: List<String>, i: Int): Contrast? {
        val pos = i + 1
        fun units(t: List<String>): Set<String> {
            val n = t[i].toIntOrNull() ?: return emptySet()
            val plural = n % 100 in 11..14 || n % 10 !in 1..4
            val singular = n % 10 == 1 && n % 100 != 11
            return unitForms.getOrPut(n to t[pos]) {
                words.analyze(t[pos]).filter {
                    it.partOfSpeech == "NOUN" && "Name" !in it.tags && "Surn" !in it.tags &&
                        (!plural || "plur" in it.tags) && (!singular || "sing" in it.tags)
                }.map { it.lemma }.toSet()
            }
        }
        fun same(t: List<String>) = t.size == x.size && x.indices.all { it == pos || it == i || x[it] == t[it] }
        if (x[i] == y[i] || !same(y)) return null
        val unit = units(x).intersect(units(y)).singleOrNull() ?: return null
        val frame = x.toMutableList().apply { set(i, "_"); set(pos, unit) }.joinToString(" ")
        return choice("количество/$frame", x[i], y[i]) { t ->
            if (same(t) && unit in units(t)) t[i] else null
        }
    }

    private fun negation(short: List<String>, long: List<String>): Contrast? {
        val no = long.indices.singleOrNull { long[it] == "не" } ?: return null
        if (no == 0 || no >= long.lastIndex || "не" in short ||
            words.analyze(long[no + 1]).none { it.partOfSpeech in predicates }) return null
        val key = when {
            long.filterIndexed { i, _ -> i != no } == short -> "отрицание"
            no == long.lastIndex - 1 && short.last() == long.last() -> {
                val a = short.dropLast(1)
                val b = long.take(no)
                val same = (b.size >= 3 && b.takeLast(2) == listOf("так", "и") && b.dropLast(2) == a) ||
                    (b.size >= 2 && b.last() in listOf("еще", "пока") &&
                     b.dropLast(1) == (if (a.lastOrNull() == "уже") a.dropLast(1) else a))
                if (!same) return null
                "стадия/" + short.joinToString(" ")
            }
            else -> return null
        }
        return Contrast("$key/" + long.joinToString(" ")) { t ->
            when (t) {
                short -> Value.SECOND
                long -> Value.FIRST
                else -> null
            }
        }
    }

    private fun category(t: List<String>, pos: Int): String? {
        val value = t[pos]
        amount.matchEntire(value)?.let { return "число/" + it.groupValues[1] }
        if (latin.matches(value)) return "латиница"
        if (scale.matches(value)) return "размер/" + value.last()
        if (value.startsWith('@')) return "час"
        val variants = words.analyze(value)
        if (pos == t.lastIndex && t[pos - 1] in naming &&
            variants.any { "Name" in it.tags && "nomn" in it.tags }) return "имя"
        if (variants.any { "Name" in it.tags || "Surn" in it.tags || "Patr" in it.tags }) return null
        if (ChoiceTrace.isColourLemma(value)) return "цвет"
        if (t.size == 2 && words.analyze(t.first()).any { it.partOfSpeech == "NOUN" && it.lemma == t.first() } &&
            variants.any { it.partOfSpeech == "ADJF" && "sing" in it.tags }) return "признак"
        return variants.map { it.partOfSpeech }.filter { it in descriptors }.distinct().singleOrNull()
    }

    companion object {
        private val amount = Regex("""(?:0|[1-9]\d{0,8})(?:[.,]\d{1,5})?(%?)""")
        private val word = Regex("[а-яa-z]+")
        private val latin = Regex("[a-z]{2,30}")
        private val scale = Regex("[1-9][0-9]{0,4}[bmk]")
        private val predicates = setOf("VERB", "ADJS", "PRTS")
        private val descriptors = setOf("ADJF", "NOUN", "ADJS")
        private val prepositions = setOf("в", "на", "с", "со", "по", "о", "об", "из")
        private val objects = setOf("мной", "мною", "тобой", "тобою", "мне", "тебе")
        private val likes = setOf("нравится", "нравятся", "понравился", "понравилась", "понравилось", "понравились")
        private val naming = setOf("зовут", "имя", "кличке")
        private val ambiguous = setOf("он", "она", "они", "оно", "вы", "мы", "это", "вчера",
            "сегодня", "завтра", "сейчас", "здесь", "там", "или", "если", "бы", "возможно", "может")
    }
}
