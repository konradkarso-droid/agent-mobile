package com.uroboros.will.forge

/**
 * Ищем незаданное условие на буквы правок. Каждую следующую букву
 * оставляем, только если она разделила ещё хотя бы две версии
 * и не склеила уже различённые. Прогнозы не становятся примерами.
 * Поиск ограничен. Отсутствие вопроса не доказывает равносильность.
 */
internal object RepairQuestion {
    data class Result(val input: String?, val spent: Int, val answerBytes: Int = 0)

    fun infer(
        live: List<(String) -> String>, letters: Set<Char>, occupied: Set<String>,
        budget: Int = ForgeCore.Profile.MOBILE.budget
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
        return Result(null, spent)
    }
}
