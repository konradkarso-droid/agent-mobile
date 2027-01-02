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
    ) {
        val decision get() = composition?.selection?.decision ?: meeting.trial.selection.decision
        val spent get() = meeting.trial.selection.nodes + meeting.trial.evaluations +
            (composition?.let { it.selection.nodes + it.evaluations } ?: 0)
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
            if (equivalentOrders == 0) note else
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
        return FragmentSearch.extend(base, fragments, spec, first, reserve, repair)
    }
}
