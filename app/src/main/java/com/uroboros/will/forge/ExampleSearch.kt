package com.uroboros.will.forge

/** Диалог и сборка используют одну границу поиска. В выборе участвуют
 * лишь открытые пары. Контроль проверяет ForgeRun после компиляции. */
internal object ExampleSearch {
    private val words = setOf("в", "кузнице", "кузница", "пожалуйста", "напиши", "создай", "сделай",
        "собери", "построй", "мне", "бы", "хочу", "нужна", "функция", "функцию", "для",
        "kotlin", "по", "этим", "таким", "моим", "вот", "примерам", "парам",
        "подбери", "правило", "найди", "закономерность")
    private val spaces = Regex("""[\s,.!]+""")

    private val numeric = setOf("целых", "чисел", "числа", "числовую", "числами")
    private val text = setOf("текста", "текстом", "строки", "строк", "строками", "строковую", "текстовую")
    private val repairWords = setOf("исправь", "поправь", "почини", "исправить", "починить")
    fun requested(goal: String, strings: Boolean? = null, repair: Boolean = false): Boolean {
        val tokens = goal.lowercase().trim(' ', '.', '!', ',').split(spaces)
        return tokens.all { it in words || (repair && it in repairWords) ||
            (strings != true && it in numeric) || (strings != false && it in text) } &&
            tokens.any { it in setOf("примерам", "парам", "закономерность", "правило") }
    }

    fun validRepair(spec: TaskExamples) = spec.count >= 2 && spec.controlCount > 0 &&
        requested(spec.goal, spec is StringExamples.Spec, repair = true)

    // Для копии сразу строим выражение с именем из сигнатуры. Никаких замен по тексту кода.
    class Program(
        val parameter: String, val type: String, val description: String,
        val textOperation: ((String) -> String)? = null, val intOperation: ((Int) -> Int)? = null,
        /** Пометка локального конструктора, только если f(f(x)) = f(x) на всех входах. */
        val idempotent: Boolean = false,
        val expression: (String) -> String,
    ) {
        val code = "fun transform($parameter: $type): $type = " + expression(parameter)
    }

    /** На соседних целых разность выходов даёт множитель. Остаток
     * восстанавливает сдвиг. Только узкая гипотеза для создания функции. */
    enum class Strategy(val label: String) {
        OFFSET("только сдвиг"), SCALE("только множитель"), NEIGHBOURS("разность соседних выходов и сдвиг");

        fun propose(rows: List<IntExamples.Case>): IntChain? {
            val sorted = rows.sortedBy { it.input }
            val (x, y) = sorted.first()
            val factor = when (this) {
                OFFSET -> 1L
                SCALE -> if (x == 0) return null else y.toLong() / x
                NEIGHBOURS -> {
                    val (a, b) = sorted.zipWithNext().firstOrNull { (a, b) ->
                        b.input.toLong() - a.input == 1L
                    } ?: return null
                    b.expected.toLong() - a.expected
                }
            }
            if (factor !in -999L..999L) return null
            val offset = if (this == SCALE) 0L else y - factor * x
            if (offset !in -999L..999L) return null
            return IntChain.compose(factor.toInt(), offset.toInt(), false)
        }
    }

    fun study(series: ProbeCuriosity.Series): ProbeCuriosity.Finding<Strategy>? {
        fun sample(a: Int, b: Int, start: Int) = listOf(start, start + 1, -20, 0).map {
            IntExamples.Case(it, a * it + b)
        }
        return series.run("Конструирование. Как вывести правило за пределами перебора?",
            listOf(7 to 36, -8 to 17, 11 to -29).map { (a, b) -> listOf(4, 8).map { sample(a, b, it) } },
            listOf(sample(13, 51, 10), sample(-19, -31, 7)), Strategy.entries,
            { "" }, { rows, method -> method.propose(rows)?.code ?: "нет гипотезы" },
            { it.label }) { rows, code, left ->
            if (code.isEmpty()) {
                val old = IntSearch.find(rows, left)
                return@run ProbeResearch.Measurement(old.decision != ForgeCore.Decision.EXHAUSTED,
                    maxOf(1, old.spent), old.decision == ForgeCore.Decision.BUDGET)
            }
            if (left < 2) return@run ProbeResearch.Measurement(null, 0, true)
            // Две независимые проверки полного выражения на открытых парах.
            val op = IntExamples.operation(code)
            val ok = op != null && rows.all { op(it.input) == it.expected }
            val repeat = IntExamples.operation(code)
            val again = repeat != null && rows.all { repeat(it.input) == it.expected }
            ProbeResearch.Measurement(ok.takeIf { ok == again }, 2)
        }
    }

    /** Проверяем возможность восстановить множитель без соседних входов.
     * Позиции известны, выражение над ними собирает общий конструктор.
     * Ограничение на коэффициенты такое же, как у первой стратегии. */
    private fun factor(rows: List<IntExamples.Case>, formula: ProbeFormula): Long? {
        val (a, b) = rows
        return formula.evaluate(b.input, a.input, b.expected, a.expected)
            ?.takeIf { it in -999L..999L }
    }

    private fun line(rows: List<IntExamples.Case>, k: Long): IntChain? {
        val (x, y) = rows.first()
        val shift = y - k * x
        if (shift !in -999L..999L || rows.any { k * it.input + shift != it.expected.toLong() }) return null
        return IntChain.compose(k.toInt(), shift.toInt(), false)
    }

    fun studyGaps(series: ProbeCuriosity.Series, previous: Strategy?): ProbeCuriosity.Finding<ProbeFormula>? {
        if (previous != Strategy.NEIGHBOURS) return ProbeCuriosity.Finding(null)
        fun sample(a: Int, b: Int, gap: Int) = listOf(-17, -17 + gap, 19).map {
            IntExamples.Case(it, a * it + b)
        }
        // У сравнения известен лишь исходный способ, без готового ответа.
        // Одинаковый прогноз нескольких деревьев проверяется один раз.
        val absent = Long.MIN_VALUE
        return series.run("Сборка способа. Как найти множитель без соседних входов?",
            listOf(7 to 36, -8 to 17, 11 to -29).map { (a, b) -> listOf(3, 5).map { sample(a, b, it) } },
            listOf(sample(13, 51, 4), sample(-19, -31, 7)), ProbeFormula.candidates,
            { previous.propose(it)?.affineAfter()?.first?.toLong() ?: absent },
            { rows, tree -> factor(rows, tree) ?: absent },
            { it.describe("x₂", "x₁", "y₂", "y₁") }) { rows, k, left ->
            if (k == absent) return@run ProbeResearch.Measurement(false, 1)
            // Отказ на первом же противоречии. Для оставшейся прямой
            // оплачиваем ещё сверку шагов и разбор полученного Kotlin.
            val chain = line(rows, k) ?: return@run ProbeResearch.Measurement(false, 1)
            if (left < 3) return@run ProbeResearch.Measurement(null, 1, true)
            ProbeResearch.Measurement(verified(rows, chain) != null, 3)
        }
    }

    data class Result(
        val meeting: ForgeCore.Meeting<*, *>, val program: Program?, val question: String?,
        /** Сравнения полных выходов после встречи. Отдельно от числа узлов поиска. */
        val comparisons: Int,
        val composition: ForgeCore.Trial<*, *>? = null,
        val stages: StagePlan? = null,
        /** Сколько разных пар продолжили, когда готового решения из двух частей не было. */
        val resumedPairs: Int = 0,
        val skipped: Int = 0,
        val equivalentOrders: Int = 0,
        val construction: IntChain? = null,
        val extraCost: Int = 0,
        val formula: ProbeFormula? = null,
    ) {
        val decision get() = if (construction != null) ForgeCore.Decision.UNIQUE
            else composition?.selection?.decision ?: meeting.trial.selection.decision
        val spent get() = meeting.trial.selection.nodes + meeting.trial.evaluations +
            (composition?.let { it.selection.nodes + it.evaluations } ?: 0) + extraCost
        // Остаток относится к встречам после построения индекса либо к продолжениям
        // уже оплаченных пар. Не смешиваем отсев целых групп и сравнения выходов.
        fun reviewNote(): String = listOfNotNull(
            meeting.trial.review?.let { "Проверил сдвиги у границ" to it },
            composition?.review?.let {
                (if (it.observed) "Сверил промежуточные значения с уже проверенными парами"
                else "Проверил возможные окончания троек") to it
            },
        ).joinToString(" ") { (why, r) ->
            "$why. Обычных проб нужно ${r.required}, осталось ${r.available}. " +
                (if (r.reserve > 0) "Из них сберёг ${r.reserve} на продолжение и вопрос. " else "") +
                "На проверку потрачено ${r.cost}, исключено вариантов ${r.excluded}." +
                when {
                    r == meeting.trial.review && meeting.question != null && meeting.forward == 0 ->
                        " Для вопроса подтверждены два разных прогноза."
                    r.tooMany -> " Все оставшиеся варианты проверить не успею."
                    else -> ""
                }
        }.let { note ->
            if (construction != null) {
                val how = formula?.let { "Множитель получен по формуле " +
                    it.describe("x₂", "x₁", "y₂", "y₁") + ". По примерам без соседних чисел" } ?: "По соседним входам"
                "$how вывел правило «${construction.description}». Сверил все открытые пары."
            }
            else if (equivalentOrders == 0) note else
                (note + " Объединил равнозначные цепочки замен. Повторов — $equivalentOrders.").trim()
        }

        fun evidence() = "Встречный поиск · от входа ${meeting.forward}, от результата ${meeting.backward}, " +
            "отсеяно пар ${meeting.trial.selection.rejected}, бюджет $spent/${ForgeCore.Profile.MOBILE.budget}" +
            reviewNote().let { if (it.isEmpty()) "" else " · $it" } +
            (if (skipped > 0) " · пропущено по контрпримеру $skipped" else "") +
            (composition?.let {
                if (resumedPairs > 0) " · пары не подошли, продолжено $resumedPairs · троек подошло ${it.candidates}"
                else " · из пар проверенных фрагментов подошло ${it.candidates}"
            } ?: "")
    }

    fun from(spec: TaskExamples?, repair: Boolean = false, first: Int? = null,
             fragments: List<ForgeFragment> = emptyList(), relay: Boolean = true): Result? {
        if (spec == null || spec.count < 2 || !requested(spec.goal, spec is StringExamples.Spec, repair)) return null
        // При ремонте можно менять порядок и пропускать доказанные отказы. Лимит общий.
        var reserve = 0
        val base = when (spec) {
            is StringExamples.Spec -> {
                val rows = if (first == null || first == 0) spec.examples
                    else spec.examples.toMutableList().apply { add(0, removeAt(first)) }
                StringSearch.find(rows)
            }
            is IntExamples.Spec -> {
                val width = fragments.count { it is IntFragment }
                val r = IntSearch.find(spec.examples, first = first, relay = relay,
                    pairCost = if (width == 0) 0 else 1 + width + width * width)
                reserve = r.reserve
                Result(r.meeting, r.chain?.program(),
                    r.meeting.question?.toString(), r.comparisons, skipped = r.skipped)
            }
        }
        val result = FragmentSearch.extend(base, fragments, spec, first, reserve, repair)
        if (repair || spec !is IntExamples.Spec || first != null || result.composition != null ||
            result.decision != ForgeCore.Decision.EXHAUSTED || result.spent + 3 > ForgeCore.Profile.MOBILE.budget)
            return result
        val strategy = SequenceReview.construction() ?: return result
        if (spec.count < 3 || spec.examples.all { it.expected in 0..100 }) return result
        val rows = spec.examples.sortedBy { it.input }
        val formula = if (strategy == Strategy.NEIGHBOURS && separated(rows)) SequenceReview.formula() else null
        val candidate = if (formula == null) construct(rows, strategy) else {
            // Отдельно оплачиваем обе ветви и соединение. Сохраняем
            // прежний приоритет и прежний расход на соседних входах.
            if (result.spent + 6 > ForgeCore.Profile.MOBILE.budget) return result
            sparse(rows, formula)
        }
        val cost = if (formula == null) 3 else 6
        if (candidate == null) return result.copy(extraCost = cost)
        return result.copy(program = candidate.program(), construction = candidate, extraCost = cost, formula = formula)
    }

    private fun separated(rows: List<IntExamples.Case>) =
        rows.zipWithNext().all { (a, b) -> b.input.toLong() - a.input > 1 }

    private fun sparse(rows: List<IntExamples.Case>, formula: ProbeFormula): IntChain? {
        val k = factor(rows, formula) ?: return null
        return verified(rows, line(rows, k) ?: return null)
    }

    /** Перепроверка готовой квитанции до загрузки учебной библиотеки.
     * У разных способов должен получиться один и тот же текст программы. */
    fun archived(rows: List<IntExamples.Case>): IntChain? {
        val old = IntSearch.find(rows)
        if (old.decision != ForgeCore.Decision.EXHAUSTED) return old.chain
        if (rows.size < 3 || rows.all { it.expected in 0..100 }) return null
        val sorted = rows.sortedBy { it.input }
        if (!separated(sorted)) return construct(sorted, Strategy.NEIGHBOURS)
        if (old.spent + 6 > ForgeCore.Profile.MOBILE.budget) return null
        return ProbeFormula.candidates.mapNotNull { factor(sorted, it) }.distinct()
            .mapNotNull { line(sorted, it) }.singleOrNull()?.let { verified(sorted, it) }
    }

    /** Выводим один черновик только там, где хотя бы один открытый
     * выход исключил ограничение 0…100. Проверяем шаги и запись Kotlin.
     * Для архива тот же приём можно повторить без чтения опыта. */
    fun construct(rows: List<IntExamples.Case>, strategy: Strategy): IntChain? {
        if (rows.size < 3 || rows.all { it.expected in 0..100 }) return null
        return verified(rows, strategy.propose(rows) ?: return null)
    }

    private fun verified(rows: List<IntExamples.Case>, candidate: IntChain): IntChain? {
        if (!rows.all { candidate.apply(it.input) == it.expected }) return null
        val run = IntExamples.operation(candidate.code) ?: return null
        return candidate.takeIf { rows.all { run(it.input) == it.expected } }
    }
}
