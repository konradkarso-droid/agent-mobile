package com.uroboros.will.forge

/** Один набор проверяемых выражений для разговора, сборки и сверки архива.
 * В ремонт выбранного файла не подставляется. */
internal object FirstDraft {
    /** Выбор зависит только от задачи и открытых примеров. Ответы контроля
     * читает прежняя проверка уже после компиляции. */
    fun create(spec: TaskExamples): String? = create(spec, ExampleSearch.from(spec))

    fun create(spec: TaskExamples, search: ExampleSearch.Result?): String? {
        if (spec.controlCount == 0) return null
        if (search != null)
            return search.program?.code?.takeIf { spec.check(it, hidden = false)?.matched == spec.count }
        if (spec is IntExamples.Spec && spec.count >= 2) {
            val chain = IntChain.parse(spec.goal)
            if (chain != null) return chain.code.takeIf { spec.check(it, hidden = false)?.matched == spec.count }
        }
        val sample = basic(spec.goal) ?: return null
        if (spec.prompt != "${spec.goal}\nПримеры: ${sample.shown}") return null
        return sample.code.takeIf { spec.check(it, hidden = false)?.matched == spec.count }
    }

    data class Preset(val shown: String, val held: String, val code: String, val text: ExampleSearch.Program? = null)

    /** Одинаковое усиление автоматических примеров до сборки и в исследовании.
     * Контроль зарезервирован, исходник ответа не участвует. */
    fun strongerExamples(goal: String, sample: Preset): String {
        var rows = sample.shown
        for (extra in TestStrength.extend(goal, rows)) {
            val expanded = "$rows, ${extra.input} → ${extra.expected}"
            if (!ForgeRepair.validTask("$goal\nПримеры: $expanded\nКонтроль: ${sample.held}")) break
            rows = expanded
        }
        return rows
    }

    private val framing = setOf("мне", "такую", "такая", "хочу", "нужна", "напиши", "создай", "сделай",
        "функция", "функцию", "которая", "чтобы", "в", "на", "по", "у", "из", "для",
        "кузница", "кузнице", "пожалуйста", "бы", "я", "хотел", "хотела", "хотелось", "простую", "простая")
    private val doubling = setOf("удвоить", "удвой", "удвоение", "удвоения", "удваивать", "удваивает",
        "удваивала", "удваивал", "удваивающая", "удваивающую", "удвоит", "удваивай")
    private val trim = setOf("убери", "убрать", "убирает", "убирала", "удали", "удалить", "удаляет",
        "удаляла", "обрежь", "обрезать", "обрезает", "обрезала", "удаления", "обрезки")
    private val convert = setOf("переводит", "переводила", "перевода", "перевести", "переведи",
        "приводи", "приводит", "приводила", "приведения", "привести", "приведи")
    private val textWords = setOf("строка", "строки", "строку", "строк", "текст", "текста", "тексте")
    private val token = Regex("""\p{L}+""")

    /** Одни правила для диалога и черновика. Незнакомая оговорка исключает
     * готовый вариант. В код попадают только операции из этого списка. */
    fun preset(goal: String): Preset? = IntChain.parse(goal)?.examples() ?: basic(goal)

    private val separators = mapOf("пробелы" to ' ', "дефисы" to '-', "подчеркивания" to '_',
        "точки" to '.', "запятые" to ',')
    internal val separatorSymbols get() = separators.values.toSet()
    private val replace = setOf("замени", "заменяет", "заменить", "меняет", "поменяй", "заменяла")

    // В Kotlin допускаются только символы из словаря. Произвольные литералы
    // из постановки, отрицания и дополнительные условия не разбираем.
    private fun substitution(goal: String): Preset? {
        val words = token.findAll(goal).map { it.value }.toList().dropWhile { it in framing }
        if (words.size != 4 || words[0] !in replace || words[2] != "на" || '-' in goal) return null
        val from = separators[words[1]] ?: return null
        val to = separators[words[3]] ?: return null
        if (from == to) return null
        val program = ExampleSearch.Program("text", "String", "заменить ${words[1]} на ${words[3]}",
            { it.replace(from, to) }, idempotent = true) { "$it.replace('$from', '$to')" }
        fun pair(x: String) = "«$x» → «${x.replace(from, to)}»"
        return Preset(pair("А${from}Б") + ", " + pair("Дом"), pair("${from}Ёж$from"), program.code, program)
    }

    /** Восстанавливаем действие из локального правила, без разбора сохранённого исходника. */
    fun textProgram(spec: StringExamples.Spec): ExampleSearch.Program? {
        if (ExampleSearch.requested(spec.goal, true)) return StringSearch.find(spec.examples).program
        val preset = basic(spec.goal) ?: return null
        return preset.text.takeIf { spec.prompt == "${spec.goal}\nПримеры: ${preset.shown}" }
    }

    private fun basic(goal: String): Preset? {
        val folded = goal.lowercase().replace('ё', 'е')
        if (folded.any { !it.isLetter() && it !in " ,.!-" }) return null
        substitution(folded)?.let { return it }
        val words = token.findAll(folded).map { it.value }.filterNot { it in framing }.toList()
        if (words.count { it in doubling } == 1 &&
            words.all { it in doubling || it in setOf("число", "числа", "целое", "целого") }) {
            return Preset("3 → 6, 0 → 0", "-7 → -14", "fun doubleNumber(n: Int): Int = n * 2")
        }
        val cut = words.count { it in trim } == 1 && "краям" in words &&
            words.any { it == "пробелы" || it == "пробелов" }
        val lower = "нижний" in words
        val upper = "верхний" in words
        val change = lower != upper && "регистр" in words && words.count { it in convert } == 1
        if (!cut && !change) return null
        val allowed = textWords.toMutableSet()
        if (cut) allowed.addAll(trim + setOf("пробелы", "пробелов", "краям"))
        if (change) allowed.addAll(convert + setOf("нижний", "верхний", "регистр"))
        if (cut && change) allowed.add("и")
        if (words.any { it !in allowed }) return null
        val program = StringSearch.basic(cut, lower, upper)
        fun text(shown: String, held: String) = Preset(shown, held, program.code, program)
        return when {
            cut && lower -> text("« Ёж » → «ёж», «А Б» → «а б»", "« ЛЁН » → «лён»")
            cut && upper -> text("« Ёж » → «ЁЖ», «а б» → «А Б»", "« лён » → «ЛЁН»")
            cut -> text("« Ёж » → «Ёж», «а б» → «а б»", "« ЛЁН » → «ЛЁН»")
            lower -> text("« Ёж » → « ёж »", "«ЛЁН» → «лён»")
            else -> text("« Ёж » → « ЁЖ »", "«лён» → «ЛЁН»")
        }
    }
}
