package com.uroboros.will.forge

/** Один тип примеров на задачу. Модель получает только prompt, включая при ремонте. */
internal sealed class TaskExamples(
    val goal: String, val prompt: String, val count: Int, val controlCount: Int, val type: String,
) {
    data class Result(val total: Int, val matched: Int, val firstError: String?, val firstIndex: Int? = null) {
        fun describe() = "по выражению совпало $matched/$total" +
            (firstError?.let { " · $it" } ?: "")
    }

    abstract fun check(code: String, hidden: Boolean): Result?

    companion object {
        private val marker = Regex("""(?:^|\s)пример(?:ы)?\s*:""", RegexOption.IGNORE_CASE)
        private val control = Regex("""(?:^|\s)контроль\s*:""", RegexOption.IGNORE_CASE)

        fun marked(task: String) = marker.containsMatchIn(task) || control.containsMatchIn(task)

        fun parse(task: String): TaskExamples? {
            val hidden = control.find(task)
            val prompt = if (hidden == null) task else task.substring(0, hidden.range.first).trimEnd()
            val start = marker.find(prompt) ?: return if (hidden == null)
                IntExamples.Spec(task, task, emptyList(), emptyList()) else null
            val goal = prompt.substring(0, start.range.first).trimEnd()
            if (goal.isBlank()) return null
            val visible = prompt.substring(start.range.last + 1).trim()
            val held = hidden?.let { task.substring(it.range.last + 1).trim() }
            return if (visible.startsWith('"') || visible.startsWith('«')) {
                val shown = StringExamples.rows(visible) ?: return null
                val controls = if (held == null) emptyList() else StringExamples.rows(held) ?: return null
                if (!valid((shown + controls).map { it.input })) return null
                StringExamples.Spec(goal, prompt, shown, controls)
            } else {
                val shown = IntExamples.rows(visible) ?: return null
                val controls = if (held == null) emptyList() else IntExamples.rows(held) ?: return null
                if (!valid((shown + controls).map { it.input })) return null
                IntExamples.Spec(goal, prompt, shown, controls)
            }
        }

        private fun <T> valid(inputs: List<T>) = inputs.size in 1..12 && inputs.distinct().size == inputs.size
    }
}
