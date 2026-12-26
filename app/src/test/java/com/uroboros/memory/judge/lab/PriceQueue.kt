package com.uroboros.memory.judge.lab

import com.uroboros.memory.judge.lab.AdvanceQueue.Kind
import com.uroboros.memory.judge.lab.AdvanceQueue.Mode
import com.uroboros.memory.judge.lab.AdvanceQueue.PairId
import com.uroboros.memory.judge.lab.AdvanceQueue.Past
import com.uroboros.memory.judge.lab.PairGround.Basis
import com.uroboros.util.TextFold

/** Цена одного прохода на стенде. Состояние уже установлено при отборе.
 * Остальные основания читаем через запрос, не через готовую разметку.
 * Предел относится к дополнительным разборам внутри текущего выбора. */
internal object PriceQueue {
    data class Pick(val ids: List<Long>, val checks: Int, val learning: Int, val limited: Boolean,
                    val seen: Map<Long, Basis?>)

    // Оба шаблона PairGround для свойств и величин требуют одного
    // начального слова. Этот дешёвый отказ не подтверждает расхождение.
    fun possible(a: String, b: String): Boolean {
        if (a.length > 1500 || b.length > 1500 || ' ' !in a || ' ' !in b) return false
        return TextFold.fold(a.substringBefore(' ')) == TextFold.fold(b.substringBefore(' '))
    }

    fun choose(rows: List<PairId>, history: List<Past>, mode: Mode, limit: Int,
               possible: (Long) -> Boolean, inspect: (Long) -> Basis?): Pick {
        require(mode == Mode.EVIDENCE || mode == Mode.REPEATED)
        require(limit >= 0 && rows.size <= 4 && rows.all { it.id > 0 && it.basis == null })
        require(rows.distinctBy { it.id }.size == rows.size)
        val wanted = AdvanceQueue.forecast(history, mode)?.bases.orEmpty()
        val known = mutableMapOf<Long, Basis?>()
        for (row in rows) if (row.kind == Kind.STATE) known[row.id] = Basis.STATE
        var checks = 0
        var limited = false

        val screened = mutableSetOf<Long>()
        fun screen(row: PairId) {
            if (row.id !in known && screened.add(row.id) && !possible(row.id)) known[row.id] = null
        }

        fun matches(row: PairId): Boolean {
            if (row.id !in known) {
                if (checks == limit) {
                    limited = true
                    return false
                }
                checks++
                known[row.id] = inspect(row.id)
            }
            return known[row.id] in wanted
        }

        val first = rows.take(2)
        fun select(): List<PairId> {
            if (rows.size <= 2 || wanted.isEmpty()) return first
            if (first.any { known[it.id] in wanted }) return first
            rows.forEach(::screen)
            // Для замены нужны и претендент, и проверка обоих занятых
            // мест. Если даже при удаче бюджета не хватит, не начинаем.
            val protection = first.count { it.id !in known }
            // Сначала ищем претендента. Без него тратить разбор на
            // защиту исходных мест бессмысленно. На исчерпании лимита
            // не перескакиваем через неизвестную более раннюю пару.
            for (row in rows.drop(2)) {
                if (row.id in known && known[row.id] !in wanted) continue
                val needed = protection + if (row.id in known) 0 else 1
                if (checks + needed > limit) {
                    limited = true
                    return first
                }
                if (matches(row)) {
                    if (first.any { matches(it) } || limited) return first
                    return listOf(first.first(), row)
                }
                if (limited) return first
            }
            return first
        }
        val selected = select()
        // Для следующего прогноза нужны только выбранные основания.
        // Считаем и эту цену. Пропущенная проверка не даёт отрицательного голоса.
        var learning = 0
        if (mode == Mode.REPEATED) for (row in selected) {
            screen(row)
            if (row.id !in known) {
                learning++
                known[row.id] = inspect(row.id)
            }
        }
        val ids = selected.map { it.id }
        return Pick(ids, checks, learning, limited, known.filterKeys { it in ids })
    }
}
