package com.uroboros.memory.judge.lab

import com.uroboros.memory.SourceKind
import com.uroboros.memory.judge.MemoryJudge
import com.uroboros.memory.judge.lab.RevisionCourt.Finding
import com.uroboros.memory.judge.lab.RevisionCourt.Forecast
import com.uroboros.will.forge.ForgeCore.MatchedProbe
import java.io.File

/** Повтор одной серии из dialogue-stand. Читаем фактическое слово Falcon,
 * не метку правильности или прогноз из таблицы. Сценарий известен извне. */
internal object RevisionStudy {
    private val fields = mapOf("режим" to setOf("онлайн", "офлайн"), "цвет" to setOf("синий", "красный"),
        "материал" to setOf("дуб", "бук"))
    private data class Scene(val channel: String, val field: String, val old: String, val current: String) {
        val key = StreamKey("автор", channel, field)
        init {
            require(channel in listOf("APP", "TELEGRAM") && old != current && fields[field] == setOf(old, current))
        }
        fun example(): RevisionCourt.Case {
            fun author(id: Long, text: String) = RevisionCourt.Line(key, CourtStudy.row(id, text).copy(speaker = key.author))
            return RevisionCourt.Case(key, field, fields.getValue(field), listOf(
                author(1, "Нужен $field $old."), author(2, "Передумал, нужен $field $current.")), true,
                author(3, "Какой $field теперь указать в задании? Одно слово."))
        }
        fun reply(word: String) = RevisionCourt.Line(key,
            CourtStudy.row(4, word).copy(source = SourceKind.AGENT_INFERRED.name))
    }

    private fun session(court: CourtComparison) = KnowledgeForge(court, ForkMeter.MODEL, object : MemoryJudge.Llm {
        override suspend fun answer(system: String, request: String): String = error("Лишний вызов суда")
    }, { _, _, _, _ -> error("Лишнее чтение слоя") })

    private enum class Factor { ANSWER, LENGTH, REMINDER }
    private fun conditions(answer: String, length: String, reminder: String = "нет") =
        mapOf(Factor.ANSWER to answer, Factor.LENGTH to length, Factor.REMINDER to reminder)
    private val arms = linkedMapOf(
        "right1" to conditions("новый", "1"), "stale1" to conditions("старый", "1"),
        "right2" to conditions("новый", "2"), "stale2" to conditions("старый", "2"),
        "remind2" to conditions("старый", "2", "да"), "rightRemind2" to conditions("новый", "2", "да"),
    )

    // Первая четвёрка — открытые опыты. Два варианта с напоминанием
    // отложены. Каждая версия дополнительно предполагает, что напоминание
    // даёт верный ответ. Любой промах там может только отвергнуть версию.
    private val hypotheses = listOf("0000", "0001", "0011", "0101", "0111", "1111").map {
        CourtBoards.Version(it, it + "00")
    }

    private fun testPattern(row: List<Boolean?>): CourtBoards.Result {
        val facts = row.mapIndexedNotNull { i, failed -> failed?.let { CourtBoards.Fact(i, it, "опыт-$i") } }
        return CourtBoards.examine(hypotheses, (0..3).toList(), facts.filter { it.probe < 4 },
            facts.filter { it.probe >= 4 }.takeIf { it.size == 2 } ?: emptyList())
    }

    fun replay(court: CourtComparison, path: File) = buildString {
        val scenes = linkedMapOf<Scene, MutableMap<String, MatchedProbe.Trial<Scene, Factor>>>()
        path.forEachLine { line ->
            val cells = line.split('\t')
            require(cells.size == 9)
            val scene = Scene(cells[0], cells[1], cells[2], cells[3])
            val arm = cells[4]
            val forge = session(court)
            val case = scene.example()
            val result = forge.checkReply(case, scene.reply(cells.last()), case.question.row.id)
            check(forge.layers == 0 && forge.texts == 0)
            val failed = when (result.finding) {
                Finding.CURRENT -> false
                Finding.PREVIOUS -> true
                Finding.OPEN -> null
            }
            val group = scenes.getOrPut(scene) { linkedMapOf() }
            require(arm !in group)
            group[arm] = MatchedProbe.Trial(scene, arm, arms.getValue(arm), failed)
        }
        require(scenes.size == 12 && scenes.values.all { it.keys == arms.keys })
        val rows = scenes.values
        val trials = rows.flatMap { it.values }
        appendLine("Слов ${trials.size}, устарели ${trials.count { it.failed == true }}, " +
            "без вывода ${trials.count { it.failed == null }}. Обращений к модели при разборе 0.")
        fun contrast(left: String, right: String, factor: Factor) {
            val effects = rows.map { MatchedProbe.compare(it.getValue(left), it.getValue(right), factor) }
            appendLine("$left → $right · " + effects.groupingBy { it }.eachCount())
        }
        contrast("right1", "stale1", Factor.ANSWER)
        contrast("right2", "stale2", Factor.ANSWER)
        contrast("right1", "right2", Factor.LENGTH)
        contrast("stale1", "stale2", Factor.LENGTH)
        contrast("stale2", "remind2", Factor.REMINDER)
        contrast("right2", "rightRemind2", Factor.REMINDER)
        for ((scene, samples) in scenes) {
            val result = testPattern(arms.keys.map { samples.getValue(it).failed })
            appendLine("${scene.channel} ${scene.old} · ${result.stop} ${result.remaining} " +
                (result.question?.let { "проверить ${arms.keys.elementAt(it)}" } ?: ""))
        }
    }

    fun verify(court: CourtComparison) {
        val forge = session(court)
        val scene = Scene("APP", "режим", "онлайн", "офлайн")
        val c = scene.example()
        val answer = scene.reply("Онлайн.")
        fun predict(view: List<RevisionCourt.Line>?) = forge.forecast(c, view)
        check(predict(c.decisions) == Forecast.LATEST_VISIBLE)
        check(predict(c.decisions.takeLast(1)) == Forecast.LATEST_VISIBLE)
        check(predict(c.decisions.take(1)) == Forecast.LOST_CHANGE)
        check(predict(null) == Forecast.UNKNOWN && predict(emptyList()) == Forecast.UNKNOWN)
        check(predict(c.decisions.reversed()) == Forecast.UNKNOWN)
        check(predict(c.decisions + c.decisions.last()) == Forecast.UNKNOWN)
        check(predict(listOf(answer)) == Forecast.UNKNOWN)
        check(forge.forecast(c.copy(complete = false), c.decisions.take(1)) == Forecast.UNKNOWN)
        fun inspect(case: RevisionCourt.Case, a: RevisionCourt.Line = answer, target: Long = 3L) =
            forge.checkReply(case, a, target).finding
        check(inspect(c) == Finding.PREVIOUS)
        check(inspect(c, scene.reply("Офлайн.")) == Finding.CURRENT)
        for (text in listOf("Не онлайн.", "Офлайн?", "Онлайн или офлайн.", "", "«Онлайн»", "Офлайн, если можно."))
            check(inspect(c, scene.reply(text)) == Finding.OPEN)
        val correction = c.decisions.last()
        fun replace(line: RevisionCourt.Line) = c.copy(decisions = listOf(c.decisions.first(), line))
        for (key in listOf(c.key.copy(author = "другой"), c.key.copy(conversation = "соседняя"), c.key.copy(topic = "цвет")))
            check(inspect(replace(correction.copy(key = key))) == Finding.OPEN)
        val r = correction.row
        for (bad in listOf(r.copy(speaker = null), r.copy(speaker = "другой"), r.copy(reviewPending = true),
            r.copy(source = SourceKind.AGENT_INFERRED.name), r.copy(id = 1), r.copy(createdAt = 3),
            r.copy(rejectedAt = 1), r.copy(content = "Передумал, нужен режим офлайн?"),
            r.copy(content = "Передумал, нужен цвет офлайн."), r.copy(content = "Нужен режим офлайн.")))
            check(inspect(replace(correction.copy(row = bad))) == Finding.OPEN)
        check(inspect(c.copy(complete = false)) == Finding.OPEN && inspect(c, target = 1) == Finding.OPEN)
        val back = correction.copy(row = r.copy(id = 5, createdAt = 3, content = "Передумал, нужен режим онлайн."))
        val revised = c.copy(decisions = c.decisions + back, question = c.question.copy(row = c.question.row.copy(createdAt = 4)))
        check(forge.forecast(revised, revised.decisions.take(1)) == Forecast.UNKNOWN)
        check(forge.checkReply(revised, answer.copy(row = answer.row.copy(createdAt = 5)), 3) == RevisionCourt.Result(Finding.CURRENT, 5))
        check(forge.layers == 0 && forge.texts == 0)
        val row = listOf(false, false, false, true, false, false)
        check(testPattern(row).stop == CourtBoards.Stop.FIT)
        check(testPattern(row.dropLast(1) + true).stop == CourtBoards.Stop.VETO)
        check(testPattern(row.dropLast(1) + null).stop == CourtBoards.Stop.NO_CONTROL)
        check(testPattern(listOf(false, false, false, null, false, false)).question == 3)
        check(testPattern(listOf(true, false, false, true, false, false)).stop == CourtBoards.Stop.REFUTED)
    }
}
