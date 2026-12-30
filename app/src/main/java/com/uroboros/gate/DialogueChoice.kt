package com.uroboros.gate

import com.uroboros.util.TextFold

/**
 * Первая доска предлагает ход, вторая проверяет повторы и происхождение.
 * Право выполнить поручение сюда не передаётся. ACTION выбирает уже
 * допущенный маршрут с его повторной проверкой перед исполнением.
 */
internal object DialogueChoice {
    enum class Move(val label: String) {
        ANSWER("ответ"), ASK("уточнение"), ACTION("дело"), QUIET("молчание")
    }
    enum class Signal { QUESTION, UNCERTAIN, TASK, BOT_ECHO, SAME_ASK, BOT_DOUBT }
    data class Pick(val move: Move, val reason: String) {
        fun meter() = "Инициатива · " + move.label + " · " + reason
    }

    /** Источник наблюдений закрыт. В статистике нет текста и ключей чата.
     * Сначала исключаем провалы. При ничьей остаётся прежний маршрут. */
    internal class Experience {
        private val outcomes = mutableMapOf<Pair<Signal, Move>, Int>()
        fun test(signal: Signal, attempted: Move, success: Boolean) {
            val key = signal to attempted
            outcomes[key] = (outcomes[key] ?: 0) + if (success) 1 else -1
        }
        fun best(signal: Signal, allowed: List<Move>): Move = allowed.maxBy { outcomes[signal to it] ?: 0 }
    }

    /** Независимая разметка маленького учебного набора. Прогоняем историю
     * по тому же распознавателю, что при ответе. Ошибку признаков можно
     * увидеть на контрольных диалогах, не добавляя их в этот набор. */
    private val practice by lazy {
        val history = Experience()
        fun episode(text: String, expected: Move, bot: Boolean = false, missing: Boolean = false,
                    job: Boolean = false, lastAnswer: String? = null, prior: String = text) {
            val current = ChatFeed.Line(false, "", text, !missing, sender = "peer", isBot = bot)
            val rows = if (lastAnswer == null) listOf(current) else listOf(
                current.copy(text = prior),
                ChatFeed.Line(true, "", lastAnswer, true, sender = "self", replyTo = "peer"), current)
            val context = signal(current, rows, missing, job)
            for (move in Move.entries) history.test(context, move, move == expected)
        }
        episode("Почему?", Move.ANSWER)
        episode("Сколько времени?", Move.ANSWER, bot = true)
        episode("Сколько времени?", Move.QUIET, bot = true, lastAnswer = "Полдень.")
        episode("А завтра?", Move.ANSWER, bot = true, lastAnswer = "Полдень.", prior = "Сегодня?")
        episode("Саша, успеешь?", Move.ASK, missing = true)
        episode("Саша, успеешь?", Move.QUIET, missing = true, lastAnswer = ChatReply.ASK_TEXT)
        episode("Саша, успеешь?", Move.QUIET, bot = true, missing = true)
        episode("Проверь проект", Move.ACTION, job = true)
        episode("Проверь проект", Move.ANSWER)
        history
    }

    private fun signal(current: ChatFeed.Line, lines: List<ChatFeed.Line>, ask: Boolean, task: Boolean): Signal {
        val last = lines.getOrNull(lines.lastIndex - 1)
        val previous = lines.getOrNull(lines.lastIndex - 2)
        val repeated = !current.isAgent && current.sender.isNotBlank() && last?.isAgent == true &&
            last.replyTo == current.sender && previous != null && !previous.isAgent &&
            previous.sender == current.sender && previous.isBot == current.isBot &&
            current.at - previous.at in 0..ChatReply.STALE_MS &&
            TextFold.fold(current.text.trim()) == TextFold.fold(previous.text.trim())
        return when {
            ask && current.isBot -> Signal.BOT_DOUBT
            ask && repeated && last?.text == ChatReply.ASK_TEXT -> Signal.SAME_ASK
            ask -> Signal.UNCERTAIN
            task && !current.isBot -> Signal.TASK
            current.isBot && repeated -> Signal.BOT_ECHO
            else -> Signal.QUESTION
        }
    }

    fun pick(gate: ChatReply.Decision, task: Boolean, lines: List<ChatFeed.Line>): Pick {
        if (gate is ChatReply.Decision.Silent) return Pick(Move.QUIET, gate.why)
        val current = lines.lastOrNull() ?: return Pick(Move.QUIET, "нет реплики")
        val ask = gate == ChatReply.Decision.Ask
        val signal = signal(current, lines, ask, task)
        val allowed = when {
            ask -> listOf(Move.ASK, Move.QUIET)
            signal == Signal.TASK -> listOf(Move.ACTION, Move.ANSWER, Move.QUIET)
            else -> listOf(Move.ANSWER, Move.QUIET)
        }
        val reason = when (signal) {
            Signal.QUESTION -> "обращение"
            Signal.UNCERTAIN -> "кому адресовано"
            Signal.TASK -> "передаю на проверку прав"
            Signal.BOT_ECHO -> "бот повторил прежнюю реплику"
            Signal.BOT_DOUBT -> "сомнительное обращение бота"
            Signal.SAME_ASK -> "уже переспрашивал"
        }
        return Pick(practice.best(signal, allowed), reason)
    }
}
