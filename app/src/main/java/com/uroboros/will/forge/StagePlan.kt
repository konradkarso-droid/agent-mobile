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
        val (left, right) = examples(spec, hidden) ?: return null
        if (left.check(first, false)?.matched != left.count ||
            right.check(second, false)?.matched != right.count) return null
        return spec.check(flat, hidden)
    }

    // Вторая функция получает правильные промежуточные значения даже при
    // ошибке в первой. Иначе один дефект мог бы выглядеть как два.
    private fun examples(spec: TaskExamples, hidden: Boolean): Pair<TaskExamples, TaskExamples>? {
        return when (spec) {
            is IntExamples.Spec -> {
                val start = a.intOperation ?: return null
                val end = b.intOperation ?: return null
                val rows = if (hidden) spec.controls else spec.examples
                val via = rows.map { IntExamples.Case(it.input, start(it.input)) }
                val out = via.map { IntExamples.Case(it.expected, end(it.expected)) }
                IntExamples.Spec("", "", via, emptyList()) to IntExamples.Spec("", "", out, emptyList())
            }
            is StringExamples.Spec -> {
                val start = a.textOperation ?: return null
                val end = b.textOperation ?: return null
                val rows = if (hidden) spec.controls else spec.examples
                val via = rows.map { StringExamples.Case(it.input, start(it.input)) }
                val out = via.map { StringExamples.Case(it.expected, end(it.expected)) }
                StringExamples.Spec("", "", via, emptyList()) to StringExamples.Spec("", "", out, emptyList())
            }
        }
    }

    class Repair(val plan: StagePlan, val fixed: String, val helper: String?, val example: Int?,
                 val diff: String?) {
        fun check(candidate: String, spec: TaskExamples, hidden: Boolean): TaskExamples.Result? =
            if (candidate == fixed) plan.check(plan.code, spec, hidden) else null
    }

    /** Только точная форма F16 с одним изменённым выражением. Любое отличие
     * входа, подписей или второй части запрещает замену. Никаких ответов контроля. */
    fun repair(source: String, spec: TaskExamples): Repair {
        require(spec.count >= 2 && spec.controlCount > 0 && spec.type == a.type && a.type == b.type) {
            "Для двух функций нужны минимум два открытых примера и отдельный контроль."
        }
        val newline = if ("\r\n" in source) "\r\n" else "\n"
        val body = source.removeSuffix(newline)
        val lines = body.split(newline)
        val expected = code.lines()
        require(lines.size == 5 && lines[0] == expected[0] && lines[1].isEmpty() && lines[3].isEmpty() &&
            lines.none { '\r' in it || '\n' in it }) { "Изменена форма файла или порядок вызовов Кузницы." }
        val changed = listOf(2, 4).filter { lines[it] != expected[it] }
        require(changed.size <= 1) { "Обе функции отличаются от плана. Не могу ограничиться одной правкой." }
        val (left, right) = requireNotNull(examples(spec, false))
        val index = changed.singleOrNull()
        var example: Int? = null
        for (i in listOf(2, 4)) {
            val prefix = expected[i].substringBefore(" = ") + " = "
            require(lines[i].startsWith(prefix)) { "Изменена сигнатура функции." }
            val cases = if (i == 2) left else right
            val result = requireNotNull(cases.check(lines[i].removePrefix("private "), false)) {
                "Выражение в строке ${i + 1} не удалось проверить."
            }
            if (i == index) {
                example = requireNotNull(result.firstIndex) {
                    "Открытые примеры не показывают ошибку. Нужен различающий пример."
                } + 1
            } else require(result.matched == cases.count) { "Соседняя функция не прошла проверку." }
        }
        if (index != null) {
            val cases = if (index == 2) left else right
            require(cases.check(if (index == 2) first else second, false)?.matched == cases.count) {
                "Замена не прошла проверку своей части."
            }
        }
        require(spec.check(flat, false)?.matched == spec.count) { "Порядок действий расходится с примерами." }
        if (index == null) return Repair(this, source, null, null, null)
        val helper = if (index == 2) "prepare" else "finish"
        val fixed = lines.toMutableList().apply { set(index, expected[index]) }.joinToString(newline) +
            source.substring(body.length)
        val diff = "Функция $helper, строка ${index + 1}\n- ${lines[index]}\n+ ${expected[index]}"
        return Repair(this, fixed, helper, example, diff)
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
