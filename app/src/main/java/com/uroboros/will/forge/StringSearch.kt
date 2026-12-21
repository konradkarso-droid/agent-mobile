package com.uroboros.will.forge

/**
 * Две половины известного строкового выражения. В Kotlin попадают только
 * операции из этого списка. Текст примера не становится литералом программы.
 */
internal object StringSearch {
    private enum class Case { SAME, LOWER, UPPER }

    private data class Start(val trim: Boolean, val mode: Case) {
        fun apply(input: String): String {
            val text = if (trim) input.trim() else input
            return when (mode) {
                Case.SAME -> text
                Case.LOWER -> text.lowercase()
                Case.UPPER -> text.uppercase()
            }
        }
    }

    private data class End(val fold: Boolean, val spaces: Boolean) {
        fun apply(text: String): String {
            val value = if (fold) text.replace('ё', 'е').replace('Ё', 'Е') else text
            return if (spaces) value.replace(' ', '_') else value
        }

        // Замены склеивают разные буквы. Обращаем только то, что известно
        // точно. Число ё сохраняется при смене регистра и обрезке. Подчёркивания
        // из исходной строки надо вычесть, прежде чем считать бывшие пробелы.
        fun before(row: StringExamples.Case): Key {
            val (input, expected) = row
            return Key(shape(expected), countYo(if (fold) input else expected),
                if (spaces) expected.count { it == '_' } - input.count { it == '_' }
                else expected.count { it == ' ' })
        }
    }

    private data class Key(val shape: String, val yo: Int, val spaces: Int)
    private fun shape(s: String) = s.replace('ё', 'е').replace('Ё', 'Е').replace(' ', '_')
    private fun countYo(s: String) = s.count { it == 'ё' || it == 'Ё' }
    private fun after(s: String) = Key(shape(s), countYo(s), s.count { it == ' ' })

    private val starts = Case.entries.flatMap { listOf(Start(false, it), Start(true, it)) }
    private val ends = listOf(End(false, false), End(true, false), End(false, true), End(true, true))
    // Пробелы внутри и снаружи, буква ё и смешанный регистр различают все 24 варианта.
    private val probes = listOf(" Ёж и ёж ", " ЛЁН и мёд ", " Ёлка и лёд ", " Ёмкий объём ")

    fun questions(rows: List<StringExamples.Case>) =
        (listOf(" -Ёж-ёж- ", "А_Б-В.Г,Д", " А-Б ", "Страße и Ёж") + probes)
            .asSequence().filter { x -> rows.none { it.input == x } }

    private fun program(a: Start, b: End): ExampleSearch.Program {
        val steps = mutableListOf<String>()
        val suffix = buildString {
            if (a.trim) { append(".trim()"); steps += "убрать пробелы по краям" }
            when (a.mode) {
                Case.LOWER -> { append(".lowercase()"); steps += "в нижний регистр" }
                Case.UPPER -> { append(".uppercase()"); steps += "в верхний регистр" }
                Case.SAME -> Unit
            }
            if (b.fold) { append(".replace('ё', 'е').replace('Ё', 'Е')"); steps += "ё и Ё заменить на е и Е" }
            if (b.spaces) { append(".replace(' ', '_')"); steps += "заменить пробелы на подчёркивания" }
        }
        val description = steps.joinToString(" → ").ifEmpty { "оставить строку без изменений" }
        return ExampleSearch.Program("text", "String", description, { b.apply(a.apply(it)) }) { it + suffix }
    }

    fun basic(trim: Boolean, lower: Boolean, upper: Boolean): ExampleSearch.Program {
        val mode = when {
            lower -> Case.LOWER
            upper -> Case.UPPER
            else -> Case.SAME
        }
        return program(Start(trim, mode), End(false, false))
    }

    fun find(rows: List<StringExamples.Case>, budget: Int = ForgeCore.Profile.MOBILE.budget): ExampleSearch.Result {
        require(rows.size in 2..12 && rows.distinctBy { it.input }.size == rows.size)
        val right = ends.filter { b -> rows.none {
            (b.fold && countYo(it.expected) > 0) || (b.spaces && ' ' in it.expected)
        } }
        var comparisons = 0
        val meeting = ForgeCore.meet(
            starts.size, right.size, ForgeCore.Profile.MOBILE, budget,
            forward = { i -> rows.map { after(starts[i].apply(it.input)) } },
            backward = { j -> rows.map { right[j].before(it) } },
            accepts = { i, j ->
                rows.all { row ->
                    comparisons++
                    right[j].apply(starts[i].apply(row.input)) == row.expected
                }
            },
            inputs = probes.asSequence().filter { x -> rows.none { it.input == x } },
            predict = { i, j, x -> right[j].apply(starts[i].apply(x)) },
        )
        val pick = meeting.trial.selection
        val chosen = if (pick.decision == ForgeCore.Decision.UNIQUE)
            program(starts[pick.picks[0]], right[pick.picks[1]]) else null
        return ExampleSearch.Result(meeting, chosen, meeting.question?.let { "«$it»" }, comparisons)
    }
}
