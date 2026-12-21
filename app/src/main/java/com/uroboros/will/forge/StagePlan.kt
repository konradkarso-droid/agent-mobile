package com.uroboros.will.forge

/** Один фиксированный вход и две чистые функции. Только действия из разбора
 * задачи или единственной пары встречного поиска. Произвольный Kotlin не читаем. */
internal class StagePlan(private val a: ExampleSearch.Program, private val b: ExampleSearch.Program) {
    val description = "1) ${a.description}. 2) ${b.description}"
    private val signature = "fun transform(${a.parameter}: ${a.type}): ${a.type} = "
    private val first = a.code.replaceFirst("fun transform(", "fun prepare(")
    private val second = b.code.replaceFirst("fun transform(", "fun finish(")
    val code = signature + "finish(prepare(${a.parameter}))\n\nprivate $first\n\nprivate $second"
    private val flat = signature + b.expression(a.expression(a.parameter))

    fun matchesOpen(spec: TaskExamples) = spec.count >= 2 && spec.controlCount > 0 &&
        check(code, spec, false)?.matched == spec.count

    /** Вторая операция может скрыть ошибку первой (например, ограничением
     * диапазона). Сверяем каждое выражение со своим действием до сравнения
     * всей цепочки с ответом пользователя. Код связки должен совпасть целиком. */
    fun check(source: String, spec: TaskExamples, hidden: Boolean): TaskExamples.Result? {
        if (source != code || a.type != spec.type || b.type != spec.type) return null
        when (spec) {
            is IntExamples.Spec -> {
                val start = a.intOperation ?: return null
                val end = b.intOperation ?: return null
                val rows = if (hidden) spec.controls else spec.examples
                val via = rows.map { IntExamples.Case(it.input, start(it.input)) }
                val out = via.map { IntExamples.Case(it.expected, end(it.expected)) }
                if (IntExamples.check(first, via)?.matched != rows.size ||
                    IntExamples.check(second, out)?.matched != rows.size) return null
            }
            is StringExamples.Spec -> {
                val start = a.textOperation ?: return null
                val end = b.textOperation ?: return null
                val prepare = StringExamples.parse(first) ?: return null
                val finish = StringExamples.parse(second) ?: return null
                for (row in if (hidden) spec.controls else spec.examples) {
                    val via = start(row.input)
                    if (prepare(row.input) != via || finish(via) != end(via)) return null
                }
            }
        }
        return spec.check(flat, hidden)
    }

    companion object {
        fun from(spec: TaskExamples, search: ExampleSearch.Result?): StagePlan? {
            if (search != null) return search.stages
            if (spec !is IntExamples.Spec) return null
            val (a, b) = IntChain.split(spec.goal) ?: return null
            return StagePlan(a.program(), b.program())
        }
    }
}
