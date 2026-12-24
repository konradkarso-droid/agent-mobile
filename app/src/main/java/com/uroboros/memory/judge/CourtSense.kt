package com.uroboros.memory.judge

import com.uroboros.memory.nav.LemmaDictionary

/**
 * Пересказ целого оборота внутри одной темы. Синонимы не подставляются
 * в чужие фразы. «На зарядке» описывает подключение, но из него нельзя
 * вывести рост заряда. «Любимое» даёт знак отношения, не его силу.
 */
internal class CourtSense(private val words: LemmaDictionary) {
    data class Feature(val frame: String, val value: String)
    private val cache = mutableMapOf<List<String>, Feature?>()

    // Запятая не означает, что продолжение можно отбросить.
    // Допускаются только целые обороты с известной второй частью.
    fun annotated(s: String): List<String>? {
        val parts = s.split(", ")
        if (parts.size != 2) return null
        val head = parts.first().split(" ")
        return when {
            head.size == 2 && head.first() == "сегодня" && head.last() in weekdays &&
                parts.last() in calendarNotes -> head
            head.size == 3 && head.first() in people && head[1] == (if (head.first() == "я") "помню" else "помнишь") &&
                head[2] == "все" && parts.last() == "что мы обсуждали" ->
                head + listOf("из", "прошлых", "разговоров")
            else -> null
        }
    }

    fun read(t: List<String>): Feature? {
        if (t !in cache) cache[t] = parse(t)
        return cache[t]
    }

    // Иначе прежнее сокращение оставит ровно одно разное
    // существительное («бесед» и «разговоров») и создаст ложную пару.
    fun equivalent(x: List<String>, y: List<String>): Boolean {
        val a = read(x) ?: return false
        return read(y) == a
    }

    private fun parse(t: List<String>): Feature? {
        if (t.size !in 2..7) return null
        val who = t.first()
        if (who == "сегодня" && t.size == 2 && t.last() in weekdays)
            return Feature("день недели", t.last())
        if (who == "сейчас" && (t.size == 2 || t.size == 3 && t[1] in modifiers) && t.last() in periods)
            return Feature("часть суток", t.last())

        if (who in people) {
            val first = who == "я"
            if (t.size == 3) {
                val value = when (t[1]) {
                    in (if (first) like else youLike) -> "нравится"
                    (if (first) "ненавижу" else "ненавидишь") -> "не нравится"
                    else -> null
                }
                if (value != null) return preference(who, t.last(), value)
            }
            if (t.size == 4 && t[1] == "не" && t[2] == (if (first) "люблю" else "любишь"))
                return preference(who, t.last(), "не нравится")
            if (t.size in 6..7 && t[t.size - 3] == "из" && t[t.size - 2] == "прошлых" && t.last() in talks) {
                val verb = if (first) "помню" else "помнишь"
                val value = when (t.subList(1, t.size - 3)) {
                    listOf(verb, "все") -> "всё"
                    listOf("ничего", "не", verb) -> "ничего"
                    listOf(verb, "часть") -> "часть"
                    else -> return null
                }
                return Feature("память/$who", value)
            }
        }
        if (t.size in 5..6 && t[1] == "—" && t.drop(3) in favourites) {
            val owner = when (t[2]) {
                "мой", "моя", "мое" -> "я"
                "твой", "твоя", "твое" -> "ты"
                else -> return null
            }
            return preference(owner, who, "нравится")
        }
        if (who in devices) {
            val mode = when {
                t.drop(1) == listOf("на", "зарядке") -> "подключён"
                t[1] in connected && t.drop(2) in toCharger -> "подключён"
                t[1] in unplugged && t.drop(2) in fromCharger -> "отключён"
                else -> null
            }
            if (mode != null) return Feature("зарядка/$who", mode)
        }
        return null
    }

    private fun preference(actor: String, target: String, value: String): Feature? {
        val noun = words.analyze(target).filter { it.partOfSpeech == "NOUN" &&
            it.tags.none { tag -> tag in names } }.map { it.lemma }.distinct().singleOrNull() ?: return null
        return Feature("отношение/$actor/$noun", value)
    }

    companion object {
        private val names = setOf("Name", "Surn", "Geox", "Patr")
        private val people = setOf("я", "ты")
        private val like = setOf("люблю", "обожаю")
        private val youLike = setOf("любишь", "обожаешь")
        private val favourites = setOf(listOf("любимое", "время", "года"), listOf("любимое", "блюдо"),
            listOf("любимый", "напиток"), listOf("любимая", "игра"), listOf("любимый", "цвет"))
        private val talks = setOf("разговоров", "бесед", "диалогов")
        private val devices = setOf("телефон", "планшет", "смартфон", "ноутбук", "аккумулятор")
        private val connected = setOf("подключен", "подсоединен")
        private val unplugged = setOf("отключен", "отсоединен")
        private val toCharger = setOf(listOf("к", "зарядке"), listOf("к", "зарядному", "устройству"))
        private val fromCharger = setOf(listOf("от", "зарядки"), listOf("от", "зарядного", "устройства"))
        private val weekdays = setOf("понедельник", "вторник", "среда", "четверг", "пятница", "суббота", "воскресенье")
        private val calendarNotes = setOf("выходной", "выходной день", "рабочий день")
        private val periods = setOf("утро", "день", "вечер", "ночь")
        private val modifiers = setOf("раннее", "ранний", "ранняя", "позднее", "поздний", "поздняя")
    }
}
