package com.uroboros.memory.judge.lab

import com.uroboros.memory.judge.lab.AdvanceQueue.Kind
import com.uroboros.memory.judge.lab.AdvanceQueue.PairId
import org.junit.Test

class ProbeOrderTest {
    @Test fun arbitraryPredictionsCannotChangeChoice() {
        // Отказ по форме, промах проверки, попадание, известное состояние.
        for (size in 0..4) for (code in 0 until (1 shl (2 * size))) {
            fun value(id: Long) = (code shr (id.toInt() * 2 - 2)) and 3
            val rows = (1..size).map {
                val id = it.toLong()
                PairId(id, if (value(id) == 3) Kind.STATE else Kind.NOUN)
            }
            val first = rows.take(2).map { it.id }
            val match = rows.firstOrNull { value(it.id) >= 2 }?.id
            val target = if (match == null || match in first) first else listOf(first.first(), match)
            for (mask in 0..15) {
                val seen = mutableSetOf<Long>()
                val checked = mutableSetOf<Long>()
                val pick = ProbeOrder.choose(rows, {
                    check(seen.add(it) && value(it) != 3)
                    value(it) != 0
                }, {
                    check(it in seen)
                    if ((mask shr (it.toInt() - 1)) and 1 == 0) 0.0 else 0.99
                }) {
                    check(it in seen && value(it) in 1..2 && checked.add(it))
                    value(it) == 2
                }
                check(pick.ids == target && pick.checks == checked.size)
            }
        }
    }

    @Test fun stopsWhenEitherSideSettlesChoice() {
        val rows = (1L..4L).map { PairId(it, Kind.NOUN) }
        val high = ProbeOrder.choose(rows, { true }, { if (it == 2L) 0.95 else 0.5 }) {
            check(it == 2L)
            true
        }
        check(high.protectFirst && high.checks == 1)
        val low = ProbeOrder.choose(rows, { true }, { 0.05 }) {
            check(it > 2L)
            false
        }
        check(!low.protectFirst && low.checks == 2 && low.ids == high.ids)
        for (p in listOf(1.0, -0.5, Double.NaN)) {
            check(runCatching {
                ProbeOrder.choose(rows, { true }, { p }) { error("Неверная оценка") }
            }.exceptionOrNull() is IllegalArgumentException)
        }
    }

    @Test fun formIsNecessaryButNotSufficient() {
        check(ProbeOrder.compatible("Код ВЕРЕН!", "Код неверен."))
        check(ProbeOrder.compatible("ЛЁД 4 м.", "лëд не меньше 4 м"))
        check(!ProbeOrder.compatible("Лёд 4 кг.", "лёд 4 г."))
        check(!ProbeOrder.compatible("Код верен.", "Код не верен."))
        check(!ProbeOrder.compatible("Код верен.", "Код недоступен."))
        check(ProbeOrder.estimate("Код верен.", "Код неверен.") >
              ProbeOrder.estimate("Код верен.", "Код доступен."))
    }
}
