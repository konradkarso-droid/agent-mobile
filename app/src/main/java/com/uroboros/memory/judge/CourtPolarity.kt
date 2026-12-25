package com.uroboros.memory.judge

import com.uroboros.memory.nav.LemmaDictionary

/**
 * Наблюдаем две формы сообщения об одном предмете. Провал одной
 * попытки не означает, что результат так и не получен. Пара может
 * относиться к разным запускам и сама по себе не даёт вердикта.
 */
internal class CourtPolarity(private val words: LemmaDictionary) {
    private data class Fact(val frame: String, val yes: Boolean)
    private val cache = mutableMapOf<List<String>, Fact?>()

    private fun fact(t: List<String>): Fact? {
        if (t !in cache) cache[t] = parse(t)
        return cache[t]
    }

    fun compare(x: List<String>, y: List<String>): CourtPhrases.Contrast? {
        val a = fact(x) ?: return null
        val b = fact(y) ?: return null
        if (a.frame != b.frame || a.yes == b.yes) return null
        return CourtPhrases.Contrast("полярность-1/${a.frame}") { t ->
            val reading = fact(t)
            when {
                reading?.frame != a.frame -> null
                reading.yes -> CourtPhrases.Value.SECOND
                else -> CourtPhrases.Value.FIRST
            }
        }
    }

    private fun noun(s: String) = words.analyze(s).any { it.partOfSpeech == "NOUN" }
    private fun lemma(s: String, pos: String) = words.analyze(s)
        .filter { it.partOfSpeech == pos && "impr" !in it.tags }.map { it.lemma }.distinct().singleOrNull()

    private fun parse(t: List<String>): Fact? {
        if (t.size !in 2..6) return null
        tests(t)?.let { return it }
        val subject = t.first()
        val last = t.last()
        val personal = subject == "я" || subject == "ты"
        if (!personal && !noun(subject)) return null

        // «Я никогда не был женат». Участник и форма признака
        // сохраняются. «Не всегда» и «сейчас не» сюда не относятся.
        if (personal && lemma(last, "ADJS") != null) {
            val value = when (t.subList(1, t.lastIndex)) {
                emptyList<String>() -> true
                listOf("никогда", "не", "был"), listOf("никогда", "не", "была") -> false
                else -> return null
            }
            return Fact("признак/$subject/$last", value)
        }

        // «Сразу» уточняет время события. «Не сразу» не отрицает событие.
        // У отрицательного варианта «не» должно стоять перед глаголом.
        val verb = t[1]
        val effect = when {
            t.size == 3 && verb == "не" -> last to false
            t.size == 2 || t.drop(2) in modifiers -> verb to true
            else -> null
        }
        if (effect != null && words.analyze(effect.first).any {
                it.partOfSpeech == "VERB" && "past" in it.tags
            }) return Fact("событие/$subject/${effect.first}", effect.second)

        if (personal) return null
        // Сопоставляем результат и сообщение о неудачной попытке.
        // Совпадение начальной формы обязательно даже при одном объекте.
        if (t.size == 2) lemma(last, "PRTS")?.let { return Fact("попытка/$subject/$it", true) }
        if (t.size == 4 && t[1] == "не" && t[2] == "удалось")
            lemma(last, "INFN")?.let { return Fact("попытка/$subject/$it", false) }

        // «С приложением» / «без приложения». «В» и «без» в общем
        // случае не противоположны, поэтому нужна известная конструкция.
        if (t.size in 3..4 && (t.size == 3 || lemma(t[1], "VERB") != null)) {
            val property = lemma(last, "NOUN") ?: return null
            val sign = when (t[t.lastIndex - 1]) {
                "с", "со" -> true
                "без" -> false
                "в" -> if (property == "рифма") true else return null
                else -> return null
            }
            if (property !in properties) return null
            return Fact("наличие/${t.dropLast(2).joinToString(" ")}/$property", sign)
        }
        return null
    }

    private fun tests(t: List<String>): Fact? {
        // Только безымянная серия тестов или проверок текущего контекста.
        // Число ошибок не даёт числа проваленных тестов.
        if (t.size !in 3..4) return null
        val kind = when {
            t.size == 4 && t[0] == "код" && t[1] == "прошел" && t[2] == "все" -> t[3]
            t.size == 3 && t[0] == "все" && t[2] == "прошли" -> t[1]
            else -> null
        }
        if (kind == "тесты" || kind == "проверки") return Fact("серия/$kind", true)
        val count = t[0].toIntOrNull() ?: return null
        if (count < 1) return null
        val form = when {
            count % 100 in 11..14 -> 2
            count % 10 == 1 -> 0
            count % 10 in 2..4 -> 1
            else -> 2
        }
        val series = when (t[1]) {
            testForms[form] -> "тесты"
            checkForms[form] -> "проверки"
            else -> return null
        }
        val forms = when {
            form != 0 -> "упали" to "прошли"
            series == "тесты" -> "упал" to "прошел"
            else -> "упала" to "прошла"
        }
        if (t.drop(2) != listOf(forms.first) && t.drop(2) != listOf("не", forms.second)) return null
        return Fact("серия/$series", false)
    }

    companion object {
        private val modifiers = setOf(listOf("сразу"), listOf("не", "сразу"), listOf("позже"), listOf("мгновенно"))
        private val properties = setOf("рифма", "подпись", "приложение", "ошибка", "перевод", "звук", "комментарий")
        private val testForms = listOf("тест", "теста", "тестов")
        private val checkForms = listOf("проверка", "проверки", "проверок")
    }
}
