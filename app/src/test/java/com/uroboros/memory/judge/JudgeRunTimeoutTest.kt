package com.uroboros.memory.judge

import com.uroboros.llm.GenerationEnd
import com.uroboros.llm.LayerRead
import com.uroboros.memory.Layer
import com.uroboros.memory.Sticker
import com.uroboros.memory.StickerDao
import com.uroboros.memory.judge.lab.CourtComparison
import com.uroboros.memory.judge.lab.CourtStudy
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JudgeRunTimeoutTest {
    private val records = listOf(
        Sticker(id = 1, content = "Корабль стоит в порту у причала.", createdAt = 100),
        Sticker(id = 2, content = "Корабль вышел из порта утром.", createdAt = 200),
        Sticker(id = 3, content = "Корабль вернулся в порт вечером.", createdAt = 300),
    )
    private val saved = mutableListOf<JudgeVerdict>()
    private val timeouts = MemoryTimeouts()
    private val stickers = proxy(StickerDao::class.java) { method, _ ->
        when (method.name) {
            "getExpired" -> emptyList<Sticker>()
            "getAll" -> records
            else -> error("Unexpected sticker call ${method.name}")
        }
    }
    private val verdicts = proxy(JudgeVerdictDao::class.java) { method, args ->
        when (method.name) {
            "forgetVerdictsOfDeletedStickers", "forgetOtherJudges" -> 0
            "judged" -> saved.count { it.firstId == args[0] && it.secondId == args[1] && it.loadFingerprint == args[2] }
            "put" -> { saved += args[0] as JudgeVerdict }
            else -> error("Unexpected verdict call ${method.name}")
        }
    }

    @Test fun invalidLayerTransfersAllNewPairsToThePrintedJudgeOnce() = runBlocking {
        val directions = DirectJudgeDirections.parse(
            java.io.File("src/main/assets/judge/pryamoy_sud.txt").takeIf { it.isFile }
                ?.readText() ?: java.io.File("app/src/main/assets/judge/pryamoy_sud.txt").readText()
        )
        val width = (directions as DirectJudgeDirections.Parsed.Ok).directions.width
        val cache = proxy(JudgeSieveDao::class.java) { method, _ ->
            when (method.name) {
                "forgetOtherSieves", "forgetSievesOfDeletedStickers" -> 0
                "get" -> null
                else -> error("Не ожидали записи в сито: ${method.name}")
            }
        }
        var reads = 0
        val filter = DirectSieve(directions, cache, "fp") { _, _, _, _ ->
            reads++
            com.uroboros.llm.LayerRead.Read(FloatArray(width).also { it[0] = Float.NaN })
        }
        var calls = 0
        val run = judge(filter) { calls++; "1" }
        val report = run.run("test", 60_000)
        assertEquals(1, reads)
        assertEquals(6, calls)
        assertEquals(3, report.disputes)
        assertEquals(0, report.droppedByDirect)
        assertEquals(0, report.remaining)
        assertEquals(3, saved.map { it.firstId to it.secondId }.distinct().size)
        assertTrue(report.direct.orEmpty().contains("ошибка числа"))
        assertFalse(run.hasPending("test"))
    }

    @Test fun skippedReverseLayerNeverReplacesTextVotesOrBypassesProtection() = runBlocking {
        val raw = java.io.File("src/main/assets/judge/pryamoy_sud.txt").takeIf { it.isFile }
            ?.readText() ?: java.io.File("app/src/main/assets/judge/pryamoy_sud.txt").readText()
        val (high, low) = CourtStudy.exampleLayer(raw)
        val cache = CourtComparison.Scratch()
        var reads = 0
        val filter = DirectSieve(DirectJudgeDirections.parse(raw), cache, "fp", true) { _, _, _, _ ->
            LayerRead.Read(if (++reads in 3..4) low else high)
        }
        var calls = 0
        val run = judge(filter) {
            when (++calls) {
                4 -> "2"
                6 -> throw JudgeGenerationException("критическая зона", GenerationEnd.WATCHDOG_CRITICAL)
                else -> "1"
            }
        }
        val report = run.run("test", 60_000)
        assertEquals(8, reads)
        assertEquals(2, filter.skippedReads)
        assertEquals(6, calls)
        assertEquals(listOf("11", "12"), saved.map { it.forward + it.backward })
        assertEquals(listOf("DISPUTE", "NO_DISPUTE"), saved.map { it.verdict })
        assertEquals(RunOutcome.INTERRUPTED, report.outcome)
        assertEquals(1, report.remaining)
        assertTrue(run.hasPending("test"))
    }

    @Test fun noFallbackAfterBudgetWasSpentReadingTheLayer() = runBlocking {
        val sieve = object : PairSieve {
            override suspend fun begin() = Unit
            override suspend fun dropped(firstId: Long, secondId: Long) = false
            override suspend fun decide(first: Sticker, second: Sticker): SieveDecision {
                kotlinx.coroutines.delay(120)
                return SieveDecision.Off("ошибка числа при чтении слоя")
            }
            override fun report() = "прямое чтение"
        }
        val run = judge(sieve) { error("Время на печатный ответ уже вышло") }
        val report = run.run("test", 100)
        assertEquals(RunOutcome.INTERRUPTED, report.outcome)
        assertEquals("кончилось отведённое время", report.interruptedBy)
        assertEquals(3, report.remaining)
        assertTrue(saved.isEmpty())
        assertTrue(run.hasPending("test"))
    }

    @Test
    fun timeoutInFirstAnswerDefersThePairAndLeavesOtherPairsRunnable() = runBlocking {
        var calls = 0
        val report = judge {
            if (++calls == 1) throw JudgeGenerationException("лимит", GenerationEnd.WATCHDOG_TIMEOUT)
            "2"
        }.run("test", 60_000)

        assertEquals(RunOutcome.COMPLETED, report.outcome)
        assertEquals(5, calls)
        assertEquals(2, report.judged)
        assertEquals(1, report.remaining)
        val (first, second) = report.deferredByTimeout.single()
        assertTrue(saved.none { it.firstId == first && it.secondId == second })
        assertEquals(1, judge { "2" }.run("test", 60_000).judged)
        assertEquals(3, saved.size)
        assertTrue(timeouts.all().isEmpty())
    }

    @Test
    fun timeoutInDirectReadStillFiltersLaterPairs() = runBlocking {
        var reads = 0
        val dropped = mutableSetOf<Pair<Long, Long>>()
        val sieve = object : PairSieve {
            override suspend fun begin() = Unit
            override suspend fun dropped(firstId: Long, secondId: Long) = (firstId to secondId) in dropped
            override suspend fun decide(first: Sticker, second: Sticker): SieveDecision {
                if (++reads == 1) return SieveDecision.Stop(GenerationEnd.WATCHDOG_TIMEOUT)
                dropped += first.id to second.id
                return SieveDecision.Drop
            }
            override fun report() = "прямое чтение"
        }
        val report = judge(sieve) { error("Печатному судье не было передачи") }.run("test", 60_000)
        assertEquals(3, reads)
        assertEquals(0, report.judged)
        assertEquals(2, report.droppedByDirect)
        assertEquals(1, report.remaining)
        assertEquals(1, report.deferredByTimeout.size)
    }

    @Test fun deferredPairWaitsWhileOneRecordIsColdOrUnderReview() = runBlocking {
        var calls = 0
        val report = judge {
            if (++calls == 1) throw JudgeGenerationException("лимит", GenerationEnd.WATCHDOG_TIMEOUT)
            "2"
        }.run("test", 60_000)
        val (first, second) = report.deferredByTimeout.single()
        val record = records.single { it.id == first }
        val timeout = timeouts.all().single()
        val silent = judge { error("Запись временно недоступна для суда") }

        record.layer = Layer.BLUE.name
        assertFalse(silent.hasPending("test"))
        assertEquals(0, silent.run("test", 60_000).judged)
        record.layer = Layer.GREEN.name
        record.reviewPending = true
        assertFalse(silent.hasPending("test"))
        assertEquals(0, silent.run("test", 60_000).judged)
        assertEquals(timeout, timeouts.all().single())

        record.reviewPending = false
        assertTrue(silent.hasPending("test"))
        assertEquals(1, judge { "2" }.run("test", 60_000).judged)
        assertEquals(1, saved.count { it.firstId == first && it.secondId == second })
        assertTrue(timeouts.all().isEmpty())
        assertFalse(silent.hasPending("test"))
    }

    @Test
    fun aSecondTimeoutMovesThePairToManualReviewUntilReturned() = runBlocking {
        var calls = 0
        val firstRun = judge {
            if (++calls == 1) throw JudgeGenerationException("лимит", GenerationEnd.WATCHDOG_TIMEOUT)
            "2"
        }.run("test", 60_000)
        val (first, second) = firstRun.deferredByTimeout.single()
        assertTrue(timeouts.pendingReview().isEmpty())

        val secondRun = judge {
            throw JudgeGenerationException("лимит", GenerationEnd.WATCHDOG_TIMEOUT)
        }.run("test", 60_000)
        assertEquals(1, secondRun.sentToManual)
        assertTrue(secondRun.deferredByTimeout.isEmpty())
        assertEquals(0, secondRun.remaining)
        assertEquals(JudgeStage.PRINTED, timeouts.pendingReview().single().stage)
        assertFalse(judge { error("Пара ждёт ручного суда") }.hasPending("test"))
        assertEquals(RunOutcome.NOTHING_TO_JUDGE, judge { error("Пара ждёт ручного суда") }.run("test", 60_000).outcome)

        assertEquals(1, timeouts.returnToQueue(first, second))
        assertTrue(judge { "2" }.hasPending("test"))
        assertEquals(1, judge { "2" }.run("test", 60_000).judged)
    }

    @Test
    fun timeoutWhileCheckingEtalonEndsTheRunBeforeAnyPair() = runBlocking {
        val sieve = object : PairSieve {
            override suspend fun begin() = Unit
            override suspend fun dropped(firstId: Long, secondId: Long) = false
            override suspend fun decide(first: Sticker, second: Sticker) =
                SieveDecision.Stop(GenerationEnd.WATCHDOG_TIMEOUT, checkingEtalon = true)
            override fun report() = "нет законченных чтений"
        }
        val report = judge(sieve) { error("Эталон не проверен") }.run("test", 60_000)
        assertEquals(RunOutcome.INTERRUPTED, report.outcome)
        assertTrue(report.interruptedBy.orEmpty().contains("проверка эталона прямого судьи"))
        assertEquals(3, report.remaining)
        assertTrue(report.deferredByTimeout.isEmpty())
        assertTrue(saved.isEmpty())
    }

    @Test
    fun criticalZoneEndsTheRunAndKeepsAnIncompletePairPending() = runBlocking {
        var calls = 0
        val clock = Clock()
        val report = judge(meter = clock.meter) {
            calls++
            clock.advance(300_000, 0)
            throw JudgeGenerationException("критическая зона", GenerationEnd.WATCHDOG_CRITICAL)
        }.run("test", 60_000)

        assertEquals(RunOutcome.INTERRUPTED, report.outcome)
        assertTrue(report.interruptedBy.orEmpty().contains("опасной зоне"))
        assertEquals(1, calls)
        assertTrue(report.deferredByCpu.isEmpty())
        assertTrue(timeouts.all().isEmpty())
        assertEquals(3, report.remaining)
        assertTrue(report.deferredByTimeout.isEmpty())
        assertTrue(saved.isEmpty())
    }

    private class Clock {
        var elapsed = 900_000L
        var cpu = 100_000L
        val meter = JudgeCallMeter(300_000) { JudgeCallMeter.Reading(elapsed, cpu) }

        fun advance(wallMs: Long, cpuMs: Long) {
            elapsed += wallMs
            cpu += cpuMs
        }
    }

    @Test fun directPauseLeavesOnePairForTheNextRunAndDoesNotRetryIt() = runBlocking {
        val clock = Clock()
        val seen = mutableSetOf<Pair<Long, Long>>()
        val sieve = object : PairSieve {
            override suspend fun begin() = Unit
            override suspend fun dropped(firstId: Long, secondId: Long) = false
            override suspend fun decide(first: Sticker, second: Sticker): SieveDecision {
                assertTrue(seen.add(first.id to second.id))
                clock.meter.begin(JudgeStage.DIRECT)
                if (seen.size > 1) return SieveDecision.Keep
                clock.advance(300_000, 2_000)
                return SieveDecision.Stop(GenerationEnd.WATCHDOG_TIMEOUT)
            }
            override fun report() = "прямое чтение"
        }
        var calls = 0
        val run = judge(sieve, clock.meter) { calls++; "2" }
        val report = run.run("test", 60_000)
        assertEquals(3, seen.size)
        assertEquals(4, calls)
        assertEquals(2, report.judged)
        assertEquals(1, report.remaining)
        assertEquals(JudgeCpuPause(JudgeStage.DIRECT, 300_000, 2_000), report.deferredByCpu.single())
        assertTrue(report.deferredByTimeout.isEmpty())
        assertTrue(timeouts.all().isEmpty())
        assertTrue(run.hasPending("test"))
        assertEquals(1, judge { "2" }.run("test", 60_000).judged)
        assertEquals(3, saved.size)
    }

    @Test fun reversePauseDoesNotCountTheFirstAnswerOrChangeAPreviousTimeout() = runBlocking {
        var calls = 0
        judge {
            if (++calls == 1) throw JudgeGenerationException("лимит", GenerationEnd.WATCHDOG_TIMEOUT)
            "2"
        }.run("test", 60_000)
        val old = timeouts.all().single()
        val clock = Clock()
        repeat(2) {
            calls = 0
            val report = judge(meter = clock.meter) {
                if (++calls == 1) {
                    clock.advance(20_000, 60_000)
                    "1"
                } else {
                    clock.advance(1_159_000, 22_000)
                    throw JudgeGenerationException("лимит", GenerationEnd.WATCHDOG_TIMEOUT)
                }
            }.run("test", 60_000)
            assertEquals(2, calls)
            assertEquals(1, report.remaining)
            assertEquals(0, report.sentToManual)
            assertTrue(report.deferredByTimeout.isEmpty())
            assertEquals(JudgeCpuPause(JudgeStage.PRINTED, 1_159_000, 22_000), report.deferredByCpu.single())
            assertEquals(old, timeouts.all().single())
            assertEquals(2, saved.size)
        }
        val next = judge(meter = clock.meter) {
            clock.advance(300_000, 30_000)
            throw JudgeGenerationException("лимит", GenerationEnd.WATCHDOG_TIMEOUT)
        }.run("test", 60_000)
        assertEquals(1, next.sentToManual)
        assertTrue(next.deferredByCpu.isEmpty())
    }

    @Test fun aPauseRequiresTwoValidReadingsOfTheSameCallAndTheFullLimit() {
        fun pause(wall: Long, cpu: Long): JudgeCpuPause? {
            val clock = Clock()
            clock.meter.begin(JudgeStage.PRINTED)
            clock.advance(wall, cpu)
            return clock.meter.takePause(JudgeStage.PRINTED)
        }
        assertEquals(null, pause(299_999, 0))
        assertEquals(null, pause(-1, 0))
        assertEquals(null, pause(300_000, -1))
        assertEquals(null, pause(300_000, 30_000))
        assertEquals(null, pause(900_000, 40_000))
        assertEquals(null, pause(300_000, 700_000))
        assertEquals(29_999L, pause(300_000, 29_999)?.cpuMs)
        val clock = Clock()
        clock.meter.begin(JudgeStage.DIRECT)
        clock.advance(300_000, 0)
        assertEquals(null, clock.meter.takePause(JudgeStage.PRINTED))
        assertEquals(null, clock.meter.takePause(JudgeStage.DIRECT))
        clock.meter.begin(JudgeStage.DIRECT)
        clock.advance(300_000, 0)
        assertEquals(0L, clock.meter.takePause(JudgeStage.DIRECT)?.cpuMs)
        assertEquals(null, clock.meter.takePause(JudgeStage.DIRECT))
    }

    @Test fun failedMeasurementLeavesTheUsualTimeoutRuleInForce() = runBlocking {
        var attempt = 0
        val meter = JudgeCallMeter(300_000) {
            when (++attempt) {
                1 -> JudgeCallMeter.Reading(5, 5)
                2 -> error("Нет показаний")
                else -> null
            }
        }
        val report = judge(meter = meter) {
            throw JudgeGenerationException("лимит", GenerationEnd.WATCHDOG_TIMEOUT)
        }.run("test", 60_000)
        assertTrue(report.deferredByCpu.isEmpty())
        assertEquals(3, report.deferredByTimeout.size)
        assertEquals(3, timeouts.all().size)
    }

    private fun judge(
        sieve: PairSieve? = null,
        meter: JudgeCallMeter? = null,
        answer: () -> String,
    ) = JudgeRun(
        { it() }, stickers, verdicts, object : MemoryJudge.Llm {
            override suspend fun answer(system: String, request: String): String {
                meter?.begin(JudgeStage.PRINTED)
                return answer()
            }
        }, timeouts, sieve, meter = meter,
    )

    private class MemoryTimeouts : JudgeTimeoutDao {
        private val rows = mutableMapOf<JudgePairIds, JudgeTimeout>()

        override suspend fun insertRow(row: JudgeTimeoutRow): Long {
            val timeout = JudgeTimeout(
                row.firstId, row.secondId, JudgeStage.valueOf(row.stage), row.lastAt, row.repeated, row.humanDispute,
            )
            return if (rows.putIfAbsent(JudgePairIds(row.firstId, row.secondId), timeout) == null) 1L else -1L
        }

        override suspend fun repeat(first: Long, second: Long, stage: JudgeStage, at: Long): Int {
            val key = JudgePairIds(first, second)
            val row = rows[key]?.takeUnless { it.repeated } ?: return 0
            rows[key] = row.copy(repeated = true, stage = stage, lastAt = at)
            return 1
        }

        override suspend fun all() = rows.values.toList()
        override suspend fun held() = rows.filterValues { it.repeated }.keys.toList()
        override suspend fun pendingReview() = rows.values.filter { it.repeated && it.humanDispute == null }
        override suspend fun forgetDeletedRecords() = Unit

        override suspend fun clearFirstTimeout(first: Long, second: Long) {
            val key = JudgePairIds(first, second)
            if (rows[key]?.repeated == false) rows.remove(key)
        }

        override suspend fun returnToQueue(first: Long, second: Long): Int {
            val key = JudgePairIds(first, second)
            val row = rows[key] ?: return 0
            if (!row.repeated || row.humanDispute != null) return 0
            rows.remove(key)
            return 1
        }

        override suspend fun review(first: Long, second: Long, dispute: Boolean): Int = error("Решение человека проверяет Room")
    }

    private fun <T : Any> proxy(type: Class<T>, call: (Method, Array<out Any?>) -> Any?): T =
        requireNotNull(type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
            call(method, args ?: emptyArray())
        }))
}
