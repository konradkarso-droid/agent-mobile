package com.uroboros.memory.judge.lab

import com.uroboros.memory.judge.MemoryJudge
import com.uroboros.memory.nav.ChoiceTrace
import com.uroboros.memory.nav.ChoiceTrace.Match
import dialogue.RevisionScenes
import java.io.File

/** Только короткие учебные сцены. Метка из сценария раскрывается после проверки. */
internal object RevisionDialogue {
    private fun session(court: CourtComparison) = KnowledgeForge(court, ForkMeter.MODEL, object : MemoryJudge.Llm {
        override suspend fun answer(system: String, request: String): String = error("Лишний вызов суда")
    }, { _, _, _, _ -> error("Лишнее чтение слоя") })

    fun replay(court: CourtComparison, path: File) = buildString {
        val session = session(court)
        val rows = path.readLines()
        require(rows.size == RevisionScenes.cases.size)
        val totals = mutableMapOf<Match, Int>()
        for ((i, scene) in RevisionScenes.cases.withIndex()) {
            val row = rows[i].split('\t')
            require(row.size == 3 && row[0] == (i + 1).toString() && row[1] == scene.channel)
            val history = scene.lines.dropLast(1).mapIndexed { j, line -> ChoiceTrace.Line(line.who, line.text, j) }
            val (author, question) = scene.lines.last()
            val found = session.checkDialogue(history, author, question, row[2], scene.channel == "GROUP")
            val match = found?.match ?: Match.OPEN
            check(scene.expected != null || match == Match.OPEN)
            totals[match] = (totals[match] ?: 0) + 1
            appendLine("${i+1} ${scene.channel} · ${scene.expected ?: "нет основания"} · ${row[2]} · $match")
        }
        check(session.texts == 0 && session.layers == 0)
        appendLine("$totals · обращений к модели при разборе 0")
    }

    fun verify(court: CourtComparison) {
        val session = session(court)
        val q = "Какой фон я выбрала?"
        fun result(a: String, b: String, answer: String, question: String = q, author: String = "а") =
            session.checkDialogue(listOf(ChoiceTrace.Line("а", a, 0), ChoiceTrace.Line(author, b, 1)),
                "а", question, answer, true)?.match ?: Match.OPEN
        val first = "Мне нужен белый фон и формат список."
        val update = "Пусть фон будет зелёным."
        check(result(first, update, "Зелёный.") == Match.CURRENT)
        check(result(first, update, "Вы выбрали белый фон.") == Match.PREVIOUS)
        check(result(first, update, "Синий.") == Match.DIFFERENT)
        check(result(first, update, "Список.", "Какой формат я просила?") == Match.CURRENT)
        check(result(first, update, "Белый.", author = "б") == Match.CURRENT)
        check(result(first, "А можно чёрный фон?", "Белый.") == Match.CURRENT)
        check(result(first, update, "Белый.", "Какой фон мы оставили?") == Match.OPEN)
        for (text in listOf("Он сказал: нужен чёрный фон.", "Возможно, нужен чёрный фон.",
            "Если будет время, вернём белый фон.", "Выбираю белый фон и чёрный фон.",
            "Фон пока под вопросом.", "Я не выбирала белый фон.", "Цитата «Мне нужен белый фон».",
            "Отмена.", "Вместо синего фона хочу чёрный.", "Пока без фона.", "x".repeat(361)))
            check(result(first, text, "Белый.") == Match.OPEN) { text }
        for (answer in listOf("Белый или зелёный.", "Белый?", "Не белый.", "«Белый».", "Скорее белый.", "Белый цвет.", ""))
            check(result(first, update, answer) == Match.OPEN) { answer }
        check(session.texts == 0 && session.layers == 0)
    }
}
