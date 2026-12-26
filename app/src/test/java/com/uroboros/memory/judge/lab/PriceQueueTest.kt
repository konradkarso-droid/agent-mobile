package com.uroboros.memory.judge.lab

import com.uroboros.memory.judge.lab.AdvanceQueue.Kind
import com.uroboros.memory.judge.lab.AdvanceQueue.Mode
import com.uroboros.memory.judge.lab.AdvanceQueue.PairId
import com.uroboros.memory.judge.lab.AdvanceQueue.Past
import com.uroboros.memory.judge.lab.PairGround.Basis
import org.junit.Test

class PriceQueueTest {
    private val rows = (1L..4L).map { PairId(it, Kind.NOUN) }

    @Test fun allGroundsAndBudgets() {
        // Два вида пустого результата. Первый виден по началу,
        // второй требует разбора. Состояние известно ещё при отборе.
        val variants = listOf(null, null, Basis.STATE, Basis.PROPERTY, Basis.RANGE)
        for (code in 0 until 625) {
            var n = code
            val keys = rows.associate { row -> row.id to (n % 5).also { n /= 5 } }
            val full = rows.map { row ->
                val basis = variants[keys.getValue(row.id)]
                row.copy(kind = if (basis == Basis.STATE) Kind.STATE else Kind.NOUN, basis = basis)
            }
            val blind = full.map { it.copy(basis = null) }
            for (mask in 0..8) {
                val mode = if (mask == 8) Mode.EVIDENCE else Mode.REPEATED
                val history = Basis.entries.map { basis ->
                    Past(10L + basis.ordinal, Kind.NOUN, mask and (1 shl basis.ordinal) != 0, basis)
                }
                val window = AdvanceQueue.Window(AdvanceQueue.forecast(history, mode))
                full.forEach(window::offer)
                val target = window.finish().rows
                for (limit in 0..4) {
                    val screens = mutableSetOf<Long>()
                    val calls = mutableSetOf<Long>()
                    val pick = PriceQueue.choose(blind, history, mode, limit, {
                        check(screens.add(it) && keys.getValue(it) != 2)
                        keys.getValue(it) != 0
                    }) {
                        check(it in screens && calls.add(it) && keys.getValue(it) != 0)
                        variants[keys.getValue(it)]
                    }
                    check(pick.checks <= limit && calls.size == pick.checks + pick.learning)
                    if (limit == 4) check(!pick.limited)
                    if (pick.limited) check(pick.ids == listOf(1L, 2L))
                    else check(pick.ids == target.map { it.id })
                    if (mode == Mode.REPEATED) {
                        check(pick.seen == full.filter { it.id in pick.ids }.associate { it.id to it.basis })
                    } else check(pick.learning == 0)
                }
            }
        }
    }

    @Test fun noWastedProbeOrJumpPastUnknown() {
        val pick = PriceQueue.choose(rows.dropLast(1) + PairId(4, Kind.STATE),
            emptyList(), Mode.EVIDENCE, 2, { true }) { error("Не хватит на проверку занятых мест") }
        check(pick.limited && pick.ids == listOf(1L, 2L))
        val small = PriceQueue.choose(rows.take(2), emptyList(), Mode.EVIDENCE, 4,
            { error("Нет претендента") }) { error("Нет замены") }
        check(!small.limited && small.ids == pick.ids)
    }

    @Test fun learningOnlyForSelectedAfterWithdrawal() {
        val prior = Past(9, Kind.NOUN, true, Basis.RANGE)
        val pick = PriceQueue.choose(rows, listOf(prior, prior.copy(conflict = null)),
            Mode.REPEATED, 0, { it == 2L }) { check(it == 2L); Basis.PROPERTY }
        check(pick.checks == 0 && pick.learning == 1 && !pick.limited)
        check(pick.seen == mapOf(1L to null, 2L to Basis.PROPERTY))
    }

    @Test fun cheapScreenAndUntrustedInput() {
        check(PriceQueue.possible("ЛЁД 4 м.", "лëд 8 м."))
        check(!PriceQueue.possible("Лёд 4 м.", "Лес 8 м."))
        check(!PriceQueue.possible("Лёд", "Лёд 8 м."))
        for (bad in listOf(rows.take(1) + rows.first(), listOf(rows.first().copy(basis = Basis.RANGE)))) {
            check(runCatching {
                PriceQueue.choose(bad, emptyList(), Mode.EVIDENCE, 1, { true }, { null })
            }.exceptionOrNull() is IllegalArgumentException)
        }
    }
}
