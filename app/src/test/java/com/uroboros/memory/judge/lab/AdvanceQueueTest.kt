package com.uroboros.memory.judge.lab

import com.uroboros.memory.judge.lab.AdvanceQueue.Booking
import com.uroboros.memory.judge.lab.AdvanceQueue.Kind.*
import com.uroboros.memory.judge.lab.AdvanceQueue.Mode
import com.uroboros.memory.judge.lab.AdvanceQueue.Outcome
import com.uroboros.memory.judge.lab.AdvanceQueue.PairId
import com.uroboros.memory.judge.lab.AdvanceQueue.Past
import com.uroboros.memory.judge.lab.AdvanceQueue.Window
import org.junit.Test

class AdvanceQueueTest {
    private val known = listOf(Past(1, STATE, true), Past(2, NOUN, false), Past(3, STATE, true))
    private fun guarded(rows: List<Past>) = AdvanceQueue.forecast(rows, Mode.GUARDED)

    @Test fun noDoubleVoteAndNoSupportFromUnknown() {
        check(guarded(known) == Booking(STATE, setOf(NOUN)))
        check(guarded(known.dropLast(1) + known.first()) == null)
        check(guarded(known + Past(1, STATE, false)) == null)
        check(guarded(known + Past(2, NOUN, null)) == null)
        check(guarded(known + Past(3, STATE, null)) == null)
        check(guarded(known + listOf(Past(4, PERSON, null), Past(5, PERSON, false))) == null)
        for (mode in Mode.entries) {
            val fixed = mode == Mode.STATE_ONLY || mode == Mode.EVIDENCE
            check((AdvanceQueue.forecast(emptyList(), mode) != null) == fixed)
        }
        check(AdvanceQueue.forecast(known, Mode.ONE)?.kind == STATE)
        check(AdvanceQueue.forecast(known + Past(3, STATE, false), Mode.TWO) == null)
        check(AdvanceQueue.forecast(known.take(1) + known.first(), Mode.TWO) == null)
    }

    @Test fun firstPlaceReleaseAndProtection() {
        val first = PairId(1, PERSON)
        val second = PairId(2, NOUN)
        val reserved = PairId(3, STATE)
        fun select(vararg rows: PairId): AdvanceQueue.Result {
            val window = Window(guarded(known))
            rows.forEach(window::offer)
            val result = window.finish()
            check(runCatching { window.finish() }.isFailure)
            check(runCatching { window.offer(first) }.isFailure)
            return result
        }
        check(select().rows.isEmpty())
        check(select(first, first).rows == listOf(first))
        check(select(first, second, first).outcome == Outcome.RELEASED)
        check(select(first, second, first).rows == listOf(first, second))
        check(select(reserved, second, first).outcome == Outcome.ALREADY)
        check(select(first, reserved, second).rows == listOf(first, reserved))
        check(select(second, first, reserved).outcome == Outcome.PROTECTED)
        check(select(second, first, reserved).rows == listOf(second, first))
        check(select(first, second, reserved, reserved).outcome == Outcome.REPLACED)
        check(select(first, second, reserved, reserved).rows == listOf(first, reserved))
    }

    @Test fun everyOrderRetainsCapacityWithoutAutorenewal() {
        val items = listOf(PairId(1, PERSON), PairId(2, NOUN), PairId(3, SIMILAR), PairId(4, STATE))
        for (i in 0 until 256) {
            val rows = List(4) { items[(i shr (2 * it)) and 3] }
            for (mode in Mode.entries) {
                val window = Window(AdvanceQueue.forecast(known, mode))
                rows.forEach(window::offer)
                val result = window.finish().rows
                check(result.first() == rows.first())
                check(result.distinct() == result && result.size == minOf(rows.distinct().size, 2))
                check(result.all { it in rows })
                val next = Window(null)
                rows.forEach(next::offer)
                check(next.finish().rows == rows.distinct().take(2))
            }
        }
    }
}
