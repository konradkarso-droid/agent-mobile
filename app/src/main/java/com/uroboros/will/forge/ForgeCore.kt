package com.uroboros.will.forge

/**
 * L1. Конечный поиск по заменам и позициям шаблона. Для замен начало преобразует входы, окончание
 * хранит образ каждого символа. Потеря различия необратима только в этом языке.
 * Ни модель, ни исходник Kotlin здесь не исполняются. Все пределы объявленные.
 */
internal object ForgeCore {
    enum class Profile(val maxSteps: Int, val budget: Int, val cache: Int) {
        MOBILE(2, 43, 0), DESKTOP(7, 50_000, 256)
    }

    /** Каждая пара в rules — исходный и конечный символ одной разрешённой замены. */
    data class Task(val alphabet: String, val input: String, val goal: String, val rules: String, val steps: Int) {
        init {
            require(alphabet.length in 1..8 && alphabet.toSet().size == alphabet.length)
            require(alphabet.none { it.isSurrogate() })
            require(input.length in 1..8 && input.length == goal.length)
            require(input.toSet().size == input.length)
            require(rules.length in 2..24 && rules.length % 2 == 0)
            require((input + goal + rules).all { it in alphabet })
            require(steps in 0..7)
        }
    }

    enum class Status { MATCH, EXHAUSTED, BUDGET }
    data class Failure(val input: Char, val expected: Char, val actual: Char)
    data class Result(
        val status: Status,
        val program: List<String>,
        val nodes: Int,
        val checks: Int,
        val rejected: Int,
        val reused: Int,
        val forward: Int,
        val backward: Int,
        val failures: List<Failure>,
    )

    private data class Position(val start: String, val end: String, val gap: Int)

    /** Для слитых входов должна остаться единая цель. Каждый класс, ещё
     * не попавший в свой прообраз, требует хотя бы одной отдельной операции. */
    private fun possible(task: Task, goal: String, start: String, end: String, gap: Int): Boolean {
        var need = 0
        for (i in start.indices) {
            val x = start[i]
            val target = goal[i]
            val first = start.indexOf(x)
            if (first != i) {
                if (goal[first] != target) return false
            } else {
                if (target !in end) return false
                if (end[task.alphabet.indexOf(x)] != target && ++need > gap) return false
            }
        }
        return true
    }

    /**
     * На телефоне все условия доступны сразу. В расширенном режиме можно
     * начать с одного и возвращать первое расхождение следующему проходу.
     * Результат MATCH ограничен переданными парами. Нужна отдельная приёмка.
     */
    fun solve(task: Task, profile: Profile, budget: Int = profile.budget,
              feedback: Boolean = profile == Profile.DESKTOP): Result {
        require(task.steps <= profile.maxSteps && budget in 0..profile.budget)
        require(profile != Profile.MOBILE || (!feedback && task.rules.length <= 12))
        val rules = task.rules.chunked(2)
        val path = IntArray(task.steps)
        var nodes = 0
        var checks = 0
        var rejected = 0
        var reused = 0
        var forward = 0
        var backward = 0
        var cut = false
        val failures = mutableListOf<Failure>()
        fun finish(status: Status) = Result(status,
            if (status == Status.MATCH) path.map { rules[it] } else emptyList(),
            nodes, checks, rejected, reused, forward, backward, failures.toList())

        var known = if (feedback) 1 else (1 shl task.input.length) - 1
        while (true) {
            val input = task.input.filterIndexed { i, _ -> known and (1 shl i) != 0 }
            val goal = task.goal.filterIndexed { i, _ -> known and (1 shl i) != 0 }
            // Новое требование меняет смысл ключа. Область таблицы — один проход.
            val left = input.length < task.input.length
            val dead = if (profile.cache > 0) HashSet<Position>() else null
            fun visit(start: String, end: String, gap: Int): Boolean {
                if (nodes >= budget) { cut = true; return false }
                nodes++
                if (!possible(task, goal, start, end, gap)) { rejected++; return false }
                if (gap == 0) return true
                val key = if (dead != null) Position(start, end, gap) else null
                if (dead != null && key != null && key in dead) { reused++; return false }
                if (left) forward++ else backward++
                for ((i, rule) in rules.withIndex()) {
                    path[if (left) task.steps - gap else gap - 1] = i
                    val found = if (left) {
                        visit(start.replace(rule[0], rule[1]), end, gap - 1)
                    } else {
                        // При добавлении x → y перед окончанием S меняется только S[x].
                        val to = end[task.alphabet.indexOf(rule[1])]
                        val next = end.toCharArray()
                        next[task.alphabet.indexOf(rule[0])] = to
                        visit(start, String(next), gap - 1)
                    }
                    if (found || cut) return found
                }
                // Бюджет и незавершённый обход никогда не дают опровержения.
                if (dead != null && key != null && dead.size < profile.cache) dead.add(key)
                return false
            }
            if (!visit(input, task.alphabet, task.steps))
                return finish(if (cut) Status.BUDGET else Status.EXHAUSTED)
            checks++
            var actual = task.input
            for (i in path) actual = actual.replace(rules[i][0], rules[i][1])
            val bad = actual.indices.firstOrNull { actual[it] != task.goal[it] }
                ?: return finish(Status.MATCH)
            check(known and (1 shl bad) == 0)
            failures += Failure(task.input[bad], task.goal[bad], actual[bad])
            known = known or (1 shl bad)
        }
    }

    enum class Decision { UNIQUE, AMBIGUOUS, EXHAUSTED, BUDGET }
    data class Selection(val decision: Decision, val picks: List<Int>, val nodes: Int, val rejected: Int)

    /**
     * По одному варианту на позицию типизированного шаблона. Опровергать
     * префикс можно лишь по уже определённым выражениям. Первое совпадение
     * остаётся гипотезой, пока не исключены остальные. Общих поддеревьев нет.
     */
    fun select(widths: List<Int>, profile: Profile, budget: Int = profile.budget,
               possible: (List<Int>) -> Boolean): Selection {
        require(widths.size in 1..7 && widths.all { it in 1..12 })
        require(budget in 0..profile.budget)
        var nodes = 0
        var rejected = 0
        var winner: List<Int>? = null
        fun visit(prefix: List<Int>): Decision? {
            if (nodes >= budget) return Decision.BUDGET
            nodes++
            if (!possible(prefix)) {
                rejected++
                return null
            }
            if (prefix.size == widths.size) {
                if (winner != null) return Decision.AMBIGUOUS
                winner = prefix
                return null
            }
            for (i in 0 until widths[prefix.size]) {
                visit(prefix + i)?.let { return it }
            }
            return null
        }
        val decision = visit(emptyList()) ?:
            if (winner == null) Decision.EXHAUSTED else Decision.UNIQUE
        return Selection(decision, if (decision == Decision.UNIQUE) winner.orEmpty() else emptyList(),
            nodes, rejected)
    }
}
