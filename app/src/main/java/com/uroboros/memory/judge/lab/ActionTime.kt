package com.uroboros.memory.judge.lab

import com.uroboros.memory.nav.LemmaDictionary
import com.uroboros.util.TextFold

/** На стенде известен общий день разговора. Выделяем одно действие и
 * проверяем только основание «оба говорят об одном моменте». Совпадение
 * слов объекта ещё не доказывает тождество вещей. Различие дней не
 * доказывает изменение состояния. Доскам можно предложить только вопрос. */
internal class ActionTime(private val words: LemmaDictionary) {
    private val pattern = Regex(
        """(?:(вчера|сегодня|сейчас) )?(я|ты) (?:(вчера|сегодня|сейчас) )?""" +
            """(?:(уже|еще) )?(не )?([а-я]+) ([а-я]+(?: [а-я]+){0,2})[.!]?"""
    )
    private data class Event(
        val day: String, val phase: String, val positive: Boolean, val verb: String, val item: String,
    )

    private fun read(text: String): Event? {
        val (before, who, after, phase, no, word, item) =
            pattern.matchEntire(TextFold.fold(text.trim()))?.destructured ?: return null
        if (before.isNotEmpty() && after.isNotEmpty()) return null
        val day = before + after
        val verb = words.analyze(word).singleOrNull() ?: return null
        if (verb.partOfSpeech != "VERB" || "sing" !in verb.tags) return null
        if (day == "вчера" || phase.isNotEmpty()) {
            if ("past" !in verb.tags) return null
        } else {
            val person = if (who == "я") "1per" else "2per"
            if ("pres" !in verb.tags || person !in verb.tags) return null
        }
        // Не проглатывать второй глагол, отрицание или ещё один срок.
        // Число у «книги» неоднозначно. Для дословно одинаковой группы
        // достаточно, чтобы совпали все разборы по лемме и части речи.
        val parts = item.split(' ').map { token ->
            words.analyze(token).map { it.lemma to it.partOfSpeech }.distinct().singleOrNull()?.second ?: return null
        }
        if (parts.last() != "NOUN" || parts.any { it != "NOUN" && it != "ADJF" }) return null
        return Event(day, phase, no.isEmpty(), verb.lemma, item)
    }

    /** Возвращает знаки обоих утверждений только при допустимом разделении.
     * «Уже» без даты само по себе не означает «сегодня». В паре с «вчера
     * ещё не» проверяется возможность, что результат появился позже. */
    fun split(a: String, b: String): Pair<Boolean, Boolean>? {
        val x = read(a) ?: return null
        val y = read(b) ?: return null
        if (x.positive == y.positive || x.verb != y.verb || x.item != y.item) return null
        val (early, late) = if (x.day == "вчера") x to y else y to x
        if (early.day != "вчера") return null
        val explicit = late.day in setOf("сегодня", "сейчас") && early.phase.isEmpty() && late.phase.isEmpty()
        val completed = late.day.isEmpty() && late.phase == "уже" && late.positive && early.phase == "еще"
        return if (explicit || completed) x.positive to y.positive else null
    }
}
