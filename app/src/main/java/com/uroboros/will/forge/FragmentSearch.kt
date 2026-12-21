package com.uroboros.will.forge

/** Снимок одной проверенной цепочки Int → Int. Текст старой функции не переносится. */
class IntFragment internal constructor(
    internal val run: String, internal val revision: String, internal val chain: IntChain,
)

internal object FragmentSearch {
    // Объявленный предел. Три начала и девять пар вместе с корнем занимают
    // 13 узлов, столько остаётся после 8 множителей и 22 окончаний без встречи.
    const val LIMIT = 3

    fun extend(
        base: ExampleSearch.Result, parts: List<IntFragment>, rows: List<IntExamples.Case>, first: Int?,
    ): ExampleSearch.Result {
        if (base.decision != ForgeCore.Decision.EXHAUSTED || parts.isEmpty()) return base
        require(parts.size <= LIMIT)
        val profile = ForgeCore.Profile.MOBILE
        val checks = if (first == null || first == 0) rows else rows.toMutableList().apply { add(0, removeAt(first)) }
        var comparisons = 0
        var question: Int? = null
        // Один и тот же префикс годится разным окончаниям. Значения живут
        // только в текущем поиске и вычисляются до первого опровержения.
        val middle = Array(parts.size) { arrayOfNulls<Int>(checks.size) }
        fun start(i: Int, k: Int): Int = middle[i][k] ?: parts[i].chain.apply(checks[k].input).also {
            middle[i][k] = it
        }
        // Если два порядка дают одно и то же правило для любого Int,
        // вопрос человеку их не различит. Простого совпадения примеров мало.
        val seen = mutableSetOf<Pair<Int, Int>>()
        fun fits(path: List<Int>): Boolean {
            if (path.size < 2) return true
            val (i, j) = path
            val end = parts[j].chain
            for (k in checks.indices) {
                comparisons++
                if (end.apply(start(i, k)) != checks[k].expected) return false
            }
            val key = end.affineAfter(parts[i].chain)
            return key == null || seen.add(key)
        }
        val trial = ForgeCore.distinguish(
            listOf(parts.size, parts.size), profile, profile.budget - base.spent,
            possible = ::fits,
            inputs = IntSearch.questions(rows),
            predict = { path, x -> parts[path[1]].chain.apply(parts[path[0]].chain.apply(x)) },
            required = { x -> question = x; null }, stopOnUnknown = true,
        )
        val pick = trial.selection
        val program = if (pick.decision == ForgeCore.Decision.UNIQUE) {
            val a = parts[pick.picks[0]].chain
            val b = parts[pick.picks[1]].chain
            ExampleSearch.Program("n", "Int", "${a.description} → ${b.description}") {
                b.expression(a.expression(it))
            }
        } else null
        return base.copy(program = program, question = question?.toString(),
            comparisons = base.comparisons + comparisons, composition = trial)
    }
}
