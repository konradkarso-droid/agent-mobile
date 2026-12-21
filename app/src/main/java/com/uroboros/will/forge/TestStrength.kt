package com.uroboros.will.forge

/**
 * Оцениваем открытые примеры до сборки. Одна мутация меняет ровно одно
 * действие. Сравниваем только итог, иначе скрытую последующим шагом ошибку
 * пришлось бы приписать тестам, которые в действительности её не видят.
 *
 * Разбор слов общий с планом. Здесь отдельный расчёт по номерам входов,
 * без исходника, вызова модели, ответов контроля или исполнения Kotlin.
 * Совпадение не доказывает, что замысел человека понят правильно.
 */
internal object TestStrength {
    data class Score(val detected: Int, val total: Int) {
        fun describe() = "Открытые примеры отличили $detected из $total изменённых вариантов." +
            if (detected < total) " Остальные дали тот же итог на этих входах. Они могут быть равнозначны." else ""
    }

    private enum class Change { OMIT, SHIFT, LOW, HIGH, INTERIOR, RIGHT, OTHER }
    private data class Mutation(val index: Int, val change: Change)

    private class Action(
        val left: Int, val step: IntChain.Step? = null,
        val right: Int = 0, val join: FunctionGraph.Join? = null,
    ) {
        fun calculate(values: IntArray, change: Change?): Int {
            val x = values[left]
            if (change == Change.OMIT) return x
            if (step != null) {
                val n = step.n
                // Приведение к Int после каждого действия сохраняет переполнение JVM.
                val k = n.toLong() + if (change == Change.SHIFT) 1 else 0
                return when (step.op) {
                    IntChain.Op.ADD -> (x + k).toInt()
                    IntChain.Op.SUBTRACT -> (x - k).toInt()
                    IntChain.Op.MULTIPLY -> (x * k).toInt()
                    IntChain.Op.CLAMP -> {
                        val low = if (change == Change.LOW) n + 1 else n
                        val high = if (change == Change.HIGH) step.high - 1 else step.high
                        when {
                            x <= low -> low
                            x >= high -> high
                            change == Change.INTERIOR -> low
                            else -> x
                        }
                    }
                }
            }
            val y = values[right]
            if (change == Change.RIGHT) return y
            val other = change == Change.OTHER
            return when (requireNotNull(join)) {
                FunctionGraph.Join.SUM -> if (other) x - y else x + y
                FunctionGraph.Join.DIFFERENCE -> if (other) y - x else x - y
                FunctionGraph.Join.MAX -> if ((x >= y) != other) x else y
                FunctionGraph.Join.MIN -> if ((x <= y) != other) x else y
            }
        }
    }

    private class Study(val actions: List<Action>) {
        private val values = IntArray(actions.size + 1)
        private val variants = buildList {
            // Хотя бы одна попытка на каждое действие, затем уточнения.
            for ((i, a) in actions.withIndex()) {
                val s = a.step
                val neutral = when (s?.op) {
                    IntChain.Op.ADD, IntChain.Op.SUBTRACT -> s.n == 0
                    IntChain.Op.MULTIPLY -> s.n == 1
                    else -> false
                }
                add(Mutation(i, if (neutral) Change.SHIFT else Change.OMIT))
            }
            for ((i, a) in actions.withIndex()) {
                if (a.join != null) {
                    add(Mutation(i, Change.RIGHT))
                    add(Mutation(i, Change.OTHER))
                } else if (a.step?.op == IntChain.Op.CLAMP) {
                    add(Mutation(i, Change.LOW))
                    add(Mutation(i, Change.HIGH))
                    if (a.step.high > a.step.n + 1) add(Mutation(i, Change.INTERIOR))
                }
            }
        }.take(limit)

        private fun run(x: Int, mutation: Mutation? = null): Int {
            values[0] = x
            for (i in actions.indices)
                values[i + 1] = actions[i].calculate(values, if (mutation?.index == i) mutation.change else null)
            return values.last()
        }

        // Бит соответствует месту и виду намеренной ошибки. Равнозначность
        // вариантов на всех Int по конечной выборке не устанавливаем.
        private fun detect(x: Int, expected: Int): Long {
            var mask = 0L
            for ((i, m) in variants.withIndex()) if (run(x, m) != expected) mask = mask or (1L shl i)
            return mask
        }

        fun conflict(rows: List<IntExamples.Case>): String? {
            for (row in rows) {
                val expected = run(row.input)
                if (expected != row.expected)
                    return "Для входа ${row.input} по описанию я получил $expected, в примере указано ${row.expected}. " +
                        "Уточни, пожалуйста, условие или пример."
            }
            return null
        }

        fun coverage(rows: List<IntExamples.Case>): Long? {
            var mask = 0L
            for (row in rows) {
                if (run(row.input) != row.expected) return null
                mask = mask or detect(row.input, row.expected)
            }
            return mask
        }

        fun score(mask: Long) = Score(mask.countOneBits(), variants.size)

        // От границы внутри расчёта идём назад к возможному внешнему входу.
        // Деление и ограничение дают только подсказку. Решает прямой прогон.
        private fun candidates(): Set<Int> = buildSet {
            for ((i, action) in actions.withIndex()) {
                val s = action.step ?: continue
                if (s.op != IntChain.Op.CLAMP) continue
                for (target in listOf((s.n + s.high) / 2, s.n, s.high, s.n + 1, s.high - 1)) {
                    var x = target
                    var previous = actions[i].left
                    while (previous > 0) {
                        val a = actions[previous - 1]
                        val p = a.step ?: break
                        x = when (p.op) {
                            IntChain.Op.ADD -> x - p.n
                            IntChain.Op.SUBTRACT -> x + p.n
                            IntChain.Op.MULTIPLY -> if (p.n == 0) break else x / p.n
                            IntChain.Op.CLAMP -> x
                        }
                        previous = a.left
                    }
                    add(x)
                    if (size >= limit) return@buildSet
                }
            }
            addAll(listOf(1, -1, Int.MAX_VALUE, Int.MIN_VALUE, Int.MAX_VALUE / 2, Int.MIN_VALUE / 2))
        }

        fun extend(initial: Long, rows: List<IntExamples.Case>): List<IntExamples.Case> {
            if (initial.countOneBits() == variants.size) return emptyList()
            val used = rows.mapTo(mutableSetOf()) { it.input }
            used.add(IntChain.CONTROL_INPUT)
            val choices = candidates().filterNot { it in used }.take(limit).map { x ->
                val expected = run(x)
                IntExamples.Case(x, expected) to detect(x, expected)
            }
            // Из 12 мест одно всегда зарезервировано для отдельного контроля.
            var seen = initial
            return buildList {
                while (size + rows.size < 11) {
                    val (row, mask) = choices.maxByOrNull { (it.second and seen.inv()).countOneBits() } ?: break
                    if ((mask or seen) == seen) break
                    add(row)
                    seen = seen or mask
                }
            }
        }
    }

    // Два отдельных ограничения на количество вариантов и пробных входов.
    // Мобильный бюджет взят как верхняя граница, на телефоне не откалиброван.
    private val limit = minOf(ForgeCore.Profile.MOBILE.budget, Long.SIZE_BITS)

    private fun study(goal: String): Study? {
        val text = if (KotlinModule.requested(goal)) KotlinModule.calculation(goal) else goal
        val actions = mutableListOf<Action>()
        fun append(start: Int, steps: List<IntChain.Step>): Int {
            var left = start
            for (step in steps) {
                actions.add(Action(left, step))
                left = actions.size
            }
            return left
        }
        val graph = FunctionGraph.parse(text)
        if (graph == null) append(0, IntChain.forChecks(text) ?: return null)
        else {
            val ends = mutableMapOf(0 to 0)
            for (node in graph.order) {
                val left = ends.getValue(node.inputs.first())
                ends[node.id] = when (node) {
                    is FunctionGraph.Part -> append(left, node.chain.steps)
                    is FunctionGraph.Merge -> {
                        actions.add(Action(left, right = ends.getValue(node.inputs.last()), join = node.join))
                        actions.size
                    }
                }
            }
        }
        return Study(actions)
    }

    fun conflict(goal: String, rows: List<IntExamples.Case>): String? =
        if (rows.isEmpty()) null else study(goal)?.conflict(rows)

    fun score(goal: String, rows: List<IntExamples.Case>): Score? {
        if (rows.isEmpty()) return null
        val study = study(goal) ?: return null
        return study.score(study.coverage(rows) ?: return null)
    }

    /** Только при создании автоматических примеров. Ручные пары не дополняем. */
    fun extend(goal: String, shown: String): List<IntExamples.Case> {
        val rows = IntExamples.rows(shown) ?: return emptyList()
        val study = study(goal) ?: return emptyList()
        return study.extend(study.coverage(rows) ?: return emptyList(), rows)
    }
}
