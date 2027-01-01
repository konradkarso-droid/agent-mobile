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
    // занимают 13 узлов. Их продолжения — ещё до 27. Общий предел вместе
    // со встречным поиском тот же. Недостаток остатка не считается победой.
    const val LIMIT = 3

    fun extend(base: ExampleSearch.Result, parts: List<ForgeFragment>, spec: TaskExamples,
               first: Int?): ExampleSearch.Result {
        if (base.decision != ForgeCore.Decision.EXHAUSTED || parts.isEmpty()) return base
        return when (spec) {
            is IntExamples.Spec -> combine(base, parts.filterIsInstance<IntFragment>(),
                spec.examples.map { it.input to it.expected }, first, IntSearch.questions(spec.examples),
                ending = { part ->
                    // Последняя часть a*x+b сохраняет младшие нулевые биты
                    // множителя в разности y-b даже при переполнении Int.
                    // При ограничении диапазона такого доказательства нет.
                    val affine = part.chain.affineAfter()
                    if (affine == null) true else {
                        val (a, b) = affine
                        val mask = (a and -a) - 1
                        spec.examples.all { ((it.expected - b) and mask) == 0 }
                    }
                },
                apply = { p, x -> p.chain.apply(x) }, format = { it.toString() },
                equivalent = { path ->
                    val prefix = path.dropLast(1).map { it.chain }.toTypedArray()
                    path.last().chain.affineAfter(*prefix)
                })
            is StringExamples.Spec -> combine(base, parts.filterIsInstance<TextFragment>(),
                spec.examples.map { it.input to it.expected }, first, StringSearch.questions(spec.examples),
                apply = { p, x -> p.operation(x) }, format = { "«$it»" },
                equivalent = { path -> path.fold("text") { x, part -> part.program.expression(x) } })
        }
    }

    private fun <T : Any, F : ForgeFragment> combine(
        base: ExampleSearch.Result, parts: List<F>, rows: List<Pair<T, T>>, first: Int?,
        probes: Sequence<T>, ending: ((F) -> Boolean)? = null, apply: (F, T) -> T, format: (T) -> String, equivalent: (List<F>) -> Any?,
    ): ExampleSearch.Result {
        if (parts.isEmpty()) return base
        require(parts.size <= LIMIT)
        val profile = ForgeCore.Profile.MOBILE
        val checks = if (first == null || first == 0) rows else rows.toMutableList().apply { add(0, removeAt(first)) }
        var comparisons = 0
        var question: String? = null
        // Храним только промежуточные значения на открытых входах. После первого
        // опровержения остаток строки вычислится лишь при запросе продолжения.
        val starts = List(parts.size) { MutableList<T?>(checks.size) { null } }
        val pairs = linkedMapOf<List<Int>, MutableList<T?>>()
        fun middle(i: Int, k: Int): T = starts[i][k] ?: apply(parts[i], checks[k].first).also { starts[i][k] = it }
        fun pair(prefix: List<Int>, k: Int): T {
            val row = pairs.getOrPut(prefix) { MutableList(checks.size) { null } }
            return row[k] ?: apply(parts[prefix[1]], middle(prefix[0], k)).also { row[k] = it }
        }
        // Совпадения на конечной выборке недостаточно для равенства правил.
        // Можно объединить лишь одинаковый текст операций или доказанно равные
        // линейные преобразования Int. Ограничения диапазона не сворачиваем.
        val seen = mutableSetOf<Any>()
        val resumed = mutableSetOf<List<Int>>()
        fun fits(path: List<Int>): Boolean {
            if (path.size < 2) return true
            val prefix = if (path.size == 2) path else path.take(2)
            if (path.size == 3) resumed.add(prefix)
            for (k in checks.indices) {
                val value = pair(prefix, k)
                comparisons++
                val result = if (path.size == 2) value else apply(parts[path.last()], value)
                if (result != checks[k].second) return false
            }
            val key = equivalent(path.map(parts::get))
            return key == null || seen.add(key)
        }
        fun predict(path: List<Int>, x: T): T = path.fold(x) { v, i -> apply(parts[i], v) }
        fun ask(x: T): T? { question = format(x); return null }

        val left = profile.budget - base.spent
        val firstPlan = ForgeCore.distinguish(
            listOf(parts.size, parts.size), profile, left,
            possible = ::fits, inputs = probes, predict = ::predict, required = ::ask, stopOnUnknown = true,
        )
        val trial = if (firstPlan.selection.decision == ForgeCore.Decision.EXHAUSTED) {
            val prefixKeys = mutableSetOf<Any>()
            val idempotent = parts.indices.filterTo(mutableSetOf()) { parts[it].program.idempotent }
            val prefixes = pairs.keys.filter { path ->
                if (path[0] == path[1] && path[0] in idempotent) return@filter false
                val key = equivalent(path.map(parts::get))
                key == null || prefixKeys.add(key)
            }
            val needed = prefixes.sumOf { parts.size - if (it.last() in idempotent) 1 else 0 }
            val screen = if (ending == null) null else ForgeCore.Screen.prepare(
                needed, left - firstPlan.selection.nodes, parts.size,
            ) {
                val possible = parts.map(ending)
                val width = possible.count { it }
                val count = prefixes.sumOf { width - if (it.last() in idempotent && possible[it.last()]) 1 else 0 }
                ForgeCore.Remaining(count) { _, j -> possible[j] }
            }
            ForgeCore.extendPairs(firstPlan, prefixes, parts.size, profile, left, idempotent,
                screen, ::fits, probes, ::predict, ::ask)
        } else firstPlan
        val result = base.copy(question = question, comparisons = base.comparisons + comparisons,
            composition = trial, resumedPairs = resumed.size)
        if (trial.selection.decision != ForgeCore.Decision.UNIQUE) return result
        val chosen = trial.selection.picks.map { parts[it].program }
        val a = chosen.first()
        val program = ExampleSearch.Program(a.parameter, a.type, chosen.joinToString(" → ") { it.description }) {
            input -> chosen.fold(input) { x, part -> part.expression(x) }
        }
        return result.copy(program = program, stages = StagePlan.fromFragments(chosen))
    }
}
