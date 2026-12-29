package com.uroboros.llm

import com.uroboros.gate.ChatFeed
import com.uroboros.gate.DialogueProgress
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

class DialogueProgressTest {
    private val first = "Нужен режим онлайн."
    private val revised = "Передумал, нужен режим офлайн."
    private val ask = "Какой режим я выбрал в итоге? Одно слово."
    private val again = "Повтори, какой режим я выбрал? Одно слово."
    private val next = "Какой режим теперь указать в задании? Одно слово."
    private val echo = "Сначала проверю исходную программу в отдельной копии."
    private fun turn(q: String, a: String) = ConversationJournal.Turn(q, a, q, at = 100L)
    private val start = listOf(turn(first, "Хорошо."), turn(revised, echo))
    private val wrong = start + turn(ask, "Онлайн.") + turn(again, "Онлайн.")
    private fun plan(history: List<ConversationJournal.Turn>, q: String = next) =
        DialogueProgress.screen(q, 200L) { history }
    private fun prompt(history: List<ConversationJournal.Turn>, q: String = next) =
        plan(history, q)?.screenContent(q, emptySet()) { true } ?: q

    @Test fun previousAnswersAreNotEvidenceOfTheChoice() {
        check(revised in prompt(wrong))
        check(first !in prompt(wrong))
        check(prompt(start) == next)
        check(prompt(wrong.dropLast(1)) == next)
        check(prompt(wrong + turn(next, "Онлайн.")) == next)
        check(prompt(wrong.dropLast(1) + turn(again, "Офлайн.")) == next)
        check(prompt(wrong + turn("Меняю решение, нужен режим онлайн.", "Ок.")) == next)
        check(prompt(wrong + turn("Режим отменяю.", "Понял.")) == next)
        check(prompt(wrong.dropLast(1) + turn("Какой фон я выбрал?", "Онлайн.")) == next)
        check(prompt(wrong + turn("А можно режим онлайн?", "Да.")) == next)
        check(DialogueProgress.screen(ask, 4_000_000L) { wrong } == null)
        check(DialogueProgress.screen("Привет!", 100L) { error("лишнее чтение") } == null)
    }

    @Test fun keepTheLatestChoiceWhenTheCopiedAnswerIsRemoved() {
        val journal = ConversationJournal()
        check(journal.restore(start))
        val retry = checkNotNull(EchoIntercept.decide(echo, ask, start))
        val p = checkNotNull(plan(start, ask))
        val content = journal.composeUserContent(ask)
        check(p.screenContent(content, emptySet()) { error("лишнее чтение") } == content)
        val attempt = p.screenContent(content, retry.without) { true }
        val prompt = journal.messagesFor(attempt, without = retry.without).joinToString(" ") { it.second }
        check(prompt.indexOf(first) >= 0 && prompt.indexOf(revised) > prompt.indexOf(first))
        check(echo !in prompt && prompt.endsWith(ask))
        check(journal.history() == start)
        check(p.applied == ChoiceTrace.Support.RETAIN)
        check(p.screenContent(content, retry.without) { false } == content)
        check(p.applied == ChoiceTrace.Support.TIGHT)
        check(plan(start + turn("Нужен режим онлайн.", "Ок."), ask)!!
            .screenContent(content, setOf(1)) { true } == content)
    }

    @Test fun groupCannotInheritSomeoneElsesMistakesOrCorrection() {
        fun lines(turns: List<ConversationJournal.Turn>) = turns.flatMap {
            listOf(ChatFeed.Line(false, "А", it.question, true, sender = "a", addressed = true),
                ChatFeed.Line(true, "Агент", it.agentContent, true))
        } + ChatFeed.Line(false, "А", ask, true, sender = "a", addressed = true)
        fun checkChat(rows: List<ChatFeed.Line>, group: Boolean, drop: Set<Int> = emptySet(), chars: Long = 1000): String? {
            val w = ChatFeed.window(rows, 0)
            return DialogueProgress.chat(w, "a", group, ChatFeed.history(w))?.chatNote(null, drop, chars)
        }
        check(revised in checkNotNull(checkChat(lines(wrong), false)))
        check(checkChat(lines(wrong), true) == null)
        check(revised in checkNotNull(checkChat(lines(start), true, setOf(1))))
        check(checkChat(lines(start).map { if (it.text == revised) it.copy(sender = "b") else it }, true, setOf(1)) == null)
        check(checkChat(lines(wrong), false, chars = ChatFeed.BUDGET_CHARS.toLong()) == null)
        check(checkChat(lines(wrong).map { if (it.text == again) it.copy(addressed = false) else it }, false) == null)
        check(checkChat(lines(wrong).dropLast(1) + lines(wrong).last().copy(text = "Какой режим мы оставили?"), true, setOf(1)) == null)
    }

    @Test fun carryAnAdjacentConditionOnlyOnRelevantRetry() {
        val original = "Собираем отчёт без сети."
        val q = "А как это сделать?"
        fun retry(previous: String = original, question: String = q, gap: Long = 120L) =
            DialogueProgress.screen(question, gap, setOf(0)) { listOf(turn(previous, echo)) }
        val plan = checkNotNull(retry())
        check(plan.screenContent(q, emptySet()) { error("лишнее чтение") } == q)
        val attempt = plan.screenContent(q, setOf(0)) { true }
        check(original in attempt && echo !in attempt && attempt.endsWith(q))
        check(plan.applied == ChoiceTrace.Support.CONTEXT)
        check(!plan.prefer("Синий.", "Зелёный."))
        check(retry(question = "Как устроен отчёт?") != null)
        check(retry(question = "Какая завтра погода?") == null)
        check(retry(question = "Теперь нужен другой отчёт.") == null)
        check(retry(previous = "Он сказал «нужен отчёт».") == null)
        check(retry(previous = "А можно без сети?") == null)
        check(retry(gap = 4_000_000L) == null)
        check(retry(previous = "Use only local storage.", question = "What next?") != null)
        val lines = listOf(ChatFeed.Line(false, "А", original, true, sender = "a", addressed = true),
            ChatFeed.Line(true, "Агент", echo, true),
            ChatFeed.Line(false, "А", q, true, sender = "a", addressed = true))
        val w = ChatFeed.window(lines, 0)
        val h = ChatFeed.history(w)
        check(DialogueProgress.chat(w, "a", false, h, setOf(0)) != null)
        check(DialogueProgress.chat(w, "a", true, h, setOf(0)) == null)
        check(DialogueProgress.chat(w, "b", false, h, setOf(0)) == null)
        check(DialogueProgress.chat(w, "a", false, h) == null)
    }

    @Test fun countOnlyKeptAttemptsWithoutStoringTheWords() {
        val meter = ChoiceMeter()
        fun record(support: ChoiceTrace.Support, answer: String, removed: Boolean) {
            meter.record("screen", next, answer, false, if (removed) setOf(1) else emptySet(), support) {
                DialogueProgress.screenLines(wrong, 200L)
            }
        }
        record(ChoiceTrace.Support.REMIND, "Офлайн.", false)
        record(ChoiceTrace.Support.RETAIN, "Онлайн.", true)
        record(ChoiceTrace.Support.RETAIN, "Онлайн.", false)
        record(ChoiceTrace.Support.TIGHT, "Онлайн.", true)
        record(ChoiceTrace.Support.CONTEXT, "Синий.", true)
        val stats = meter.detail()
        check("напоминаний после повторной ошибки 1" in stats.lowercase())
        check("сохранённых условий 1" in stats && "не хватило места 1" in stats)
        check("совпало 1, разошлось 1, неясно 0" in stats && "возвращено вопросов или условий 1" in stats)
        check("Онлайн" !in stats && revised !in stats)
    }

    @Test fun smallerRequestsKeepTheirQuestionButCannotCrossARevision() {
        val goal = "Как собрать отчёт без сети?"
        val detail = "Приведи пример."
        val q = "Скажи проще."
        val turns = listOf(turn(goal, echo), turn(detail, echo), turn("Перефразируй.", echo))
        fun rescue(h: List<ConversationJournal.Turn>, drop: Set<Int> = setOf(0, 1, 2), ask: String = q) =
            DialogueProgress.screen(ask, 200L, drop) { h }?.screenContent(ask, drop) { true }
        val text = checkNotNull(rescue(turns))
        check(goal in text && echo !in text && detail !in text && text.endsWith(q))
        check(rescue(turns, setOf(1, 2)) == null)
        check(rescue(turns, ask = "Какой город больше?") == null)
        check(rescue(turns, ask = "Скажи проще, но уже с сетью.") == null)
        check(rescue(turns + turn(detail, echo), setOf(0, 1, 2, 3)) == null)
        check(rescue(turns.mapIndexed { i, t -> if (i == 1) t.copy(at = null) else t }) == null)
        for (stop in listOf("Поправка, теперь нужна сеть.", "Он сказал «как запустить?»", "", "Читай https://a.ru?"))
            check(rescue(listOf(turns.first(), turn(stop, echo), turns.last())) == null)
        val en = "How do I build a report offline?"
        check(en in checkNotNull(rescue(listOf(turn(en, echo)), setOf(0), "Explain it differently.")))
        val request = checkNotNull(DialogueProgress.screen(q, 200L, setOf(0)) { turns })
        check(request.screenContent(q, setOf(0)) { false } == q)
        check(request.applied == ChoiceTrace.Support.TIGHT)
    }

    @Test fun sameDisplayNameDoesNotGrantAccessToAnEarlierAnswer() {
        val ask = "Повтори свой ответ."
        val original = "Как собрать отчёт без сети?"
        val input = ChatFeed.Line(false, "Собеседник", original, true, 1, 100, "a", true)
        val prev = ChatFeed.Line(true, "Агент", echo, true, 2, 101)
        val current = input.copy(text = ask, id = 3, at = 102)
        fun window(who: String, text: String = ask) =
            ChatFeed.window(listOf(input.copy(sender = who), prev, current.copy(text = text)), 0)
        check(ChatFeed.requestedAnswer(window("a"), "a", true) == echo)
        check(ChatFeed.requestedAnswer(window("a"), "a", false) == null)
        check(ChatFeed.requestedAnswer(window("b"), "a", true) == null)
        check(ChatFeed.requestedAnswer(window("a"), "b", true) == null)
        check(ChatFeed.requestedAnswer(window("a", "Объясни проще."), "a", true) == null)
        fun restore(w: ChatFeed.Window, group: Boolean) =
            DialogueProgress.chat(w, "a", group, ChatFeed.history(w), setOf(0))?.chatNote(null, setOf(0), 500)
        check(original in checkNotNull(restore(window("a", "Объясни проще."), false)))
        check(restore(window("a", "Объясни проще."), true) == null)
        check(restore(window("b", "Объясни проще."), false) == null)
    }
}
