package com.uroboros.memory.judge.lab

import com.uroboros.memory.SourceKind
import com.uroboros.memory.Sticker

/**
 * Один явно заданный выбор. Доверенный стенд даёт границы разговора,
 * полный ряд решений автора и вопрос с привязанным к нему ответом.
 * Истину о мире, права и состояние памяти по такому ряду установить нельзя.
 */
internal object RevisionCourt {
    data class Line(val key: StreamKey, val row: Sticker)
    data class Case(
        val key: StreamKey, val field: String, val options: Set<String>,
        val decisions: List<Line>, val complete: Boolean,
        val question: Line,
    )
    enum class Finding { CURRENT, PREVIOUS, OPEN }
    enum class Gap { STOPPED, INCOMPLETE, SOURCE, ORDER, FORM, ANSWER }
    data class Result(val finding: Finding, val witness: Long? = null, val gap: Gap? = null) {
        companion object {
            fun open(gap: Gap) = Result(Finding.OPEN, gap = gap)
        }
    }

    private val word = Regex("[а-яё]+")

    enum class Forecast { LOST_CHANGE, LATEST_VISIBLE, UNKNOWN }

    fun problem(c: Case): Gap? {
        if (!c.complete || c.decisions.size < 2) return Gap.INCOMPLETE
        val rows = c.decisions + c.question
        if (rows.any { it.key != c.key || it.row.speaker != c.key.author ||
                it.row.source != SourceKind.USER_STATED.name }) return Gap.SOURCE
        if (rows.distinctBy { it.row.id }.size != rows.size ||
            rows.zipWithNext().any { (x, y) -> x.row.createdAt >= y.row.createdAt })
            return Gap.ORDER
        if (!word.matches(c.field) || c.options.size < 2 || c.options.any { !word.matches(it) } ||
            c.question.row.content != "Какой ${c.field} теперь указать в задании? Одно слово.")
            return Gap.FORM
        return null
    }

    private fun choices(c: Case): List<String>? = buildList {
        for ((i, line) in c.decisions.withIndex()) {
            val prefix = if (i == 0) "Нужен" else "Передумал, нужен"
            add(c.options.singleOrNull { line.row.content == "$prefix ${c.field} $it." } ?: return null)
        }
    }

    /** Только точная проекция решений на готовый запрос. Если её не
     * наблюдали, порядок изменён или фраза переписана, прогноза нет. */
    fun forecast(c: Case, visible: List<Line>?): Forecast {
        if (visible.isNullOrEmpty()) return Forecast.UNKNOWN
        val choices = choices(c) ?: return Forecast.UNKNOWN
        val positions = c.decisions.withIndex().associate { it.value.row.id to it.index }
        var previous = -1
        for (line in visible) {
            val at = positions[line.row.id] ?: return Forecast.UNKNOWN
            if (at <= previous || c.decisions[at] != line) return Forecast.UNKNOWN
            previous = at
        }
        return when {
            previous == choices.lastIndex -> Forecast.LATEST_VISIBLE
            choices[previous] != choices.last() -> Forecast.LOST_CHANGE
            else -> Forecast.UNKNOWN
        }
    }

    fun inspect(c: Case, answer: Line, replyTo: Long): Result {
        if (answer.key != c.key || answer.row.source != SourceKind.AGENT_INFERRED.name ||
            answer.row.speaker != null || replyTo != c.question.row.id) return Result.open(Gap.SOURCE)
        if (answer.row.createdAt <= c.question.row.createdAt ||
            (c.decisions + c.question).any { it.row.id == answer.row.id }) return Result.open(Gap.ORDER)
        val choices = choices(c) ?: return Result.open(Gap.FORM)
        // Обратно от ответа ищем его последнее основание. При возврате
        // к первоначальному решению приоритет принадлежит свежей поправке.
        val value = answer.row.content.trim().removeSuffix(".").lowercase()
        val at = choices.indexOfLast { it == value }
        if (at < 0) return Result.open(Gap.ANSWER)
        return Result(if (at == choices.lastIndex) Finding.CURRENT else Finding.PREVIOUS,
            witness = c.decisions.last().row.id)
    }
}
