package com.uroboros.memory.judge.lab

import com.uroboros.memory.judge.MemoryJudge
import com.uroboros.memory.judge.SieveDecision
import com.uroboros.memory.judge.lab.CourtTransfer.Rule

/** Один и тот же ответ используется во всех сравнениях. Пропущенная
 * пара не становится согласием. Отключённое сито пропускает пару дальше. */
internal object CourtScore {
    data class Sample(
        val group: CourtTransfer.Group,
        val conflict: Boolean,
        val result: CourtComparison.Result,
        val fastMs: Long,
        val textMs: Long,
    ) {
        init {
            require(result.stop == null && result.theme != null && result.judgement != null)
            require(result.fast !is SieveDecision.Stop && fastMs >= 0 && textMs >= 0)
        }

        val disputed get() = result.judgement?.verdict == MemoryJudge.Verdict.DISPUTE
        val dropped get() = result.fast is SieveDecision.Drop
        val ordersDiffer get() = result.judgement!!.let {
            it.forward != null && it.backward != null && it.forward != it.backward
        }
    }

    data class Score(
        val candidates: Int, val printed: Int, val found: Int, val falseAlarms: Int,
        val outside: Int, val filtered: Int, val missedByModel: Int,
        val unknown: Int, val unreadable: Int, val orderChanges: Int, val costMs: Long,
    )

    /** Оценка цены по замеренным частям, не время отдельного повтора.
     * Загрузку и четыре чтения эталонов за границу суммы выносим отдельно. */
    fun rate(rows: List<Sample>, rule: Rule?, useFast: Boolean): Score {
        val chosen = rows.filter { rule == null || rule in CourtTransfer.rules(it.result.theme) }
        val printed = chosen.filterNot { useFast && it.dropped }
        return Score(
            chosen.size, printed.size,
            printed.count { it.conflict && it.disputed }, printed.count { !it.conflict && it.disputed },
            rows.count { it.conflict } - chosen.count { it.conflict },
            chosen.count { it.conflict } - printed.count { it.conflict },
            printed.count { it.conflict && !it.disputed },
            printed.count { it.result.uncertain },
            printed.count { it.result.judgement?.verdict == MemoryJudge.Verdict.UNREADABLE },
            printed.count { it.ordersDiffer },
            printed.sumOf { it.textMs } + if (useFast) chosen.sumOf { it.fastMs } else 0,
        )
    }

    fun describe(rows: List<Sample>) = buildString {
        appendLine("Всего ${rows.size}, спорных ${rows.count { it.conflict }}, совместимых ${rows.count { !it.conflict }}.")
        appendLine("Без показаний сита ${rows.count { it.result.row == null }}. " +
            "Сито отсеяло бы пар с двумя единицами ${rows.count { it.result.missed }}.")
        val timed = rows.filter { it.result.timeQuestion != null }
        appendLine("Вопрос о времени при двух единицах    ·    совместимых ${timed.count { !it.conflict }}, споров ${timed.count { it.conflict }}")
        appendLine("отбор | сито | кандидаты | печать | найдено | ложные | потери по словам / ситу / ответам | четвёрки | нечитаемые | разный порядок | мс")
        for (rule in Rule.entries + listOf(null)) for (useFast in listOf(true, false)) {
            val r = rate(rows, rule, useFast)
            appendLine("${rule?.title ?: "Все пары"} | ${if (useFast) "да" else "нет"} | " +
                "${r.candidates} | ${r.printed} | ${r.found} | ${r.falseAlarms} | " +
                "${r.outside} / ${r.filtered} / ${r.missedByModel} | " +
                "${r.unknown} | ${r.unreadable} | ${r.orderChanges} | ${r.costMs}")
        }
        for ((group, subset) in rows.groupBy { it.group }) {
            val all = rate(subset, null, false)
            appendLine("${group.title} без фильтров    ·    найдено ${all.found}, ложных ${all.falseAlarms}")
        }
    }
}
