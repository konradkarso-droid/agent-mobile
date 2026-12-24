package com.uroboros.memory.judge

import com.uroboros.memory.nav.LemmaDictionary

/** Наблюдаем один и тот же оборот автора в одном разговоре.
 * «Мы» остаётся самостоятельным обозначением группы, её состав
 * неизвестен. Год внутри сообщения не заменяет дату наблюдения.
 */
internal class CourtRoles(private val words: LemmaDictionary) {
    private data class Fact(val frame: String, val value: String)
    private val cache = mutableMapOf<List<String>, Fact?>()
    private fun read(t: List<String>): Fact? {
        if (t !in cache) cache[t] = parse(t)
        return cache[t]
    }

    fun compare(x: List<String>, y: List<String>): CourtPhrases.Contrast? {
        val a = read(x) ?: return null
        val b = read(y) ?: return null
        if (a.frame != b.frame || a.value == b.value) return null
        // «По средам» совместимо с «только по средам».
        if (a.frame.startsWith("день/") && a.value.substringAfter('/') == b.value.substringAfter('/')) return null
        val (first, second) = listOf(a.value, b.value).sorted()
        return CourtPhrases.Contrast("обстоятельство-1/${a.frame}/$first/$second") { t ->
            val f = read(t)
            if (f?.frame != a.frame) null else when (f.value) {
                first -> CourtPhrases.Value.FIRST
                second -> CourtPhrases.Value.SECOND
                else -> CourtPhrases.Value.OTHER
            }
        }
    }

    private fun noun(s: String) = words.analyze(s).any { it.partOfSpeech == "NOUN" }
    private fun past(actor: String, verb: String) = actor in actors && words.analyze(verb).any {
        it.partOfSpeech == "VERB" && "past" in it.tags && (if (actor == "мы") "plur" else "sing") in it.tags
    }

    private fun parse(t: List<String>): Fact? {
        if (t.size !in 4..9) return null
        if (t.size == 5 && t[2] == "в" && t[4] == "году" && year.matches(t[3]) && past(t[0], t[1]))
            return Fact("год/${t[0]}/${t[1]}", t[3])

        if (t.size in 5..6 && t.take(4) == listOf("мы", "с", "тобой", "знакомы")) {
            val n = if (t.size == 5) 1 else t[4].toIntOrNull()?.takeIf { it > 0 } ?: return null
            val form = when {
                n % 100 in 11..14 -> 2
                n % 10 == 1 -> 0
                n % 10 in 2..4 -> 1
                else -> 2
            }
            val months = when (t.last()) {
                yearForms[form] -> n * 12L
                monthForms[form] -> n.toLong()
                else -> return null
            }
            return Fact("знакомство/мы с тобой/месяцы", months.toString())
        }

        // Переносится весь оборот «о чём». Слова «я», «ты», «мы»
        // никогда не подменяют друг друга.
        if (t.size in 4..5) {
            val front = t[0] in about
            val i = if (front) 0 else t.size - 2
            if (t[i] in about && noun(t[i + 1])) {
                val core = if (front) t.drop(2) else t.dropLast(2)
                if (core.size == 3 && core[1] != "не" || !past(core.first(), core.last())) return null
                return Fact("тема/${core.first()}/${core.last()}/${t[i + 1]}", if (core.size == 3) "нет" else "да")
            }
        }

        if (t[t.lastIndex - 1] != "по" || t.last() !in days) return null
        val only = t[t.lastIndex - 2] == "только"
        val frame = t.dropLast(if (only) 3 else 2)
        if (frame.size !in listOf(3, 5) || frame[frame.lastIndex - 1] != "у" ||
            frame.last() !in owners || !noun(frame[0])) return null
        if (frame.size == 5 && (frame[1] != "по" || !noun(frame[2]))) return null
        return Fact("день/" + frame.joinToString(" "), "$only/${t.last()}")
    }

    companion object {
        private val actors = setOf("я", "ты", "мы")
        private val owners = setOf("меня", "тебя")
        private val about = setOf("о", "об", "обо")
        private val year = Regex("[1-9][0-9]{3}")
        private val yearForms = listOf("год", "года", "лет")
        private val monthForms = listOf("месяц", "месяца", "месяцев")
        private val days = setOf("понедельникам", "вторникам", "средам", "четвергам",
            "пятницам", "субботам", "воскресеньям")
    }
}
