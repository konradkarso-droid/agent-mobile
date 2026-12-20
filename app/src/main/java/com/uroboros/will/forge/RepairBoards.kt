package com.uroboros.will.forge

/**
 * Один исполнитель. Первая стратегия пробует минимальные правки по тексту.
 * Резервная начинает с опровергшего входа, при необходимости забирает
 * полезную замену первой. Общие только номера открытых примеров и текст правок.
 * Каждый новый вариант заново проходит все обязательные примеры.
 */
internal object RepairBoards {
    enum class Mode { SOLO, OPEN, RELAY }
    enum class Stop { MATCH, EXHAUSTED, BUDGET }
    data class Move(val board: String, val mask: Int, val first: Int, val spent: Int, val failed: Int?)
    data class Trial(val draft: String?, val moves: List<Move>, val stop: Stop, val limit: Int) {
        val spent get() = moves.sumOf { it.spent }
        fun describe() = buildString {
            append("Ремонт по примерам · проверок $spent/$limit")
            for (move in moves) {
                val kind = when (move.mask) { 1 -> "первая"; 2 -> "вторая"; else -> "обе" }
                append(" · ${move.board} ($kind), с №${move.first + 1}")
                if (move.failed != null) append(", отказ №${move.failed + 1}")
            }
            append(when (stop) {
                Stop.MATCH -> " · кандидат на сборку"
                Stop.BUDGET -> " · лимит проверок"
                Stop.EXHAUSTED -> " · нет решения"
            })
        }
    }

    /** null означает, что применим прежний поиск одной замены. Вход first
     * получен при проверке оригинала. Стоимость — одно вычисление на одном
     * открытом примере. Компиляции и независимый контроль остаются у ForgeRun. */
    fun trial(code: String, examples: List<StringExamples.Case>, first: Int,
              mode: Mode = Mode.RELAY, budget: Int = 3 * examples.size): Trial? {
        require(examples.size in 1..12 && first in examples.indices && budget in 0..3 * examples.size)
        val positions = StringExamples.pair(code) ?: return null
        val moves = mutableListOf<Move>()
        var remaining = budget
        var mask = 1
        var start = if (mode == Mode.SOLO) 0 else first
        var reserve = false
        while (mask <= 3) {
            if (remaining == 0) return Trial(null, moves, Stop.BUDGET, budget)
            val board = if (reserve) "Б" else "А"
            val chars = code.trim().toCharArray()
            for ((bit, pos) in positions.withIndex()) {
                if (mask and (1 shl bit) != 0) chars[pos] = chars[pos].lowercaseChar()
            }
            val candidate = String(chars)
            val operation = StringExamples.parse(candidate) ?: return Trial(null, moves, Stop.EXHAUSTED, budget)
            val before = remaining
            var failed: Int? = null
            // Выносим один вопрос вперёд. Остальные идут в порядке владельца.
            for (i in examples.indices) {
                if (remaining == 0) {
                    if (before > 0) moves += Move(board, mask, start, before, null)
                    return Trial(null, moves, Stop.BUDGET, budget)
                }
                val next = if (i == 0) start else if (i <= start) i - 1 else i
                val sample = examples[next]
                remaining--
                if (operation(sample.input) != sample.expected) {
                    failed = next
                    break
                }
            }
            moves += Move(board, mask, start, before - remaining, failed)
            if (failed == null) return Trial(candidate, moves, Stop.MATCH, budget)
            // Если первая замена исправила исходный контрпример, вторая
            // поодиночке его не исправит. Их входные буквы различны.
            // Это исключение недопустимо для произвольных цепочек replace.
            if (mode == Mode.RELAY) {
                reserve = !reserve
                start = failed
            }
            mask = if (reserve && mask == 1 && failed != first) 3 else mask + 1
        }
        return Trial(null, moves, Stop.EXHAUSTED, budget)
    }
}
