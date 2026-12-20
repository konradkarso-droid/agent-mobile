package com.uroboros.will.forge

/**
 * Дешёвая модель контракта для учебного заказа. Ни рефлексии, ни исполнения
 * черновика. Знаем ровно два replace после lowercase и шесть входов.
 * Сопоставление всего текста обязательно. Иная программа остаётся неизвестной.
 */
internal object Counterexamples {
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
        if (draft.length > ForgeRun.MAX_DRAFT_BYTES) return null
        val match = shape.matchEntire(draft) ?: return null
        val (a, b) = match.destructured
        return Check(cases.mapNotNull { (input, expected) ->
            val actual = input.lowercaseChar().let { if (it == a.single() || it == b.single()) 'е' else it }
            if (actual == expected) null else Failure(input, expected, actual)
        })
    }

    const val INSTRUCTION = "Исправь функцию Kotlin. Верни целиком один файл, только код без Markdown."

    fun prompt(failure: Failure, draft: String) =
        "Проверка не пройдена. ${failure.example()} Исправь причину.\n$draft"
}
