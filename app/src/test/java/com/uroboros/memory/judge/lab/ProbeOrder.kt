package com.uroboros.memory.judge.lab

import com.uroboros.memory.judge.lab.AdvanceQueue.Kind
import com.uroboros.memory.judge.lab.AdvanceQueue.PairId
import com.uroboros.util.TextFold

/** Одна и та же бронь по основанию. Прогноз меняет только порядок
 * запросов. Лимит полный, приоритеты и сами проверки не заменяются. */
internal object ProbeOrder {
    data class Pick(val ids: List<Long>, val checks: Int, val protectFirst: Boolean)
    private data class Candidate(val id: Long, val chance: Double)
    private data class Cost(val expected: Double, val miss: Double)

    // После исключения состояний остаются два точных шаблона PairGround.
    // Для величины необходимы цифры и одна единица, для свойства —
    // одно и то же слово с приставкой «не» и без неё. Словарь и границы
    // здесь не проверяются. При расширении шаблонов сверить и этот отказ.
    fun compatible(a: String, b: String): Boolean {
        if (!PriceQueue.possible(a, b)) return false
        fun tail(text: String) = TextFold.fold(text.substringAfter(' ')).removeSuffix(".")
        val x = tail(a)
        val y = tail(b)
        if (' ' in x || ' ' in y) {
            return ' ' in x && ' ' in y && x.substringAfterLast(' ') == y.substringAfterLast(' ') &&
                x.any { it in '0'..'9' } && y.any { it in '0'..'9' }
        }
        val left = x.removeSuffix("!")
        val right = y.removeSuffix("!")
        return left == "не$right" || right == "не$left"
    }

    // Объявленные вероятности для опыта, без подбора по ответам.
    // Два числа или возможное отрицание ещё не доказывают расхождение.
    fun estimate(a: String, b: String): Double {
        fun number(s: String) = s.any { it in '0'..'9' }
        fun negative(s: String) = s.startsWith("не", s.indexOf(' ') + 1, ignoreCase = true)
        return if ((number(a) && number(b)) || negative(a) != negative(b)) 0.5 else 0.125
    }

    // До первого успеха. Известное состояние останавливает поиск бесплатно.
    private fun cost(candidates: List<Candidate>): Cost {
        var miss = 1.0
        var expected = 0.0
        for (c in candidates) {
            if (c.chance != 1.0) expected += miss
            miss *= 1.0 - c.chance
        }
        return Cost(expected, miss)
    }

    fun choose(rows: List<PairId>, possible: (Long) -> Boolean, estimate: (Long) -> Double,
               inspect: (Long) -> Boolean): Pick {
        require(rows.size <= 4 && rows.all { it.id > 0 && it.basis == null })
        require(rows.distinctBy { it.id }.size == rows.size)
        val original = rows.take(2).map { it.id }
        if (rows.size <= 2 || rows.take(2).any { it.kind == Kind.STATE }) return Pick(original, 0, false)
        fun candidate(row: PairId): Candidate? {
            if (row.kind == Kind.STATE) return Candidate(row.id, 1.0)
            if (!possible(row.id)) return null
            val chance = estimate(row.id)
            require(chance >= 0.0 && chance < 1.0)
            return Candidate(row.id, chance)
        }
        // Более поздний претендент не может обойти более раннего.
        val incoming = mutableListOf<Candidate>()
        for (row in rows.drop(2)) {
            candidate(row)?.let { incoming.add(it) }
            if (row.kind == Kind.STATE) break
        }
        if (incoming.isEmpty()) return Pick(original, 0, false)
        // Любое подтверждение на занятых местах одинаково защищает очередь.
        val guards = rows.take(2).mapNotNull(::candidate).sortedByDescending { it.chance }
        val a = cost(guards)
        val b = cost(incoming)
        // С допущением независимости. Занятые места требуют продолжения
        // при неудаче, претенденты — при успехе. При равенстве сохраняем порядок.
        val protect = a.expected + a.miss * b.expected < b.expected + (1 - b.miss) * a.expected
        var checks = 0
        fun hit(c: Candidate): Boolean {
            if (c.chance == 1.0) return true
            checks++
            return inspect(c.id)
        }
        if (protect && guards.any(::hit)) return Pick(original, checks, true)
        val match = incoming.firstOrNull(::hit)
        val ids = if (match == null || (!protect && guards.any(::hit))) original
                  else listOf(original.first(), match.id)
        return Pick(ids, checks, protect)
    }
}
