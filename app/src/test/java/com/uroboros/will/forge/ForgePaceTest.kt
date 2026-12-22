package com.uroboros.will.forge

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class ForgePaceTest {
    private var data = "[]"
    private var now = 0L
    private var level: Int? = 80
    private var model: String? = "A"
    private fun pace(kind: String = "module/44") = ForgePace(kind, { model }, { now }, { level }, 30,
        { data }, { data = it })

    private fun example(seconds: Int = 20, drop: Int = 2, reused: Boolean = false) {
        level = 80
        val run = pace()
        now += 1000
        run.compile(1)
        now += 3000
        run.part(reused)
        level = 80 - drop
        now += (seconds - 4) * 1000L
        run.finish(true)
    }

    @Test fun firstPredictionIsFrozenBeforeConsentAndExcludesCooling() = runBlocking {
        example(20)
        example(60)
        assertNull(pace().estimate().millis)
        example(21)
        val plan = pace().estimate()
        assertEquals(21000L, plan.millis)
        now += 1000000
        val run = pace()
        now += 1000
        run.compile(1)
        assertTrue(run.line.contains("20 с"))
        run.admit { now += 500000; true }
        now += 3000
        run.part(false)
        assertTrue(run.line.contains("17 с"))
        now += 15000
        val final = run.finish(true, plan)
        assertTrue(final, final.contains("19 с") && final.contains("по плану 21 с") && final.contains("ошибка 2 с"))
        assertEquals(21000L, JSONArray(data).getJSONObject(3).getLong("planned"))
    }

    @Test fun differentRoutesAndSlowerPrefixChangeTheEstimate() {
        repeat(3) { example() }
        val cache = pace()
        cache.compile(1)
        cache.part(true)
        assertTrue(cache.line.contains("0/3"))
        repeat(3) { example(8, reused = true) }
        val fresh = pace()
        assertEquals(8000L, fresh.estimate().millis)
        now += 1000
        fresh.compile(1)
        now += 3000
        fresh.part(false)
        assertTrue(fresh.line.contains("16 с"))
        fresh.compile(2)
        assertTrue(fresh.line.contains("0/3"))
        assertNull(pace("module/2").estimate().millis)
        model = "B"
        assertNull(pace().estimate().millis)
    }

    @Test fun noFalseBatteryAssuranceAndNoLearningFromFailedRuns() {
        repeat(3) { example(drop = 0) }
        assertTrue(pace().line.contains("неизвестен"))
        example(drop = 5)
        level = 34
        assertTrue(pace().line.contains("может опуститься"))
        level = 70
        assertTrue(pace().line.contains("должно остаться"))
        level = null
        assertFalse(pace().line.contains("должно остаться"))
        val before = data
        val stopped = pace()
        now += 2000
        stopped.finish(false)
        val interrupted = pace()
        model = "B"
        now += 1000
        interrupted.finish(true)
        assertEquals(before, data)
    }

    @Test fun plugOrIncreaseDropsOnlyChargeAndHistoryStaysBounded() {
        repeat(35) {
            level = 64
            val run = pace()
            now += 1000
            level = if (it % 2 == 0) null else 65
            run.compile(1)
            level = 60
            now += 2000
            run.finish(true)
        }
        assertEquals(32, JSONArray(data).length())
        assertFalse(data.contains("cost"))
        assertFalse(data.contains("level"))
        assertEquals(3000L, pace().estimate().millis)
        data = "?"
        assertTrue(pace().line.contains("не прочиталась"))
    }

    @Test fun onlyPredictionsActuallyMadeAtPlanningEnterTheTwoWindows() {
        repeat(3) { example() }
        repeat(6) { i ->
            val run = pace()
            val plan = run.estimate()
            assertFalse(plan.line.contains("Медианная ошибка"))
            now += requireNotNull(plan.millis) + if (i < 3) 7000 else 2000
            run.finish(true, plan)
        }
        assertTrue(pace().estimate().line.contains("7 с → 2 с"))
        assertFalse(pace("other").estimate().line.contains("Медианная ошибка"))
    }

    @Test fun refusalsAndOldSuccessOnlyDataDoNotBiasOdds() {
        repeat(3) { example() }
        val old = JSONArray(data)
        for (i in 0 until old.length()) old.getJSONObject(i).remove("success")
        data = old.toString()
        assertNull(pace().estimate().rate)
        assertEquals(20000L, pace().estimate().millis)
        val before = data
        for (stop in listOf(ForgeRun.Stop.COMPILER, ForgeRun.Stop.GATES, ForgeRun.Stop.COOLING,
            ForgeRun.Stop.NO_DIAGNOSTICS, null)) {
            val run = pace()
            now += 900
            run.finish(false, stop = stop)
        }
        assertEquals(before, data)
        example()
        repeat(2) {
            val run = pace()
            now += 100000
            run.finish(false, stop = ForgeRun.Stop.SAMPLES)
        }
        val estimate = pace().estimate()
        assertEquals(1, estimate.successes)
        assertEquals(3, estimate.trials)
        assertEquals(1.0 / 3, estimate.rate!!, 0.00001)
        assertEquals(20000L, estimate.millis)
        assertNull(pace("other").estimate().rate)
        model = "B"
        assertNull(pace().estimate().rate)
    }

    @Test fun twoBoundedWindowsKeepTimingSeparateFromFailures() {
        repeat(35) { example() }
        repeat(50) {
            val run = pace()
            now += 1000
            run.finish(false, stop = ForgeRun.Stop.LIMIT)
        }
        assertEquals(64, JSONArray(data).length())
        val estimate = pace().estimate()
        assertEquals(32, estimate.trials)
        assertEquals(0, estimate.successes)
        assertEquals(20000L, estimate.millis)
        level = 32
        assertEquals(true, pace().estimate().reserveRisk)
        level = null
        assertNull(pace().estimate().reserveRisk)
        repeat(33) { example() }
        assertEquals(32, JSONArray(data).length())
        assertEquals(32, pace().estimate().successes)
    }
}
