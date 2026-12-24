package com.uroboros.llm

import com.uroboros.gate.ChatFeed
import com.uroboros.memory.nav.ChoiceTrace
import com.uroboros.memory.nav.ChoiceTrace.Match
import org.junit.Test

class ChoiceMeterTest {
    private val q = "Какой фон я выбрала?"
    private fun human(id: Long, who: String, text: String, asked: Boolean = true) =
        ChatFeed.Line(false, "Одинаковая подпись", text, true, id, id, who, asked)
    private fun agent(id: Long) = ChatFeed.Line(true, "Агент", "Нужен синий фон.", true, id, id)

    @Test fun onlyThisAuthorAndThisWindow() {
        val lines = listOf(human(1, "а", "Нужен чёрный фон."), agent(2), human(3, "б", "Нужен синий фон."),
            human(4, "а", "Передумала, нужен зелёный фон."), agent(5),
            human(6, "а", "Выбираю белый фон.", asked = false), human(7, "а", q))
        val window = ChatFeed.window(lines, 0)
        val mine = ChatFeed.choiceHistory(window, "а")
        check(mine.map { it.turn } == listOf(0, 1))
        check(ChatFeed.choiceHistory(window, "б").isEmpty())
        check(ChatFeed.choiceHistory(window, "").isEmpty())
        check(ChoiceTrace.check(mine, "а", q, "Чёрный.", true) == ChoiceTrace.Result(Match.PREVIOUS, 1))
        check(ChoiceTrace.check(mine, "а", q, "Синий.", true)?.match == Match.DIFFERENT)
        check(ChoiceTrace.check(mine, "а", q, "Зелёный.", true)?.match == Match.CURRENT)
        check(ChoiceTrace.check(mine, "б", q, "Зелёный.", true)?.match == Match.OPEN)
        val cut = ChatFeed.without(window, setOf(1))
        check(ChatFeed.choiceHistory(cut, "а").map { it.text } == listOf(lines.first().text))
        val next = ChatFeed.window(lines.dropLast(1) + lines.last().copy(at = ChatFeed.CONVERSATION_SILENCE_MS + 50), 0)
        check(ChatFeed.choiceHistory(next, "а").isEmpty())
    }

    @Test fun onlyNumbersAndNoHistoryOnUnrelatedQuestions() {
        val meter = ChoiceMeter()
        val decision = ChoiceTrace.Line("личный ключ", "Нужен чёрный фон.", 0)
        meter.record(decision.author, "Как дела?", "Хорошо.", false, emptySet()) { error("лишнее чтение") }
        check("Сбоев 0" in meter.detail())
        meter.record(decision.author, q, "Белый.", false, setOf(0)) { listOf(decision) }
        meter.record(decision.author, q, "Белый?", false, setOf(0)) { listOf(decision) }
        meter.record(decision.author, q, "Белый.", false, setOf(0)) { error("недоступно") }
        val text = meter.detail()
        check("иной ответ 1" in text && "неясно 1" in text && "Убран ход с выбором 1" in text && "Сбоев 1" in text)
        check(listOf("личный ключ", "чёрный", "Белый", q, "недоступно").none { it in text })
    }
}
