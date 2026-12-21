package com.uroboros.will.forge

/** Один фиксированный вход. Явная цепочка операций или одна связка
 * проверенных фрагментов. Произвольный Kotlin не читаем. */
internal class StagePlan private constructor(
    private val parts: List<ExampleSearch.Program>, private val explicitSteps: Boolean,
) : FunctionParts {
    constructor(a: ExampleSearch.Program, b: ExampleSearch.Program) : this(listOf(a, b), false)

    override val count = parts.size
    override val description = parts.mapIndexed { i, part -> "${i + 1}) ${part.description}" }.joinToString(". ")
    private val names = parts.indices.map { i ->
        when (i) {
            0 -> "prepare"
            parts.lastIndex -> "finish"
            else -> "stage${i + 1}"
        }
    }
    private val positions = parts.indices.map { 2 * (it + 1) }
    override val helpers = parts.mapIndexed { i, part ->
        part.code.replaceFirst("fun transform(", "fun ${names[i]}(")
    }
    private val signature = parts.first().code.substringBefore(" = ") + " = "
    override val entry = signature + names.fold(parts.first().parameter) { value, name -> "$name($value)" }

    /** При проверке границ вход очередной части задан планом. Даже если
     * последующий шаг обнулит результат, ошибку в середине пропустить нельзя. */
    override fun check(source: String, spec: TaskExamples, hidden: Boolean): TaskExamples.Result? {
        if (source != code || parts.any { it.type != spec.type }) return null
        val cases = examples(spec, hidden) ?: return null
        for (i in parts.indices) {
            if (cases[i].check(helpers[i], false)?.matched != cases[i].count) return null
        }
        return total(spec, hidden)
    }

    // Не разворачиваем длинную цепочку в глубокое выражение. Проверяем
    // результат на фактическом выходе предыдущего разобранного выражения.
    private fun total(spec: TaskExamples, hidden: Boolean): TaskExamples.Result? {
        return when (spec) {
            is IntExamples.Spec -> {
                val operations = helpers.map { IntExamples.operation(it) ?: return null }
                spec.check(hidden) { x -> applyAll(operations, x) }
            }
            is StringExamples.Spec -> spec.check(signature +
                parts.fold(parts.first().parameter) { value, part -> part.expression(value) }, hidden)
        }
    }

    private fun <T : Any> applyAll(operations: List<(T) -> T?>, input: T): T? {
        var value = input
        for (op in operations) value = op(value) ?: return null
        return value
    }

    private fun examples(spec: TaskExamples, hidden: Boolean): List<TaskExamples>? {
        return when (spec) {
            is IntExamples.Spec -> {
                var inputs = (if (hidden) spec.controls else spec.examples).map { it.input }
                parts.map { part ->
                    val op = part.intOperation ?: return null
                    val rows = inputs.map { IntExamples.Case(it, op(it)) }
                    inputs = rows.map { it.expected }
                    IntExamples.Spec("", "", rows, emptyList())
                }
            }
            is StringExamples.Spec -> {
                var inputs = (if (hidden) spec.controls else spec.examples).map { it.input }
                parts.map { part ->
                    val op = part.textOperation ?: return null
                    val rows = inputs.map { StringExamples.Case(it, op(it)) }
                    inputs = rows.map { it.expected }
                    StringExamples.Spec("", "", rows, emptyList())
                }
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
     * Ответ относится к конкретному исходнику и тому же плану. */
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
            val line = repair.plan.positions[repair.plan.names.indexOf(change.helper)]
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
        val old = positions.map { lines[it].removePrefix("private ") }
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
                val before = old.map { IntExamples.operation(it) ?: return null }
                val after = parts.map { it.intOperation ?: return null }
                val adjacent = spec.examples.asSequence().flatMap { sequenceOf(it.input - 1, it.input + 1) }
                val inputs = (IntSearch.questions(spec.examples) + adjacent +
                    sequenceOf(Int.MIN_VALUE, Int.MAX_VALUE)).filter { x ->
                    spec.examples.none { it.input == x } && spec.controls.none { it.input == x }
                }
                find(inputs, IntSearch.questions(emptyList()).toList(), { applyAll(before, it) },
                    { x -> after.fold(x) { n, op -> op(n) } }, { it.toString() })
            }
            is StringExamples.Spec -> {
                val before = old.map { StringExamples.parse(it) ?: return null }
                val after = parts.map { it.textOperation ?: return null }
                val inputs = StringSearch.questions(spec.examples).filter { x -> spec.controls.none { it.input == x } }
                find(inputs, StringSearch.questions(emptyList()).toList(), { applyAll(before, it) },
                    { x -> after.fold(x) { text, op -> op(text) } }, { "«$it»" })
            }
        }
    }

    /** Сравниваем исходную цепочку и обе одиночные замены. Если порядок
     * действий выведен только из примеров, иной способ разбиения допустим,
     * пока итог не опровергнут хотя бы на одном открытом входе. */
    private fun jointCheck(lines: List<String>, changed: List<Int>, spec: TaskExamples): Int? {
        val old = positions.map { lines[it].removePrefix("private ") }
        fun <T : Any> inspect(rows: List<Pair<T, T>>, original: List<(T) -> T?>,
                              planned: List<(T) -> T>): Int? {
            fun replace(line: Int) = original.toMutableList().apply {
                val index = positions.indexOf(line)
                this[index] = planned[index]
            }
            val first = replace(changed.first())
            val second = replace(changed.last())
            var originalFailed = false
            var firstFailed = false
            var secondFailed = false
            var compensated: Int? = null
            for ((i, row) in rows.withIndex()) {
                val (x, expected) = row
                val actual = requireNotNull(applyAll(original, x)) {
                    "Исходную цепочку нельзя проверить на примере №${i + 1}."
                }
                val withFirst = applyAll(first, x)
                val withSecond = applyAll(second, x)
                if (actual != expected) originalFailed = true
                if (withFirst != expected) firstFailed = true
                if (withSecond != expected) secondFailed = true
                if (actual == expected && withFirst != null && withSecond != null &&
                    withFirst != expected && withSecond != expected && compensated == null) compensated = i + 1
            }
            require(explicitSteps || (originalFailed && firstFailed && secondFailed)) {
                "Примеры не подтверждают необходимость обеих правок. Уточните порядок действий или добавьте пример."
            }
            return compensated
        }
        return when (spec) {
            is IntExamples.Spec -> inspect(spec.examples.map { it.input to it.expected },
                old.map { requireNotNull(IntExamples.operation(it)) }, parts.map { requireNotNull(it.intOperation) })
            is StringExamples.Spec -> inspect(spec.examples.map { it.input to it.expected },
                old.map { requireNotNull(StringExamples.parse(it)) }, parts.map { requireNotNull(it.textOperation) })
        }
    }

    /** Только форма Кузницы. Для каждой замены нужен отдельный открытый контрпример.
     * Контроль остаётся закрытым до проверки собранной копии. */
    fun repair(source: String, spec: TaskExamples, probeBudget: Int = 0,
               order: ProbeOrder = ProbeOrder(), revision: String? = null): Repair {
        require(spec.count >= 2 && spec.controlCount > 0 && parts.all { it.type == spec.type }) {
            "Для цепочки нужны минимум два открытых примера и отдельный контроль."
        }
        val newline = if ("\r\n" in source) "\r\n" else "\n"
        val body = source.removeSuffix(newline)
        val lines = body.split(newline)
        val expected = code.lines()
        require(lines.size == expected.size && lines[0] == expected[0] &&
            positions.all { lines[it - 1].isEmpty() } && lines.none { '\r' in it || '\n' in it }) {
            "Изменена форма файла или порядок вызовов Кузницы."
        }
        val changed = positions.filter { lines[it] != expected[it] }
        require(changed.size <= 2) { "За один ремонт можно изменить не более двух частей." }
        val samples = requireNotNull(examples(spec, false))
        val changes = mutableListOf<Change>()
        val fixed = lines.toMutableList()
        for ((index, i) in positions.withIndex()) {
            val prefix = expected[i].substringBefore(" = ") + " = "
            require(lines[i].startsWith(prefix)) { "Изменена сигнатура функции." }
            val cases = samples[index]
            val result = requireNotNull(cases.check(lines[i].removePrefix("private "), false)) {
                "Выражение в строке ${i + 1} не удалось проверить."
            }
            if (i !in changed) {
                require(result.matched == cases.count) { "Соседняя функция не прошла проверку." }
                continue
            }
            require(cases.check(helpers[index], false)?.matched == cases.count) {
                "Замена не прошла проверку своей части."
            }
            val helper = names[index]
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
        require(total(spec, false)?.matched == spec.count) { "Порядок действий расходится с примерами." }
        if (changed.isEmpty()) return Repair(this, source, emptyList())
        if (changes.isEmpty()) {
            val index = changed.single()
            val scope = revision?.let { CodePrototype.probeKey(it, index, code, lines[index]) }
            distinguish(source, lines, spec, probeBudget, order, scope)?.let { throw it }
            throw IllegalArgumentException("На доступных входах ошибку не подтвердил. Нужен другой открытый пример.")
        }
        val compensated = if (changes.size == 2) jointCheck(lines, changed, spec) else null
        return Repair(this, fixed.joinToString(newline) + source.substring(body.length), changes, compensated)
    }

    companion object {
        fun fromFragments(parts: List<ExampleSearch.Program>): StagePlan {
            require(parts.size in 2..3 && parts.all { it.type == parts.first().type })
            return StagePlan(parts, explicitSteps = false)
        }

        // Только подсказка для диалога и обнаружения неполной квитанции.
        // Для допуска сравниваем весь файл с планом.
        fun looksStaged(source: String): Boolean {
            val entry = source.lineSequence().first()
            return entry.startsWith("fun transform(") && "= finish(" in entry && "prepare(" in entry
        }

        fun module(goal: String, minimumParts: Int = 2): StagePlan? {
            val groups = IntChain.split(goal) ?: IntChain.parse(goal)?.individual() ?: return null
            // Если попросили больше файлов, разделяем группы по готовым шагам.
            // Пустые файлы и фиктивные операции для заполнения не создаём.
            val parts = if (groups.size < minimumParts) groups.flatMap { it.individual() } else groups
            return StagePlan(parts.map { it.program() }, explicitSteps = true)
        }

        fun from(spec: TaskExamples, search: ExampleSearch.Result?): StagePlan? {
            if (search != null) return search.stages
            if (spec !is IntExamples.Spec) return null
            val chain = IntChain.split(spec.goal) ?: return null
            return StagePlan(chain.map { it.program() }, explicitSteps = true)
        }
    }
}
