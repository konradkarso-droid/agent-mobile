package com.uroboros.memory.judge.lab

import com.uroboros.memory.judge.MemoryJudge
import com.uroboros.memory.judge.lab.KnowledgeForge.Stage
import com.uroboros.memory.judge.lab.KnowledgeForge.Ticket
import com.uroboros.memory.judge.lab.LateCourt.Observation
import java.nio.file.Files
import java.nio.file.Path
import java.time.YearMonth

/** Один пакет событий стенда. До успешной записи не выдаём подтверждений.
 * Не печатаем исходные реплики, ключи или строки из исключений разбора. */
internal object LessonReplay {
    fun run(path: Path, shadow: ShadowCourt, lines: Sequence<String>): String {
        val loop = if (Files.notExists(path)) LateCourt(shadow) else LateCourt.restore(path, shadow)
        var changed = false
        val report = StringBuilder()
        for ((i, line) in lines.withIndex()) {
            require(i < 8192 && line.length <= 8192)
            val fields = line.split('\t')
            val key = StreamKey(fields[1], fields[2], fields[3])
            val values = fields.drop(4)
            fun number(n: Int) = values[n].toLong().also { require(it > 0) }
            fun optional(n: Int) = if (values[n] == "-") null else number(n)
            fun observation(n: Int) = Observation(values[n], values[n + 1], values[n + 2],
                values[n + 3].toBooleanStrict())
            val result = when (fields.first()) {
                "watch" -> {
                    require(values.size == 6)
                    val ticket = when (val code = values[2]) {
                        "OUTSIDE", "DROP" -> Ticket(Stage.valueOf(code), "")
                        else -> {
                            require(code.length == 2 && code.all { it in '1'..'4' })
                            Ticket(Stage.READ, "", judgement = MemoryJudge.Judgement(code[0], code[1],
                                MemoryJudge.verdictOf(code[0], code[1])))
                        }
                    }
                    val month = values[3].takeUnless { it == "-" }?.let { YearMonth.parse(it) }
                    loop.watch(key, number(0), number(1), values[4], values[5], ticket, month)
                }
                "hear" -> {
                    require(values.size == 4)
                    loop.hear(number(0), key, optional(1), values[3], optional(2))
                }
                "verify" -> {
                    require(values.size == 11)
                    loop.verify(number(0), key, number(1), optional(2), observation(3), observation(7))
                }
                "status" -> {
                    require(values.size == 1)
                    loop.status(key, number(0))
                }
                else -> error("Неизвестный тип события")
            }
            if (fields.first() != "status") changed = true
            report.append("${i + 1} · ")
            if (result == null) report.appendLine("Нет однозначного нового показания или адреса.")
            else with(result) {
                report.append("Пара $pair · $step · первый $first")
                next?.let { report.append(" · следующий $it") }
                review?.let { report.append(" · $it · было $previous") }
                if (causes.isNotEmpty()) report.append(if (review == LateCourt.Review.SUSPENDED)
                    " · версия $causes" else " · подтверждено $causes")
                finding?.let { report.append(" · $it") }
                if (affected.isNotEmpty()) report.append(" · изменился бы первый вопрос у $affected")
                report.appendLine()
            }
        }
        if (changed) loop.save(path)
        return report.toString()
    }
}
