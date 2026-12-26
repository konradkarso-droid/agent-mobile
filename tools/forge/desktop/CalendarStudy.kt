package com.uroboros.will

import com.uroboros.memory.judge.lab.CourtBoards
import com.uroboros.memory.judge.lab.CourtBoards.Fact
import com.uroboros.memory.judge.lab.CourtBoards.Stop
import com.uroboros.memory.judge.lab.ShadowCourt
import com.uroboros.memory.nav.PersonKey
import com.uroboros.safety.SafetyZone
import com.uroboros.safety.SafetyZoneSource
import java.time.DayOfWeek
import java.time.YearMonth
import java.time.temporal.TemporalAdjusters.dayOfWeekInMonth
import kotlinx.coroutines.flow.MutableStateFlow

/** Перенос за пределы кода. Один известный день, остальные вопросы
 * строим по оставшимся объяснениям. Ответы третьих недель закрыты.
 * Календарь синтетический. Наблюдений о людях здесь нет. */
internal suspend fun calendarStudy(damage: Boolean) {
    val guard = object : SafetyZoneSource {
        override val zone = MutableStateFlow(SafetyZone.COMFORT)
    }
    var cases = 0
    var wrong = 0
    var ordinary = 0
    var targeted = 0
    var falseVeto = 0
    var missing = 0
    var reads = 0
    for (start in listOf(YearMonth.of(2028, 2), YearMonth.of(2028, 12))) {
        for (day in DayOfWeek.values()) {
            val s = ShadowCourt.Schedule(PersonKey.OWNER, "экран", null, 2L,
                setOf(1L, 2L), "дежурство", day, start)
            fun index(month: Int, occurrence: Int): Int {
                val date = start.plusMonths(month.toLong()).atDay(1).with(dayOfWeekInMonth(occurrence, day))
                return s.dates.indexOf(date).also { check(it >= 0) }
            }
            val checks = (0..1).map { index(it, 3) }
            val inputs = (0..1).flatMap { m -> (1..2).map { index(m, it) } }
            val versions = s.versions
            fun bit(i: Int, p: Int) = if (versions[i].predicts(p)) 1 else 0
            for (first in inputs) for (truth in versions.indices) {
                cases++
                val asked = mutableListOf(first)
                val facts = mutableListOf<Fact>()
                val view = GapCycle.MapView(versions.indices.map { listOf(bit(it, first)) }, listOf("день"))
                val state = GapCycle.run(view, listOf(0), GapCycle.Mode.EXPLORE, 4, guard,
                    construct = { left ->
                        fun gain(p: Int): Int {
                            val n = left.sumOf { bit(it, p) }
                            return minOf(n, left.size - n)
                        }
                        val next = inputs.filter { it !in asked && gain(it) > 0 }.maxByOrNull(::gain)
                        next?.let { p ->
                            asked.add(p)
                            versions.indices.map { bit(it, p) }
                        }
                    },
                    read = { i ->
                        val p = asked[i]
                        val yes = versions[truth].predicts(p) xor (damage && i == 1)
                        facts.add(Fact(p, yes, "лист-$p"))
                        if (yes) 1 else 0
                    },
                )
                reads += facts.size
                if (state.stop != GapCycle.Stop.UNIQUE) {
                    missing++
                    continue
                }
                val winner = versions[state.left.single()]
                val board = CourtBoards.examine(versions, asked, facts)
                check(board.stop == Stop.NO_CONTROL && board.remaining.single() == winner.name)
                // Независимое правило выбора. Какие альтернативы согласны
                // с исходной датой, расходятся ровно в одном новом ответе
                // и дают другой прогноз для ещё не открытого дня?
                val rivals = versions.filter { v ->
                    v.predicts(first) == facts.first().yes && facts.count { v.predicts(it.probe) != it.yes } == 1
                }
                val next = checks.maxByOrNull { p -> rivals.count { it.predicts(p) != winner.predicts(p) } }!!
                fun accepts(p: Int): Boolean {
                    val closed = Fact(p, versions[truth].predicts(p), "контроль-$p")
                    val verdict = CourtBoards.examine(versions, asked, facts, listOf(closed)).stop
                    check(verdict == Stop.FIT || verdict == Stop.VETO)
                    return verdict == Stop.FIT
                }
                val fixed = accepts(checks.first())
                val planned = accepts(next)
                if (winner != versions[truth]) {
                    wrong++
                    if (fixed) ordinary++
                    if (planned) targeted++
                } else if (!planned || !fixed) falseVeto++
            }
        }
    }
    println(listOf("calendar", damage, cases, reads, missing, wrong, ordinary, targeted, falseVeto).joinToString("\t"))
}
