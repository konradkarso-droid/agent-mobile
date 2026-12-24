package com.uroboros.memory.judge.lab

import com.uroboros.memory.Sticker
import com.uroboros.memory.nav.ForeignSpeech
import com.uroboros.memory.nav.LemmaDictionary
import com.uroboros.memory.nav.Place
import com.uroboros.util.TextFold

/** Проверка основания спора на учебных парах. Из одного различия не следует,
 * что фразы совместимы. «Книга» и «глава» могут относиться к одному делу. */
internal class ContextReview(private val words: LemmaDictionary) {
    enum class Axis(val question: String) {
        SOURCE("Сравниваем чужое мнение с фактом или два утверждения об одном событии?"),
        WHO("Речь об одном и том же участнике?"),
        WHEN("Обе записи относятся к одному дню?"),
        WHAT("Имеется в виду один и тот же предмет?"),
    }

    private val action = Regex("""(я|ты) (сегодня|вчера) (не )?([а-я]+) ([а-я]+)[.!]?""")
    // Слова речи и мнения определяет штатный спектрометр. Здесь проверяем
    // только границы дополнения, чтобы не выдать чужую цитату за событие.
    private val reported = Regex("""([А-ЯЁ][а-яё]+) [а-яё]+, что (.+)""")
    private val byName = Regex("""[Пп]о словам ([А-ЯЁ][а-яё]+), (.+)""")

    private fun indirect(row: Sticker): Sticker? {
        val text = row.content.trim()
        val voice = ForeignSpeech.of(text)
        if (!voice.sure || voice.kind != ForeignSpeech.Kind.REPORTED) return null
        val by = byName.matchEntire(text)
        val (name, body) = (by ?: reported.matchEntire(text))?.destructured ?: return null
        val case = if (by == null) "nomn" else "gent"
        if (voice.speaker != name || words.analyze(name).none { "Name" in it.tags && case in it.tags }) return null
        return row.copy(content = body)
    }

    private data class Event(val day: String, val yes: Boolean, val verb: String, val things: Set<String>)

    private fun read(row: Sticker): Event? {
        val (subject, day, negative, word, thing) =
            action.matchEntire(TextFold.fold(row.content.trim()))?.destructured ?: return null
        val verb = words.analyze(word).singleOrNull() ?: return null
        if (verb.partOfSpeech != "VERB" || "sing" !in verb.tags) return null
        if (day == "вчера") {
            if ("past" !in verb.tags) return null
        } else {
            val person = if (subject == "я") "1per" else "2per"
            if ("pres" !in verb.tags || person !in verb.tags) return null
        }
        // «Статью» имеет две именные леммы. Сохраняем обе. Если даже
        // часть речи не определена («баню»), уходим от этого шаблона.
        val nouns = words.analyze(thing)
        if (nouns.isEmpty() || nouns.any { it.partOfSpeech != "NOUN" || "sing" !in it.tags ||
                it.tags.any { tag -> tag in setOf("Name", "Surn", "Patr", "Geox") } }) return null
        return Event(day, negative.isEmpty(), verb.lemma, nouns.map { it.lemma }.toSet())
    }

    /** Для вопроса об участнике достаточно сравнить само действие и предмет.
     * Равенство слов «сегодня» в двух записях общей даты не устанавливает. */
    fun sameAction(a: Sticker, b: Sticker): Boolean {
        val x = read(a) ?: return false
        val y = read(b) ?: return false
        return x.verb == y.verb && x.yes != y.yes && x.day == y.day &&
            x.things.size == 1 && x.things == y.things
    }

    /** Совпадение дня записи — известное условие опыта. Из часов телефона
     * или слов «сегодня» в двух произвольных записях его не выводим. */
    fun alternatives(a: Sticker, b: Sticker, people: PersonReview, sameDay: Boolean): List<Axis> {
        if (!sameDay || a.place !in listOf(null, Place.SCREEN.name)) return emptyList()
        val left = indirect(a)
        val right = indirect(b)
        if (left != null && right != null) return emptyList()
        val first = left ?: a
        val second = right ?: b
        val note = people.inspect(first, second) ?: return emptyList()
        val x = read(first) ?: return emptyList()
        val y = read(second) ?: return emptyList()
        if (x.verb != y.verb || x.yes == y.yes) return emptyList()
        if (left != null || right != null) {
            return if (note == PersonReview.Note.SAME && x.day == y.day && x.things.size == 1 && x.things == y.things)
                listOf(Axis.SOURCE) else emptyList()
        }
        return buildList {
            if (note == PersonReview.Note.DIFFERENT) add(Axis.WHO)
            if (x.day != y.day) add(Axis.WHEN)
            if (x.things.intersect(y.things).isEmpty()) add(Axis.WHAT)
        }
    }
}
