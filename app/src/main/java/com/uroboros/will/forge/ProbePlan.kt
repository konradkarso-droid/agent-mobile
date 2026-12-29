package com.uroboros.will.forge

/**
 * Одна проверка по текущему заданию. Проверяет арифметику выражения на заданных
 * входах. Успех не доказывает компилируемость или поведение остальной программы.
 * Ожидания остаются в приложении, исполнитель получает только исходник и входы.
 */
internal class ProbePlan private constructor(
    val source: String,
    private val shown: List<IntExamples.Case>,
    private val held: List<IntExamples.Case>,
    private val inferred: Boolean = false,
) {
    private val cases = shown + held
    // Объявленные пробы при неизвестной цели. Значений ответа у них нет.
    val inputs get() = if (cases.isEmpty()) intArrayOf(-3, 0, 1, 3) else IntArray(cases.size) { cases[it].input }

    fun report(values: IntArray): String {
        val points = inputs
        if (values.size != points.size) return "Результат неполный. Проверка не засчитана."
        if (cases.isEmpty()) {
            val examples = points.indices.joinToString { "${points[it]} → ${values[it]}" }
            return "Проверил выражение на своих входах. $examples. Требование к результату неизвестно, правильность не установлена."
        }
        val errors = cases.indices.filter { values[it] != cases[it].expected }
        val visible = errors.count { it < shown.size }
        val title = if (errors.isEmpty()) "На этих входах всё совпало." else "Есть расхождение."
        val details = errors.firstOrNull()?.let { index ->
            val row = cases[index]
            "\nВход ${row.input}, ожидалось ${row.expected}, получено ${values[index]}."
        }.orEmpty()
        val origin = if (inferred) "Сам вывел примеры из описания. Мог ошибиться в условии."
            else "Ожидания взяты из задания."
        return "$title Примеры — ${shown.size - visible}/${shown.size}, " +
            "контроль — ${held.size - (errors.size - visible)}/${held.size}.$details\n" +
            "$origin Файл не собирался и не запускался."
    }

    companion object {
        // Те же объявленные пределы, что у IntExamples и TaskExamples.
        const val SOURCE_LIMIT = 2048
        const val INPUT_LIMIT = 12
        // Запас на знаки минуса, стрелки и пробелы в 12 парах.
        const val ROW_LIMIT = 512

        private val stop = Regex("""(?iu)\b(?:стоп|отмена|не\s+(?:проверя|запуска|исследу|выполня|счита)\p{L}*|без\s+(?:провер|запуск|выполн)\p{L}*|do not|don't|skip|no checks?)\b""")
        private val kotlin = Regex("""(?:public\s+)?fun\s+\w+\s*\(\s*\w+\s*:\s*Int\s*\)""")
        private val python = Regex("""def[ \t]+\w+[ \t]*\([ \t]*\w+(?:[ \t]*:[ \t]*int)?[ \t]*\)[ \t]*(?:->[ \t]*int[ \t]*)?:\s*return\b""")

        /** Текст задания и ответ разделены. Числа из программы никогда не становятся эталоном. */
        fun automatic(task: String, raw: String): ProbePlan? {
            if (task.length > 4096 || raw.length !in 1..SOURCE_LIMIT || stop.containsMatchIn(task) ||
                "://" in task || '\u0000' in raw) return null
            val code = raw.trim()
            val py = python.find(code)?.range?.first == 0
            if (!py && kotlin.find(code)?.range?.first != 0) return null
            if (code.lineSequence().drop(1).any { it.trimStart().startsWith("fun ") || it.trimStart().startsWith("def ") }) return null
            if (TaskExamples.marked(task)) {
                val spec = TaskExamples.parse(task) as? IntExamples.Spec ?: return null
                if (spec.examples.isEmpty() || spec.controls.isEmpty() ||
                    TestStrength.conflict(spec.goal, spec.examples + spec.controls) != null) return null
                return ProbePlan(code, spec.examples, spec.controls)
            }
            // Эталон выводится из задачи до вычисления результата. Общая трактовка
            // условия не превращается в свидетельство от второго источника.
            val goal = task.replace(Regex("""(?iu)\b(?:на\s+)?(?:python|питоне|kotlin|котлине)\b"""), " ").trim()
            val preset = if (ForgeRepair.validTask(goal)) FirstDraft.preset(goal) else null
            if (preset != null) {
                val checked = prepare(code, FirstDraft.strongerExamples(goal, preset), preset.held)
                if (checked != null) return ProbePlan(code, checked.shown, checked.held, inferred = true)
            }
            return ProbePlan(code, emptyList(), emptyList())
        }

        /** Учитываем только одну цельную функцию из окончательного ответа. */
        fun answer(task: String, answer: String): ProbePlan? {
            if (answer.length > 4096) return null
            val lines = answer.trim().lines()
            val marks = lines.indices.filter { lines[it].trim().startsWith("```") }
            if (marks.isEmpty()) return automatic(task, answer)
            if (marks.size != 2 || lines[marks[1]].trim() != "```") return null
            val tag = lines[marks[0]].trim().lowercase()
            val body = lines.subList(marks[0] + 1, marks[1]).joinToString("\n").trim()
            val tags = if (body.startsWith("def")) setOf("```py", "```python", "```python3") else setOf("```kt", "```kotlin")
            if (tag != "```" && tag !in tags) return null
            return automatic(task, body)
        }

        fun prepare(source: String, examples: String, control: String): ProbePlan? {
            if (source.length !in 1..SOURCE_LIMIT || source.isBlank() ||
                examples.length !in 1..ROW_LIMIT || control.length !in 1..ROW_LIMIT) return null
            val shown = IntExamples.rows(examples) ?: return null
            val held = IntExamples.rows(control) ?: return null
            if (!valid((shown + held).map { it.input }.toIntArray())) return null
            return ProbePlan(source, shown, held)
        }

        private fun valid(inputs: IntArray) =
            inputs.size in 2..INPUT_LIMIT && inputs.distinct().size == inputs.size

        /** Только внутри изолированного исполнителя. Отказ любой строки отменяет всю оценку. */
        fun compute(source: String, inputs: IntArray): IntArray? {
            if (source.length !in 1..SOURCE_LIMIT || !valid(inputs)) return null
            val operation = if (source.startsWith("def")) PythonExpression.operation(source)
                else IntExamples.operation(source)
            if (operation == null) return null
            return IntArray(inputs.size) { operation(inputs[it]) ?: return null }
        }
    }
}
