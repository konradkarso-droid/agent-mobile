package com.uroboros.will.forge

import com.uroboros.will.forge.StagePlan.Fault

/** Один путь допуска, сборки и повторной проверки для цепочки и графа. */
internal sealed interface FunctionPlan {
    val count: Int
    val code: String
    val description: String
    fun check(source: String, spec: TaskExamples, hidden: Boolean): TaskExamples.Result?
    fun matchesOpen(spec: TaskExamples) = spec.count >= 2 && spec.controlCount > 0 &&
        check(code, spec, false)?.matched == spec.count

    companion object {
        // Допуск, повтор перед компиляцией и выдача читают один план.
        fun repair(source: String, spec: TaskExamples, search: ExampleSearch.Result?,
                   probeBudget: Int = 0, order: ProbeOrder = ProbeOrder(),
                   revision: String? = null, preferSeparate: Boolean = false): StagePlan.Repair? =
            when (val plan = from(spec, search)) {
                is StagePlan -> plan.repair(source, spec, probeBudget, order, revision, preferSeparate)
                is FunctionGraph -> plan.repair(source, spec)
                else -> null
            }

        fun from(spec: TaskExamples, search: ExampleSearch.Result?): FunctionPlan? =
            when {
                KotlinModule.requested(spec.goal) ->
                    if (spec is IntExamples.Spec && search == null) KotlinModule.from(spec.goal) else null
                else -> StagePlan.from(spec, search) ?: if (spec is IntExamples.Spec && search == null)
                    FunctionGraph.parse(spec.goal) else null
            }
    }
}

/** Зависимость задаёт конкретное значение. Два результата типа Int могут
 * иметь разный смысл. Ноль обозначает внешний вход. Имена в Kotlin строятся
 * только из проверенных номеров, текст просьбы в файл не попадает. */
internal class FunctionGraph private constructor(val order: List<Node>) : FunctionParts {
    enum class Join(val label: String, val expression: String) {
        SUM("сложить", "a + b"), DIFFERENCE("вычесть второе из первого", "a - b"),
        MAX("выбрать большее", "maxOf(a, b)"), MIN("выбрать меньшее", "minOf(a, b)");

        fun apply(a: Int, b: Int) = when (this) {
            SUM -> a + b
            DIFFERENCE -> a - b
            MAX -> maxOf(a, b)
            MIN -> minOf(a, b)
        }
    }

    sealed class Node(val id: Int, val inputs: List<Int>) {
        abstract val function: String
        abstract val label: String
        abstract fun expected(values: Map<Int, Int>): Int
        abstract fun verifier(text: String = function): (Map<Int, Int>) -> Int?
    }

    class Part(id: Int, private val input: Int, val chain: IntChain) : Node(id, listOf(input)) {
        override val function = "fun part$id(n: Int): Int = " + chain.expression("n")
        override val label = chain.description
        override fun expected(values: Map<Int, Int>) = chain.apply(values.getValue(input))
        override fun verifier(text: String): (Map<Int, Int>) -> Int? {
            val read = requireNotNull(IntExamples.operation(text)) { "Не удалось разобрать выражение part$id." }
            return { read(it.getValue(input)) }
        }
    }

    class Merge(id: Int, private val left: Int, private val right: Int, val join: Join) :
        Node(id, listOf(left, right)) {
        override val function = "fun part$id(a: Int, b: Int): Int = " + join.expression
        override val label = join.label
        override fun expected(values: Map<Int, Int>) = join.apply(values.getValue(left), values.getValue(right))
        override fun verifier(text: String): (Map<Int, Int>) -> Int? {
            val read = requireNotNull(binaryOperation(text)) { "Неизвестный способ объединения ветвей в part$id." }
            return { read(it.getValue(left), it.getValue(right)) }
        }
    }

    override val count = order.size
    override val description = order.joinToString(". ") { node ->
        val sources = node.inputs.joinToString(" и ") { if (it == 0) "вход" else "№$it" }
        "№${node.id} · $sources → ${node.label}"
    }
    private fun Node.callLine(arguments: List<Int> = inputs): String {
        val args = arguments.joinToString { if (it == 0) "n" else "v$it" }
        return "    val v$id = part$id($args)"
    }

    override val entry = buildString {
        appendLine("fun transform(n: Int): Int {")
        for (node in order) appendLine(node.callLine())
        appendLine("    return v${order.last().id}")
        append("}")
    }
    override val helpers = order.map { it.function }

    // На каждом входе результат общей части запоминается ровно один раз.
    // Ошибка в ветке должна остановить проверку, даже если min/max скрыл её.
    private fun evaluate(input: Int, checks: List<(Map<Int, Int>) -> Int?>? = null): Int? {
        val values = mutableMapOf(0 to input)
        for ((i, node) in order.withIndex()) {
            val value = node.expected(values)
            if (checks != null && checks[i](values) != value) return null
            values[node.id] = value
        }
        return values.getValue(order.last().id)
    }

    override fun check(source: String, spec: TaskExamples, hidden: Boolean): TaskExamples.Result? {
        if (source != code || spec !is IntExamples.Spec) return null
        val checks = order.map { it.verifier() }
        return spec.check(hidden) { evaluate(it, checks) }
    }

    /** Для явного плана F23. На доске А каждую часть проверяем на
     * правильном входе. Ошибка общего узла не должна сделать виноватыми
     * обе ветви. На Б по очереди отменяем правки и доходим до выхода.
     * Минимум, максимум или разность могут скрыть сбой. */
    fun repair(source: String, spec: TaskExamples): StagePlan.Repair {
        require(spec is IntExamples.Spec && matchesOpen(spec)) {
            "Для ветвей нужны два открытых примера по заданию и отдельный контроль."
        }
        val newline = if ("\r\n" in source) "\r\n" else "\n"
        val body = source.removeSuffix(newline)
        val lines = body.split(newline)
        val expected = code.lines()
        val firstHelper = entry.lines().size + 1
        val helpersAt = order.indices.map { firstHelper + 2 * it }
        require(lines.size == expected.size) { "Изменена форма файла Кузницы." }
        // В точной форме F23 можно отличить перестановку двух известных
        // значений от произвольной перепривязки входов. На одном узле
        // исправляем либо вызов, либо тело. Две инверсии уже дают верный ответ.
        val positions = helpersAt.toMutableList()
        val faults = Array(count) { Fault.VALUE }
        for ((i, node) in order.withIndex()) {
            val call = i + 1
            val helper = helpersAt[i]
            if (lines[call] == expected[call]) {
                if (node is Merge && node.join == Join.DIFFERENCE &&
                    lines[helper] == expected[helper].replace("a - b", "b - a")) faults[i] = Fault.ORDER
                continue
            }
            require(lines[helper] == expected[helper]) { "В одной части изменены и вызов, и выражение." }
            // Узел по-прежнему получает тот же вход. Не достраиваем строки
            // по догадке и не разрешаем подмену соседней функцией.
            val fault = when (node) {
                is Part -> {
                    val arg = node.inputs.single().let { if (it == 0) "n" else "v$it" }
                    val prefix = "    val v${node.id} = "
                    val fn = "part${node.id}"
                    when (lines[call]) {
                        prefix + arg -> Fault.SKIP
                        prefix + "$fn($fn($arg))" -> Fault.TWICE
                        else -> null
                    }
                }
                is Merge -> if (node.join == Join.DIFFERENCE &&
                    lines[call] == node.callLine(node.inputs.reversed())) Fault.ORDER else null
            }
            faults[i] = requireNotNull(fault) { "Изменены связи ветвей." }
            positions[i] = call
        }
        require(lines.indices.all { i ->
            '\r' !in lines[i] && '\n' !in lines[i] && when {
                i in helpersAt -> lines[i].startsWith(expected[i].substringBefore(" = ") + " = ")
                i in positions -> true
                else -> lines[i] == expected[i]
            }
        }) { "Изменены связи ветвей, сигнатуры или форма файла Кузницы." }
        val changed = order.indices.filter { lines[positions[it]] != expected[positions[it]] }
        if (changed.isEmpty()) return StagePlan.Repair(this, source, emptyList())
        val old = order.mapIndexed { i, node ->
            when (faults[i]) {
                Fault.ORDER -> {
                    val (left, right) = node.inputs
                    Merge(node.id, right, left, Join.DIFFERENCE).verifier()
                }
                Fault.SKIP -> { values: Map<Int, Int> -> values.getValue(node.inputs.single()) }
                Fault.TWICE -> {
                    val read = node.verifier()
                    val input = node.inputs.single()
                    val twice: (Map<Int, Int>) -> Int? = { values ->
                        read(values)?.let { read(mapOf(input to it)) }
                    }
                    twice
                }
                Fault.VALUE -> node.verifier(lines[helpersAt[i]].removePrefix("private "))
            }
        }
        val points = arrayOfNulls<StagePlan.Checkpoint>(count)
        val witnesses = IntArray(count)
        val traces = spec.examples.mapIndexed { row, example ->
            val values = mutableMapOf(0 to example.input)
            for ((i, node) in order.withIndex()) {
                val value = node.expected(values)
                val before = requireNotNull(old[i](values)) { "Не удалось проверить part${node.id}." }
                if (before != value && witnesses[i] == 0) {
                    witnesses[i] = row + 1
                    if (faults[i] == Fault.SKIP || faults[i] == Fault.TWICE)
                        points[i] = StagePlan.Checkpoint(values.getValue(node.inputs.single()), value, before)
                }
                values[node.id] = value
            }
            values
        }
        val changes = changed.map { i ->
            val line = positions[i]
            val name = "part${order[i].id}"
            require(witnesses[i] != 0) { "Для $name нет отдельного примера ошибки. Оставлю файл без изменений." }
            val diff = "Функция $name, строка ${line + 1}\n- ${lines[line]}\n+ ${expected[line]}"
            StagePlan.Change(name, witnesses[i], diff, faults[i], points[i])
        }
        val masked = changed.asReversed().filter { i ->
            // Сначала берём свидетельство доски А. Повторно считаем лишь
            // потомков, для которых действительно изменились входы.
            fun wrong(row: Int): Boolean {
                val trace = traces[row]
                val values = trace.toMutableMap()
                values[order[i].id] = requireNotNull(old[i](trace))
                for (j in i + 1 until count) {
                    val node = order[j]
                    if (node.inputs.any { values[it] != trace[it] }) values[node.id] = node.expected(values)
                }
                return values[order.last().id] != spec.examples[row].expected
            }
            val first = witnesses[i] - 1
            !wrong(first) && traces.indices.none { it != first && wrong(it) }
        }.map { "part${order[it].id}" }
        val copy = expected.joinToString(newline) + source.substring(body.length)
        return StagePlan.Repair(this, copy, changes, masked = masked)
    }

    fun examples(): FirstDraft.Preset {
        fun row(x: Int) = "$x → ${requireNotNull(evaluate(x))}"
        return FirstDraft.Preset(listOf(3, 0, -1000, 1000).joinToString(", ", transform = ::row), row(IntChain.CONTROL_INPUT), code)
    }

    companion object {
        // У слияния ровно четыре допустимые формы. Разбираем выпущенное
        // выражение отдельно от расчёта по заданию, не исполняя Kotlin.
        private val binary = Regex("""fun part[1-9][0-9]*\(a: Int, b: Int\): Int = (.+)""")
        fun binaryOperation(function: String): ((Int, Int) -> Int)? =
            when (binary.matchEntire(function)?.groupValues?.get(1)) {
                "a + b" -> Int::plus
                "a - b" -> Int::minus
                "maxOf(a, b)" -> ::maxOf
                "minOf(a, b)" -> ::minOf
                else -> null
            }

        fun build(nodes: List<Node>, output: Int): FunctionGraph {
            val limit = ForgeCore.Profile.MOBILE.budget
            require(nodes.size in 2..limit) { "Число частей вне бюджета." }
            val byId = nodes.associateBy { it.id }
            require(byId.size == nodes.size && byId.keys.all { it in 1..limit }) { "Неверные или повторные номера частей." }
            require(output in byId) { "Отсутствует итоговая функция." }
            val items = nodes.sortedBy { it.id }.map { node ->
                val deps = node.inputs.filter { it != 0 }.distinct()
                for (id in deps) require(id in byId) { "Для части №${node.id} нет входа №$id." }
                ChecklistGraph.Item(node.id.toString(), false, ChecklistGraph.Gate.L1, deps.map { it.toString() })
            }
            val sorted = requireNotNull(ChecklistGraph.design(ChecklistGraph.Graph(items))) {
                "Цикл зависимостей между функциями."
            }
            val used = nodes.flatMap { it.inputs }.toSet()
            require(byId.keys - used == setOf(output)) { "Есть часть, которая не ведёт к результату." }
            return FunctionGraph(sorted.map { byId.getValue(it.toInt()) })
        }

        // Для ветвления нужно прямое указание на один и тот же результат.
        // Обычное «прибавь, затем вычти» остаётся последовательной цепочкой.
        private val fork = Regex(
            """(.+?), (?:затем |потом )?(к результату|из результата) ([^,]+?)(?:, (?:а )?| и )(к тому же результату|из того же результата) ([^,]+?)(?:, (?:а |и )?| и )(?:затем |потом |после чего )?(.+)"""
        )
        private val spaces = Regex("""\s+""")

        // Новая пара начинается после полного слияния. Ссылка на сумму
        // после выбора максимума неоднозначна, её нельзя молча заменить на vN.
        private val nextFork = Regex("""(?:, |[.] )(?:затем|потом|после этого) """)
        private val branches = Regex(
            """((?:к|из) [а-яё ]+?) ((?:прибав|добав|выч)[^,]+?)(?:, (?:а )?| и )((?:к|из) [а-яё ]+?) ((?:прибав|добав|выч)[^,]+?)(?:, (?:а |и )?| и )(.+)"""
        )

        private fun reference(direction: String, previous: Merge, second: Boolean): Int? {
            val input = when (direction) {
                "к результату", "из результата" -> !second
                "к тому же результату", "из того же результата" -> second
                "к сумме", "из суммы" -> !second && previous.join == Join.SUM
                "к той же сумме", "из той же суммы" -> second && previous.join == Join.SUM
                "к разности", "из разности" -> !second && previous.join == Join.DIFFERENCE
                "к той же разности", "из той же разности" -> second && previous.join == Join.DIFFERENCE
                "к исходному числу", "из исходного числа" -> return if (second) 0 else null
                else -> false
            }
            return previous.id.takeIf { input }
        }

        private fun combine(finish: String): Join? = when (finish) {
            "складывает значения", "складывает оба значения", "складывает результаты", "сложи результаты" -> Join.SUM
            "из первого вычитает второе", "вычитает второе из первого" -> Join.DIFFERENCE
            "выбирает большее", "возвращает большее", "выбери большее" -> Join.MAX
            "выбирает меньшее", "возвращает меньшее", "выбери меньшее" -> Join.MIN
            else -> null
        }

        fun parse(goal: String): FunctionGraph? {
            val text = goal.trim().lowercase().removeSuffix(".").removeSuffix("!").replace(spaces, " ")
            if ("тому же результату" !in text && "того же результата" !in text) return null
            val (base, directionA, left, directionB, right, finish) = fork.matchEntire(text)?.destructured ?: return null
            val common = IntChain.segment(base) ?: return null
            fun branch(direction: String, action: String): IntChain? {
                val verb = action.substringBefore(' ')
                if (direction.startsWith("к ")) {
                    if (verb !in setOf("прибавляет", "добавляет", "прибавь", "добавь")) return null
                } else if (verb !in setOf("вычитает", "вычти")) return null
                return IntChain.segment(action)
            }
            val a = branch(directionA, left) ?: return null
            val b = branch(directionB, right) ?: return null
            val steps = nextFork.split(finish)
            var last = Merge(4, 2, 3, combine(steps.first()) ?: return null)
            val nodes = mutableListOf<Node>(Part(1, 0, common), Part(2, 1, a), Part(3, 1, b), last)
            for (step in steps.drop(1)) {
                if (nodes.size + 3 > ForgeCore.Profile.MOBILE.budget) return null
                val (first, x, second, y, end) = branches.matchEntire(step)?.destructured ?: return null
                val i = last.id
                nodes += Part(i + 1, reference(first, last, false) ?: return null, branch(first, x) ?: return null)
                nodes += Part(i + 2, reference(second, last, true) ?: return null, branch(second, y) ?: return null)
                last = Merge(i + 3, i + 1, i + 2, combine(end) ?: return null)
                nodes += last
            }
            return build(nodes, last.id)
        }
    }
}
