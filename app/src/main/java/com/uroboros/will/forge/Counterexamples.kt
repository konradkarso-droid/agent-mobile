package com.uroboros.will.forge

import com.uroboros.util.PromptBudget

/**
 * Дешёвая модель контракта для учебного заказа. Ни рефлексии, ни исполнения
 * черновика. Знаем ровно два replace после lowercase и шесть входов.
 * Сопоставление всего текста обязательно. Иная программа остаётся неизвестной.
 */
internal object Counterexamples {
    const val CORE_ORDER = "forge-core"
    const val ORDER = "forge-counterexamples"
    const val FIXTURE = "sha256:28eea4feb3fa612a2a3fa2cf10456fa426c63ab9edd93fc4fc8fee936a037f62"

    data class Failure(val input: Char, val expected: Char, val actual: Char) {
        fun example() = "fold(«$input») вернула «$actual», ожидалась «$expected»."
    }

    data class Check(val failures: List<Failure>) {
        val passed get() = failures.isEmpty()
        fun describe() = "TextFold · совпало ${cases.size - failures.size}/${cases.size}" +
            (failures.firstOrNull()?.let { " · " + it.example() } ?: "")
    }

    // Включены контроли сохранения обычной латинской и кириллической е.
    private val cases = listOf('ё' to 'е', 'ë' to 'е', 'e' to 'e', 'е' to 'е', 'Ё' to 'е', 'Ë' to 'е')
    private val shape = Regex(
        """\s*package\s+com\.uroboros\.util\s+object\s+TextFold\s*\{\s*""" +
        """fun\s+fold\s*\(\s*text\s*:\s*String\s*\)\s*:\s*String\s*=\s*text\.lowercase\(\)""" +
        """\s*\.replace\(\s*'([ёЁëËeе])'\s*,\s*'е'\s*\)""".repeat(2) + """\s*\}\s*"""
    )

    fun check(draft: String): Check? {
        if (draft.length > PromptBudget.DEFAULT_MAX_COMPONENT_BYTES) return null
        val match = shape.matchEntire(draft) ?: return null
        val (a, b) = match.destructured
        return Check(cases.mapNotNull { (input, expected) ->
            val actual = input.lowercaseChar().let { if (it == a.single() || it == b.single()) 'е' else it }
            if (actual == expected) null else Failure(input, expected, actual)
        })
    }

    data class Local(val draft: String, val initial: Check, val search: ForgeCore.Result)

    /** Только два символьных аргумента могут измениться. Порядок правил
     * сохраняет подходящую последнюю замену, если это возможно. */
    fun local(template: String, profile: ForgeCore.Profile): Local? {
        if (template.length > PromptBudget.DEFAULT_MAX_COMPONENT_BYTES ||
            ForgeIntake.checklistRef(template) != FIXTURE) return null
        val initial = check(template) ?: return null
        val match = shape.matchEntire(template) ?: return null
        val goals = cases.distinctBy { it.first.lowercaseChar() }
        val ordered = (match.groupValues[2] + "ёЁëËeе").toList().distinct()
        val task = ForgeCore.Task(
            "ёЁëËeе", goals.map { it.first.lowercaseChar() }.joinToString(""),
            goals.map { it.second }.joinToString(""), ordered.joinToString("") { "${it}е" }, 2,
        )
        val search = ForgeCore.solve(task, profile, feedback = false)
        if (search.status != ForgeCore.Status.MATCH) return null
        val result = template.toCharArray()
        for (i in search.program.indices) {
            val position = match.groups[i + 1]?.range?.first ?: return null
            result[position] = search.program[i][0]
        }
        val draft = String(result)
        if (check(draft)?.passed != true) return null
        return Local(draft, initial, search)
    }

    const val INSTRUCTION = "Исправь функцию Kotlin. Верни целиком один файл, только код без Markdown."

    fun prompt(failure: Failure, draft: String) =
        "Проверка не пройдена. ${failure.example()} Исправь причину.\n$draft"
}
