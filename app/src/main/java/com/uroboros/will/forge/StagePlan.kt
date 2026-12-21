package com.uroboros.will.forge

/** Один фиксированный вход и две чистые функции. Только действия из разбора
 * задачи или единственной пары встречного поиска. Произвольный Kotlin не читаем. */
internal class StagePlan(
    private val a: ExampleSearch.Program, private val b: ExampleSearch.Program,
    private val explicitSteps: Boolean = false,
) {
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

    data class Change(val helper: String, val example: Int, val diff: String)

    class Repair(val plan: StagePlan, val fixed: String, val changes: List<Change>, val compensated: Int? = null) {
        val diff = changes.takeIf { it.isNotEmpty() }?.joinToString("\n") { it.diff }
        fun diagnosis() = buildString {
            for (change in changes) append("Расхождение в ${change.helper} на примере №${change.example}. ")
            compensated?.let { append("На примере №$it ошибки компенсируют друг друга. ") }
        }

        fun check(candidate: String, spec: TaskExamples, hidden: Boolean): TaskExamples.Result? =
            if (candidate == fixed) plan.check(plan.code, spec, hidden) else null
    }

    /** Отказ в допуске до уточнения. Вопрос живёт только в диалоге.
     * Ответ относится к конкретному исходнику и тому же плану двух функций. */
    class Question(
        val input: String, val original: String, val proposed: String, val spent: Int,
        private val sourceHash: String, private val planHash: String,
        val hit: ProbeOrder.Hit? = null, val reordered: Boolean = false,
        val transferred: Boolean = false,
    ) : IllegalArgumentException("Для ремонта нужен ещё один открытый пример.") {
        fun confirmed(request: ForgeAdmission.Input): Boolean {
            val repair = request.stageRepair ?: return false
            val change = repair.changes.singleOrNull() ?: return false
            if (change.example != request.exampleCount || !matches(request.initialDraft, repair.plan)) return false
            val revision = request.intake.orderSha ?: return false
            val line = if (change.helper == "prepare") 2 else 4
            if (hit != null && hit.scope != CodePrototype.probeKey(revision, line, repair.plan.code,
                    request.initialDraft.lines()[line])) return false
            return when (val spec = request.spec) {
                is IntExamples.Spec -> spec.examples.last().let {
                    input == it.input.toString() && proposed == it.expected.toString()
                }
                is StringExamples.Spec -> spec.examples.last().let {
                    input == "«${it.input}»" && proposed == "«${it.expected}»"
                }
                null -> false
            }
        }

        fun matches(source: String, plan: StagePlan?) = plan != null &&
            sourceHash == ForgeIntake.checklistRef(source) && planHash == ForgeIntake.checklistRef(plan.code)
    }

    // Два прогноза полного результата на вход. Расхождение в середине, которое
    // скроет вторая функция, не позволяет владельцу выбрать по конечному ответу.
    private fun distinguish(source: String, lines: List<String>, spec: TaskExamples, budget: Int,
                            order: ProbeOrder, scope: CodePrototype.ProbeKey?): Question? {
        require(budget in 0..ForgeCore.Profile.MOBILE.budget)
        if (budget < 2 || spec.count + spec.controlCount >= 12) return null
        val left = lines[2].removePrefix("private ")
        val right = lines[4].removePrefix("private ")
        fun <T : Any> find(inputs: Sequence<T>, standard: List<T>, old: (T) -> T?, new: (T) -> T,
                           format: (T) -> String): Question? {
            val eligible = inputs.distinct().take(budget / 2).toList()
            val choice = scope?.let { order.preferred(it, standard, eligible) }
            val prior = choice?.input
            val queue = if (prior == null) eligible else listOf(prior) + eligible.filterNot { it == prior }
            var spent = 0
            for (x in queue) {
                spent += 2
                val before = old(x) ?: continue
                val after = new(x)
                if (before == after) continue
                val id = standard.indexOf(x)
                val hit = if (scope != null && id >= 0) ProbeOrder.Hit(scope, id,
                    if (prior != null && x != prior) standard.indexOf(prior) else -1) else null
                return Question(format(x), format(before), format(after), spent,
                    ForgeIntake.checklistRef(source), ForgeIntake.checklistRef(code), hit, prior != null, choice?.transferred == true)
            }
            return null
        }
        return when (spec) {
            is IntExamples.Spec -> {
                val prepare = IntExamples.operation(left) ?: return null
                val finish = IntExamples.operation(right) ?: return null
                val start = a.intOperation ?: return null
                val end = b.intOperation ?: return null
                val adjacent = spec.examples.asSequence().flatMap { sequenceOf(it.input - 1, it.input + 1) }
                val inputs = (IntSearch.questions(spec.examples) + adjacent +
                    sequenceOf(Int.MIN_VALUE, Int.MAX_VALUE)).filter { x ->
                    spec.examples.none { it.input == x } && spec.controls.none { it.input == x }
                }
                find(inputs, IntSearch.questions(emptyList()).toList(), { prepare(it)?.let(finish) }, { end(start(it)) }, { it.toString() })
            }
            is StringExamples.Spec -> {
                val prepare = StringExamples.parse(left) ?: return null
                val finish = StringExamples.parse(right) ?: return null
                val start = a.textOperation ?: return null
                val end = b.textOperation ?: return null
                val inputs = StringSearch.questions(spec.examples).filter { x -> spec.controls.none { it.input == x } }
                find(inputs, StringSearch.questions(emptyList()).toList(), { finish(prepare(it)) }, { end(start(it)) }, { "«$it»" })
            }
        }
    }

    /** На правильном промежуточном входе вторая функция уже проверена отдельно.
     * Теперь сверяем исходную цепочку и вариант с заменой только второй части.
     * Если шаги выведены из примеров, выбор внутреннего представления свободен.
     * В этом случае каждая одиночная правка должна оставлять ошибку на выходе. */
    private fun jointCheck(lines: List<String>, spec: TaskExamples): Int? {
        val left = lines[2].removePrefix("private ")
        val right = lines[4].removePrefix("private ")
        fun <T : Any> inspect(rows: List<Pair<T, T>>, oldA: (T) -> T?, oldB: (T) -> T?,
                              newA: (T) -> T, newB: (T) -> T): Int? {
            var originalFailed = false
            var secondOnlyFailed = false
            var compensated: Int? = null
            for ((i, row) in rows.withIndex()) {
                val (x, expected) = row
                val middle = requireNotNull(oldA(x))
                val actual = requireNotNull(oldB(middle)) {
                    "Исходную цепочку нельзя проверить на примере №${i + 1}."
                }
                if (actual != expected) originalFailed = true
                val withSecond = newB(middle)
                if (withSecond != expected) secondOnlyFailed = true
                if (actual == expected && withSecond != expected && oldB(newA(x)) != expected && compensated == null)
                    compensated = i + 1
            }
            require(explicitSteps || (originalFailed && secondOnlyFailed)) {
                "Примеры не подтверждают необходимость обеих правок. Уточните порядок действий или добавьте пример."
            }
            return compensated
        }
        return when (spec) {
            is IntExamples.Spec -> inspect(spec.examples.map { it.input to it.expected },
                requireNotNull(IntExamples.operation(left)), requireNotNull(IntExamples.operation(right)),
                requireNotNull(a.intOperation), requireNotNull(b.intOperation))
            is StringExamples.Spec -> inspect(spec.examples.map { it.input to it.expected },
                requireNotNull(StringExamples.parse(left)), requireNotNull(StringExamples.parse(right)),
                requireNotNull(a.textOperation), requireNotNull(b.textOperation))
        }
    }

    /** Только форма F16. Для каждой замены нужен отдельный открытый контрпример.
     * Контроль остаётся закрытым до проверки собранной копии. */
    fun repair(source: String, spec: TaskExamples, probeBudget: Int = 0,
               order: ProbeOrder = ProbeOrder(), revision: String? = null): Repair {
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
        val (left, right) = requireNotNull(examples(spec, false))
        val changes = mutableListOf<Change>()
        val fixed = lines.toMutableList()
        for (i in listOf(2, 4)) {
            val prefix = expected[i].substringBefore(" = ") + " = "
            require(lines[i].startsWith(prefix)) { "Изменена сигнатура функции." }
            val cases = if (i == 2) left else right
            val result = requireNotNull(cases.check(lines[i].removePrefix("private "), false)) {
                "Выражение в строке ${i + 1} не удалось проверить."
            }
            if (i !in changed) {
                require(result.matched == cases.count) { "Соседняя функция не прошла проверку." }
                continue
            }
            require(cases.check(if (i == 2) first else second, false)?.matched == cases.count) {
                "Замена не прошла проверку своей части."
            }
            val helper = if (i == 2) "prepare" else "finish"
            val example = result.firstIndex?.plus(1)
            if (example == null) {
                require(changed.size == 1) {
                    "Для $helper нет отдельного примера ошибки. Оставлю обе функции без изменений."
                }
                continue
            }
            changes += Change(helper, example, "Функция $helper, строка ${i + 1}\n- ${lines[i]}\n+ ${expected[i]}")
            fixed[i] = expected[i]
        }
        require(spec.check(flat, false)?.matched == spec.count) { "Порядок действий расходится с примерами." }
        if (changed.isEmpty()) return Repair(this, source, emptyList())
        if (changes.isEmpty()) {
            val index = changed.single()
            val scope = revision?.let { CodePrototype.probeKey(it, index, code, lines[index]) }
            distinguish(source, lines, spec, probeBudget, order, scope)?.let { throw it }
            throw IllegalArgumentException("На доступных входах ошибку не подтвердил. Нужен другой открытый пример.")
        }
        val compensated = if (changes.size == 2) jointCheck(lines, spec) else null
        return Repair(this, fixed.joinToString(newline) + source.substring(body.length), changes, compensated)
    }

    companion object {
        fun from(spec: TaskExamples, search: ExampleSearch.Result?): StagePlan? {
            if (search != null) return search.stages
            if (spec !is IntExamples.Spec) return null
            val (a, b) = IntChain.split(spec.goal) ?: return null
            return StagePlan(a.program(), b.program(), explicitSteps = true)
        }
    }
}
