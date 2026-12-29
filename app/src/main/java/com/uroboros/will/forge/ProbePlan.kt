package com.uroboros.will.forge

/**
 * Один снимок из окна владельца. Проверяет арифметику выражения на заданных
 * входах. Успех не доказывает компилируемость или поведение остальной программы.
 * Ожидания остаются в приложении, исполнитель получает только исходник и входы.
 */
internal class ProbePlan private constructor(
    val source: String,
    private val shown: List<IntExamples.Case>,
    private val held: List<IntExamples.Case>,
) {
    private val cases = shown + held
    val inputs get() = IntArray(cases.size) { cases[it].input }

    fun report(values: IntArray): String {
        if (values.size != cases.size) return "Результат неполный. Проверка не засчитана."
        val errors = cases.indices.filter { values[it] != cases[it].expected }
        val visible = errors.count { it < shown.size }
        val title = if (errors.isEmpty()) "На этих входах всё совпало." else "Есть расхождение."
        val details = errors.firstOrNull()?.let { index ->
            val row = cases[index]
            "\nВход ${row.input}, ожидалось ${row.expected}, получено ${values[index]}."
        }.orEmpty()
        return "$title Примеры — ${shown.size - visible}/${shown.size}, " +
            "контроль — ${held.size - (errors.size - visible)}/${held.size}.$details\n" +
            "Проверено выражение по вашим числам. Файл не собирался и не запускался."
    }

    companion object {
        // Те же объявленные пределы, что у IntExamples и TaskExamples.
        const val SOURCE_LIMIT = 2048
        const val INPUT_LIMIT = 12
        // Запас на знаки минуса, стрелки и пробелы в 12 парах.
        const val ROW_LIMIT = 512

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
