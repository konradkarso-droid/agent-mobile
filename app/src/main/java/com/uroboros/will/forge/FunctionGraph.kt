package com.uroboros.will.forge

/** Один путь допуска, сборки и повторной проверки для цепочки и графа. */
internal sealed interface FunctionPlan {
    val count: Int
    val code: String
    val description: String
    fun check(source: String, spec: TaskExamples, hidden: Boolean): TaskExamples.Result?
    fun matchesOpen(spec: TaskExamples) = spec.count >= 2 && spec.controlCount > 0 &&
        check(code, spec, false)?.matched == spec.count

    companion object {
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
internal class FunctionGraph private constructor(private val order: List<Node>) : FunctionParts {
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
        abstract fun verifier(): (Map<Int, Int>) -> Int?
    }

    class Part(id: Int, private val input: Int, private val chain: IntChain) : Node(id, listOf(input)) {
        override val function = "fun part$id(n: Int): Int = " + chain.expression("n")
        override val label = chain.description
        override fun expected(values: Map<Int, Int>) = chain.apply(values.getValue(input))
        override fun verifier(): (Map<Int, Int>) -> Int? {
            val read = requireNotNull(IntExamples.operation(function))
            return { read(it.getValue(input)) }
        }
    }

    class Merge(id: Int, private val left: Int, private val right: Int, private val join: Join) :
        Node(id, listOf(left, right)) {
        override val function = "fun part$id(a: Int, b: Int): Int = " + join.expression
        override val label = join.label
        override fun expected(values: Map<Int, Int>) = join.apply(values.getValue(left), values.getValue(right))
        override fun verifier(): (Map<Int, Int>) -> Int? {
            val read = requireNotNull(binaryOperation(function))
            return { read(it.getValue(left), it.getValue(right)) }
        }
    }

    override val count = order.size
    override val description = order.joinToString(". ") { node ->
        val sources = node.inputs.joinToString(" и ") { if (it == 0) "вход" else "№$it" }
        "№${node.id} · $sources → ${node.label}"
    }
    override val entry = buildString {
        appendLine("fun transform(n: Int): Int {")
        for (node in order) {
            val args = node.inputs.joinToString { if (it == 0) "n" else "v$it" }
            appendLine("    val v${node.id} = part${node.id}($args)")
        }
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

    fun examples(): FirstDraft.Preset {
        fun row(x: Int) = "$x → ${requireNotNull(evaluate(x))}"
        return FirstDraft.Preset(listOf(3, 0, -1000, 1000).joinToString(", ", transform = ::row), row(-7), code)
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
            val join = when (finish) {
                "складывает значения", "складывает оба значения", "складывает результаты", "сложи результаты" -> Join.SUM
                "из первого вычитает второе", "вычитает второе из первого" -> Join.DIFFERENCE
                "выбирает большее", "возвращает большее", "выбери большее" -> Join.MAX
                "выбирает меньшее", "возвращает меньшее", "выбери меньшее" -> Join.MIN
                else -> return null
            }
            return build(listOf(Part(1, 0, common), Part(2, 1, a), Part(3, 1, b), Merge(4, 2, 3, join)), 4)
        }
    }
}
