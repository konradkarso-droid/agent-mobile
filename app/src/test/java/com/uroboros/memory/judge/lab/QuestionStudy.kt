package com.uroboros.memory.judge.lab

import com.uroboros.memory.judge.lab.ContextReview.Axis
import com.uroboros.memory.judge.lab.CourtBoards.Fact
import com.uroboros.memory.judge.lab.CourtBoards.Stop

/** Замкнутый учебный опыт. В каждой задаче только одна причина решающая.
 * Вопросы равноценны по худшему исходу. Версию подтверждает отдельный
 * контроль после выбора. Цифры модели сюда не передаются. */
internal object QuestionStudy {
    enum class Mode(val label: String) {
        FIXED("Обычный порядок"), WINDOW("Голоса восьми"), TWO("Два подтверждения с отзывом"),
        COMPARE("Сравнение с обычным порядком")
    }

    private val axes = listOf(Axis.WHO, Axis.WHEN, Axis.WHAT)
    // Первые три бита — возможные ответы. Два последних — два отличающих
    // признака закрытой проверки. Их нет среди доступных вопросов.
    private val versions = listOf("10001", "01010", "00111").mapIndexed { i, bits ->
        CourtBoards.Version(axes[i].name, bits)
    }

    private fun next(mode: Mode, recent: List<Axis>): Axis {
        val hint = when (mode) {
            Mode.FIXED -> null
            Mode.WINDOW -> {
                val votes = recent.takeLast(8).groupingBy { it }.eachCount()
                votes.keys.singleOrNull { votes[it] == votes.values.maxOrNull() }
            }
            Mode.TWO, Mode.COMPARE -> recent.lastOrNull()?.takeIf { candidate ->
                recent.getOrNull(recent.size - 2) == candidate && (mode == Mode.TWO ||
                    // Сначала проверяем, выигрывал ли такой ход у обычного
                    // порядка после той же пары исходов. Только прошлые тройки.
                    recent.windowed(3).filter { it[0] == candidate && it[1] == candidate }
                        .map { it[2] }.let { prior ->
                            prior.count { it == candidate } > prior.count { it == axes.first() }
                        })
            }
        }
        // Кузница по-прежнему определяет различающую пробу. Подсказка
        // способна изменить лишь порядок при одинаковом выигрыше.
        val order = axes.indices.sortedBy { axes[it] != hint }
        val step = CourtBoards.examine(versions, order, emptyList())
        check(step.stop == Stop.QUESTION)
        return axes[checkNotNull(step.question)]
    }

    /** Поступивший позже факт называет причину. Он не был доступен
     * при вопросе. Закрытая проверка не содержит ответа на сам вопрос. */
    private fun checkLater(answer: Fact, later: Fact, control: List<Fact>): CourtBoards.Result {
        val open = listOf(answer, later)
        val checked = if (control.map { it.probe }.sorted() == listOf(3, 4)) control else emptyList()
        return CourtBoards.examine(versions, axes.indices.toList(), open, checked)
    }

    private fun record(history: MutableList<Axis>, result: CourtBoards.Result) {
        when (result.stop) {
            Stop.FIT -> {
                history.add(Axis.valueOf(result.remaining.single()))
                if (history.size > 8) history.removeAt(0)
            }
            Stop.VETO, Stop.CONFLICT, Stop.REFUTED -> history.clear()
            else -> Unit
        }
    }

    private data class Example(val reason: Axis, val checks: String)
    private val who = Example(Axis.WHO, "01")
    private val day = Example(Axis.WHEN, "10")
    private val what = Example(Axis.WHAT, "11")

    data class Score(val solved: Int, val helped: Int, val harmed: Int)

    /** Раздельная короткая история на один искусственный поток.
     * Результат каждого следующего случая открывается только после прогноза. */
    private fun run(mode: Mode, series: List<Example>): Score {
        val history = mutableListOf<Axis>()
        var solved = 0
        var helped = 0
        var harmed = 0
        for (example in series) {
            val first = next(mode, history)
            val answer = Fact(axes.indexOf(first), first == example.reason, "уточнение")
            val result = CourtBoards.examine(versions, axes.indices.toList(), listOf(answer))
            // Второй вопрос не задаём. Отдельно имитируем новый факт
            // и контроль, поступившие позднее независимо от подсказки.
            val later = Fact(axes.indexOf(example.reason), true, "новый факт")
            val control = example.checks.mapIndexed { i, bit -> Fact(i + 3, bit == '1', "контроль") }
            val verified = checkLater(answer, later, control)
            check(verified.stop == Stop.FIT)
            val win = result.stop == Stop.NO_CONTROL && result.remaining == verified.remaining
            if (win) solved++
            if (win && example.reason != axes.first()) helped++
            if (!win && example.reason == axes.first()) harmed++
            record(history, verified)
        }
        return Score(solved, helped, harmed)
    }

    private val series = linkedMapOf(
        "Сначала участник, потом день" to List(24) { if (it < 12) who else day },
        "Сначала день, потом участник" to List(24) { if (it < 12) day else who },
        "Чередование" to List(24) { if (it % 2 == 0) day else who },
        "День, день, участник" to List(24) { if (it % 3 == 2) who else day },
        "Смена каждые четыре случая" to List(24) { listOf(who, day, what)[it / 4 % 3] },
    )

    fun verify() {
        val answer = Fact(0, false, "ответ")
        val later = Fact(1, true, "свидетельство")
        val control = listOf(Fact(3, true, "проверка"), Fact(4, false, "проверка"))
        check(checkLater(answer, later, control).stop == Stop.FIT)
        check(checkLater(answer, later, control.take(1)).stop == Stop.NO_CONTROL)
        check(checkLater(answer, later, control.map { it.copy(source = answer.source) }).stop == Stop.NO_CONTROL)
        check(checkLater(answer, later, control.reversed().map { it.copy(yes = !it.yes) }).stop == Stop.VETO)
        check(checkLater(answer, later.copy(probe = 0), control).stop == Stop.CONFLICT)
        val history = mutableListOf<Axis>()
        record(history, checkLater(answer, later, emptyList()))
        check(history.isEmpty())
        repeat(2) { record(history, checkLater(answer, later, control)) }
        check(next(Mode.TWO, history) == Axis.WHEN)
        check(next(Mode.TWO, history + Axis.WHO) == Axis.WHO)
        check(next(Mode.COMPARE, history) == Axis.WHO)
        check(next(Mode.COMPARE, history + Axis.WHEN) == Axis.WHEN)
        check(next(Mode.COMPARE, history + Axis.WHO + history) == Axis.WHO)
        record(history, checkLater(answer, later, control.map { it.copy(yes = !it.yes) }))
        check(history.isEmpty() && next(Mode.TWO, history) == Axis.WHO)
    }

    fun describe() = buildString {
        verify()
        appendLine("Учебный порядок вопросов. Каждая серия независима, по 24 случая.")
        for ((title, examples) in series) for (mode in Mode.entries) {
            val score = run(mode, examples)
            check(score.solved == examples.count { it == who } + score.helped - score.harmed)
            appendLine("$title · ${mode.label} · первым вопросом ${score.solved}, " +
                "выигрыш ${score.helped}, потери ${score.harmed}")
        }

        // Все слова длины шесть над тремя причинами. Одинаковая длина
        // опыта с разными фазами, четыре повтора. В каждом начале память пуста.
        val cases = listOf(who, day, what)
        val count = (1..6).fold(1) { n, _ -> n * cases.size }
        appendLine("Циклы из шести причин, все $count вариантов по 24 случая.")
        for (mode in Mode.entries) {
            var better = 0
            var worse = 0
            var solved = 0
            for (index in 0 until count) {
                var code = index
                val pattern = List(6) { cases[code % cases.size].also { code /= cases.size } }
                val score = run(mode, List(24) { pattern[it % pattern.size] })
                if (score.helped > score.harmed) better++
                if (score.helped < score.harmed) worse++
                solved += score.solved
            }
            appendLine("${mode.label} · всего $solved · лучше $better · хуже $worse · поровну ${count - better - worse}")
        }
    }
}
