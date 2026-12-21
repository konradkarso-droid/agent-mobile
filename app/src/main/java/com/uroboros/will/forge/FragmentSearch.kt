package com.uroboros.will.forge

/** Только локально восстановленные действия. Текст архива не служит шаблоном Kotlin. */
sealed class ForgeFragment(
    internal val run: String, internal val revision: String, internal val type: String,
) {
    internal abstract val program: ExampleSearch.Program
}

internal class IntFragment(run: String, revision: String, val chain: IntChain) :
    ForgeFragment(run, revision, "Int") {
    override val program = chain.program()
}

internal class TextFragment(run: String, revision: String, override val program: ExampleSearch.Program) :
    ForgeFragment(run, revision, "String") {
    val operation = requireNotNull(program.textOperation)
}

internal object FragmentSearch {
    // Объявленный предел на тип. Три начала и девять пар вместе с корнем
    // занимают 13 узлов. Бюджет общий с исходным встречным поиском.
    const val LIMIT = 3

    fun extend(base: ExampleSearch.Result, parts: List<ForgeFragment>, spec: TaskExamples,
               first: Int?): ExampleSearch.Result {
        if (base.decision != ForgeCore.Decision.EXHAUSTED || parts.isEmpty()) return base
        return when (spec) {
            is IntExamples.Spec -> combine(base, parts.filterIsInstance<IntFragment>(),
                spec.examples.map { it.input to it.expected }, first, IntSearch.questions(spec.examples),
                apply = { p, x -> p.chain.apply(x) }, format = { it.toString() },
                equivalent = { a, b -> b.chain.affineAfter(a.chain) })
            is StringExamples.Spec -> combine(base, parts.filterIsInstance<TextFragment>(),
                spec.examples.map { it.input to it.expected }, first, StringSearch.questions(spec.examples),
                apply = { p, x -> p.operation(x) }, format = { "«$it»" },
                equivalent = { a, b -> b.program.expression(a.program.expression("text")) })
        }
    }

    private fun <T : Any, F : ForgeFragment> combine(
        base: ExampleSearch.Result, parts: List<F>, rows: List<Pair<T, T>>, first: Int?,
        probes: Sequence<T>, apply: (F, T) -> T, format: (T) -> String, equivalent: (F, F) -> Any?,
    ): ExampleSearch.Result {
        if (parts.isEmpty()) return base
        require(parts.size <= LIMIT)
        val profile = ForgeCore.Profile.MOBILE
        val checks = if (first == null || first == 0) rows else rows.toMutableList().apply { add(0, removeAt(first)) }
        var comparisons = 0
        var question: String? = null
        // Один и тот же префикс годится разным окончаниям. Значения живут
        // только в текущем поиске и вычисляются до первого опровержения.
        val middle = List(parts.size) { MutableList<T?>(checks.size) { null } }
        fun start(i: Int, k: Int): T = middle[i][k] ?: apply(parts[i], checks[k].first).also {
            middle[i][k] = it
        }
        // Для строк объединяем только одинаковые последовательности действий.
        // Совпадения на конечной выборке недостаточно для равенства правил.
        val seen = mutableSetOf<Any>()
        fun fits(path: List<Int>): Boolean {
            if (path.size < 2) return true
            val (i, j) = path
            for (k in checks.indices) {
                comparisons++
                if (apply(parts[j], start(i, k)) != checks[k].second) return false
            }
            val key = equivalent(parts[i], parts[j])
            return key == null || seen.add(key)
        }
        val trial = ForgeCore.distinguish(
            listOf(parts.size, parts.size), profile, profile.budget - base.spent,
            possible = ::fits, inputs = probes,
            predict = { path, x -> apply(parts[path[1]], apply(parts[path[0]], x)) },
            required = { x -> question = format(x); null }, stopOnUnknown = true,
        )
        val pick = trial.selection
        if (pick.decision != ForgeCore.Decision.UNIQUE) return base.copy(question = question,
            comparisons = base.comparisons + comparisons, composition = trial)
        val a = parts[pick.picks[0]].program
        val b = parts[pick.picks[1]].program
        val program = ExampleSearch.Program(a.parameter, a.type, "${a.description} → ${b.description}") {
            b.expression(a.expression(it))
        }
        return base.copy(program = program, question = question, stages = StagePlan(a, b),
            comparisons = base.comparisons + comparisons, composition = trial)
    }
}
