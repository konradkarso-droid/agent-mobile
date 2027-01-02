package com.uroboros.will.forge

/**
 * Ищем незаданное условие на буквы правок. Каждую следующую букву
 * оставляем, только если она разделила ещё хотя бы две версии
 * и не склеила уже различённые. Прогнозы не становятся примерами.
 * Поиск ограничен. Отсутствие вопроса не доказывает равносильность.
 */
internal object RepairQuestion {
    data class Result(val input: String?, val spent: Int, val answerBytes: Int = 0)

    enum class Join(val label: String) {
        FIRST("повторить первую букву"), LAST("повторить последнюю букву"), SPLIT("разделить буквы дефисом");

        fun input(letters: List<Char>) = when (this) {
            FIRST -> letters.first().toString().repeat(3)
            LAST -> letters.last().toString().repeat(3)
            SPLIT -> letters.joinToString("-")
        }
    }

    // Две одиночные правки одной программы. Слитная запись может
    // запустить замену подстроки и скрыть различие между ними.
    private data class Case(val symbols: String, val reversed: Boolean) {
        val letters get() = symbols.take(2).let { if (reversed) it.reversed() else it }.toList()
        fun versions(): List<(String) -> String> {
            val (a, b, z) = symbols.toList()
            val source = "fun f(x: String) = x.lowercase()"
            return listOf(
                "$source.replace('$a','$z').lowercase().replace(\"$a$b\",\"$z$z\")",
                "$source.replace('${a.uppercaseChar()}','$z').lowercase().replace('$a','$z').replace('$b','$z')",
            ).map { checkNotNull(StringExamples.parse(it)) }
        }
    }

    fun study(series: ProbeCuriosity.Series) = series.run(
        "Ремонт. Как разделить правки при занятых коротких входах?",
        listOf("abe", "кву", "frz").mapIndexed { i, abc -> listOf(Case(abc, i % 2 == 1), Case(abc, i % 2 == 0)) },
        listOf(Case("πηδ", true), Case("żło", false)), Join.entries, { "" },
        { row, method -> method.input(row.letters) }, { it.label }) { row, x, left ->
        // Открытые и отложенные входы заняты. Предсказывать для них нельзя.
        val letters = row.letters
        val occupied = letters.flatMap { a -> listOf(a.toString()) + letters.map { b -> "$a$b" } }.toSet()
        if (x.isEmpty()) {
            val old = infer(row.versions(), letters.toSet(), occupied, left, join = null)
            return@run ProbeResearch.Measurement(old.input != null, maxOf(1, old.spent))
        }
        if (x in occupied) return@run ProbeResearch.Measurement(false, 1)
        if (left < 2) return@run ProbeResearch.Measurement(null, 0, true)
        val rules = row.versions()
        val outputs = rules.map { it(x) }
        if (outputs.distinct().size < rules.size) return@run ProbeResearch.Measurement(false, 2)
        if (left < 4) return@run ProbeResearch.Measurement(null, 2, true)
        val again = rules.map { it(x) }
        ProbeResearch.Measurement(true.takeIf { outputs == again }, 4)
    }

    fun infer(
        live: List<(String) -> String>, letters: Set<Char>, occupied: Set<String>,
        budget: Int = ForgeCore.Profile.MOBILE.budget, join: Join? = SequenceReview.repairJoin(),
    ): Result {
        require(budget in 0..ForgeCore.Profile.MOBILE.budget)
        if (live.size !in 2..4) return Result(null, 0)
        val alphabet = letters.filter { it.isLetter() }
        val tried = occupied.toMutableSet()
        var spent = 0
        var word = ""
        var groups = List(live.size) { "" }
        // Два одинаковых ответа обозначают ещё не разделённую пару.
        fun refine(x: String): Result? {
            if (budget - spent < 2 * live.size || !tried.add(x)) return null
            spent += live.size
            val answers = live.map { it(x) }
            if (answers.any { s -> s.length > 80 || s.any { it in "«»\\\r\n" || it.isISOControl() } })
                return null
            var gain = false
            for (i in live.indices) for (j in 0 until i) {
                val same = answers[i] == answers[j]
                if (groups[i] != groups[j] && same) return null
                if (groups[i] == groups[j] && !same) gain = true
            }
            if (!gain) return null
            if (answers.distinct().size == live.size) {
                // Проверяем именно готовое слово. Стыки замен могут
                // изменить эффект букв. Повтор тоже расходует бюджет.
                val input = ForgeQuestions.separate(live.indices.toList(), listOf(x), budget = live.size) { i, probe ->
                    spent++
                    live[i](probe).takeIf { it == answers[i] }
                }
                if (input == null) return Result(null, spent)
                return Result(input, spent, answers.maxOf { it.toByteArray().size })
            }
            word = x
            groups = answers
            return null
        }
        for (c in alphabet) refine(c.toString())?.let { return it }
        // Если одиночная буква занята или недостаточна, проверяем
        // составной вход. Занятые входы не подаём даже на прогноз.
        for (c in alphabet) {
            val prefix = word
            refine(prefix + c)?.let { return it }
            refine(c + prefix)?.let { return it }
            if (c.toString() in occupied) refine(prefix + c + c)?.let { return it }
        }
        // Даже при отсутствии различий по одной букве важным
        // может оказаться их соседство.
        for (a in alphabet) for (b in alphabet) {
            if (budget - spent < 2 * live.size) return Result(null, spent)
            refine(word + a + b)?.let { return it }
        }
        // Если все короткие входы заняты, используем только остаток
        // бюджета. Ответы контроля сюда не передаются. Перепроверка та же.
        if (join != null && alphabet.size in 2..8)
            refine(join.input(alphabet))?.let { return it }
        return Result(null, spent)
    }
}
