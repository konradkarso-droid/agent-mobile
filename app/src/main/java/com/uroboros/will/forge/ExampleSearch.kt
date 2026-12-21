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
    fun requested(goal: String, strings: Boolean? = null): Boolean {
        val tokens = goal.lowercase().trim(' ', '.', '!', ',').split(spaces)
        return tokens.all { it in words || (strings != true && it in numeric) || (strings != false && it in text) } &&
            tokens.any { it in setOf("примерам", "парам", "закономерность", "правило") }
    }

    data class Program(val code: String, val description: String)
    data class Result(val meeting: ForgeCore.Meeting<*, *>, val program: Program?, val question: String?) {
        val decision get() = meeting.trial.selection.decision
        val spent get() = meeting.trial.selection.nodes + meeting.trial.evaluations
        fun evidence() = "Встречный поиск · от входа ${meeting.forward}, от результата ${meeting.backward}, " +
            "отсеяно пар ${meeting.trial.selection.rejected}, бюджет $spent/${ForgeCore.Profile.MOBILE.budget}"
    }

    fun from(spec: TaskExamples?): Result? {
        if (spec == null || spec.count < 2 || !requested(spec.goal, spec is StringExamples.Spec)) return null
        return when (spec) {
            is StringExamples.Spec -> StringSearch.find(spec.examples)
            is IntExamples.Spec -> {
                val r = IntSearch.find(spec.examples)
                Result(r.meeting, r.chain?.let { Program(it.code, it.description) }, r.meeting.question?.toString())
            }
        }
    }
}
