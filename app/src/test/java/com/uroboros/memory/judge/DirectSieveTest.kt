package com.uroboros.memory.judge

import com.uroboros.llm.GenerationEnd
import com.uroboros.llm.LayerRead
import com.uroboros.memory.Sticker
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Сито прямого судьи с подставным чтением: «состояние» — одно число, доля
 * «спорят» выходит из него через направление ширины 1 (логит спора = x,
 * остальные 0). Числа выбираются тестом, модели нет.
 */
class DirectSieveTest {

    private val directions = DirectJudgeDirections.parse(
        """
        версия 1
        слой 21
        ширина 1
        mu 0
        sd 1
        w_spor 1
        w_soglasie 0
        w_nesvyazany 0
        b 0 0 0
        """.trimIndent()
    )

    private class Store : JudgeSieveDao {
        val rows = mutableMapOf<Pair<Long, Long>, SieveReading>()
        override suspend fun put(reading: SieveReading) { rows[reading.firstId to reading.secondId] = reading }
        override suspend fun putRow(row: JudgeSieveRow) = error("двойник принимает домен через put")
        override suspend fun get(firstId: Long, secondId: Long, fingerprint: String) =
            rows[firstId to secondId]?.takeIf { it.sieveFingerprint == fingerprint }
        override suspend fun countFor(fingerprint: String) = rows.values.count { it.sieveFingerprint == fingerprint }
        override suspend fun passedForward(fingerprint: String, threshold: Double): Int =
            error("счёт архива не должен вызываться при проверке пары")
        override suspend fun countDropped(fingerprint: String) = rows.values.count { it.sieveFingerprint == fingerprint && !it.kept }
        override suspend fun forgetOtherSieves(fingerprint: String) = 0
        override suspend fun carry(from: String, to: String) = 0
        override suspend fun forgetSievesOfDeletedStickers() = 0
    }

    /**
     * Подставное чтение: тест задаёт долю «спорят» (или готовый исход чтения),
     * состояние подбирается так, чтобы направление дало ровно её:
     * p = e^x / (e^x + 2). Считает чтения.
     */
    private class Reader(val share: (head: String, tail: String) -> Any) {
        var reads = 0
        suspend fun read(wall: String, head: String, tail: String, layer: Int): LayerRead {
            reads++
            return when (val r = share(head, tail)) {
                is Double -> LayerRead.Read(floatArrayOf(kotlin.math.ln(2 * r / (1 - r)).toFloat()))
                is LayerRead -> r
                else -> error("не то")
            }
        }
    }

    /** Эталон проходит: спор 0,95, несвязанные 0,02; прочие пары — [pairShare]. */
    private fun reader(pairShare: (String, String) -> Any) = Reader { head, tail ->
        val (dA, dB) = DirectJudge.ETALON_DISPUTE
        val (uA, uB) = DirectJudge.ETALON_UNRELATED
        when {
            head.endsWith("Запись А: $dA\nЗапись Б:") && tail == " $dB" -> 0.95
            head.endsWith("Запись А: $dB\nЗапись Б:") && tail == " $dA" -> 0.95
            head.endsWith("Запись А: $uA\nЗапись Б:") && tail == " $uB" -> 0.02
            head.endsWith("Запись А: $uB\nЗапись Б:") && tail == " $uA" -> 0.02
            else -> pairShare(head, tail)
        }
    }

    private fun sticker(id: Long, text: String) = Sticker(id = id, content = text)

    private fun sieve(store: Store, r: Reader) = DirectSieve(directions, store, "fp", r::read)

    @Test fun estimateDoesNotSkipReadsOrCountCacheEtalonFirstPairOrReverseOnly() = runBlocking {
        val store = Store()
        val r = reader { _, tail -> if (tail == " В") 0.02 else 0.95 }
        val s = sieve(store, r)
        val a = sticker(1, "А")
        val b = sticker(2, "Б")
        val c = sticker(3, "В")
        val d = sticker(4, "Г")
        s.begin()
        for (other in listOf(b, b, c, d, d)) assertEquals(SieveDecision.Keep, s.decide(a, other))
        assertEquals(10, r.reads)
        assertEquals(10, s.layerCalls)
        assertEquals(3, store.rows.size)
        assertEquals(1, s.optionalReads)
        assertTrue(s.optionalNs >= 0)
    }

    @Test fun onlyForwardSignalAfterFirstFreshPairSkipsReverseWithoutWritingHalfAPair() = runBlocking {
        val store = Store()
        val cached = SieveReading(1L, 2L, "fp", 0.9, 0.1, true, 1L, 1L)
        store.put(cached)
        val r = reader { head, tail ->
            when {
                tail == " В" || tail == " Г" -> 0.95
                head.endsWith("Запись А: Д\nЗапись Б:") -> 0.95
                else -> 0.02
            }
        }
        val s = DirectSieve(directions, store, "fp", true, r::read)
        val a = sticker(1, "А")
        s.begin()
        assertEquals(SieveDecision.Keep, s.decide(a, sticker(2, "Б")))
        assertEquals(0, r.reads)
        assertEquals(SieveDecision.Keep, s.decide(a, sticker(3, "В")))
        assertEquals(6, r.reads)
        assertEquals(SieveDecision.Keep, s.decide(a, sticker(4, "Г")))
        assertEquals(7, r.reads)
        assertFalse(s.dropped(1, 4))
        assertEquals(SieveDecision.Keep, s.decide(a, sticker(5, "Д")))
        assertEquals(9, r.reads)
        assertEquals(SieveDecision.Drop, s.decide(a, sticker(6, "Е")))
        assertTrue(s.dropped(1, 6))
        assertEquals(11, s.layerCalls)
        assertEquals(1, s.skippedReads)
        assertEquals(0, s.optionalReads)
        assertEquals(cached, store.rows[1L to 2L])
        assertEquals(setOf(2L, 3L, 5L, 6L), store.rows.keys.map { it.second }.toSet())
    }

    @Test fun interruptedFirstPairCannotEnableShortcutAndWeakSignalStillHonoursStop() = runBlocking {
        val store = Store()
        var step = 0
        val stop = LayerRead.Stopped(GenerationEnd.WATCHDOG_TIMEOUT)
        val r = reader { _, _ ->
            when (++step) {
                2, 6 -> stop
                5 -> 0.02
                else -> 0.95
            }
        }
        val s = DirectSieve(directions, store, "fp", true, r::read)
        val a = sticker(1, "А")
        val stopped = SieveDecision.Stop(GenerationEnd.WATCHDOG_TIMEOUT)
        assertEquals(stopped, s.decide(a, sticker(2, "Б")))
        assertEquals(SieveDecision.Keep, s.decide(a, sticker(3, "В")))
        assertEquals(stopped, s.decide(a, sticker(4, "Г")))
        assertEquals(10, s.layerCalls)
        assertEquals(0, s.skippedReads)
        assertEquals(1L to 3L, store.rows.keys.single())
    }

    @Test fun invalidEtalonOrEitherPairReadingDisablesFilteringWithoutStoring() = runBlocking {
        for (x in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            // Четыре чтения эталона и два чтения пары. До сбоя всё штатно.
            for (at in 1..6) {
                val store = Store()
                val healthy = reader { _, _ -> 0.02 }
                var calls = 0
                val filter = sieve(store, Reader { head, tail ->
                    if (++calls == at) LayerRead.Read(floatArrayOf(x)) else healthy.share(head, tail)
                })
                filter.begin()
                assertTrue(filter.decide(sticker(1, "А"), sticker(2, "Б")) is SieveDecision.Off)
                assertFalse(filter.dropped(1, 2))
                assertTrue(filter.report().contains("ошибка числа"))
                assertTrue(filter.decide(sticker(3, "В"), sticker(4, "Г")) is SieveDecision.Off)
                assertEquals(at, calls)
                assertTrue(store.rows.isEmpty())
            }
        }
    }

    @Test fun invalidOldReadingCannotHideAPairOrRewriteTheCache() = runBlocking {
        for (p in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, -0.01, 1.01)) {
            val store = Store()
            val old = SieveReading(1L, 2L, "fp", 0.02, p, false, 1L, 1L)
            store.put(old)
            val filter = sieve(store, Reader { _, _ -> error("Повтор измерения не нужен") })
            assertFalse(filter.dropped(1, 2))
            assertTrue(filter.decide(sticker(1, "А"), sticker(2, "Б")) is SieveDecision.Off)
            assertEquals(old, store.rows.values.single())
        }
    }

    @Test
    fun `уверенное «не спорят» отбрасывается и запоминается`() = runBlocking {
        val store = Store()
        val r = reader { _, _ -> 0.05 }
        val s = sieve(store, r)
        assertEquals(SieveDecision.Drop, s.decide(sticker(1, "а"), sticker(2, "б")))
        assertTrue(s.dropped(1, 2))
        assertEquals(6, r.reads) // эталон 4 + пара 2
    }

    @Test
    fun `сомнительная пара идёт печатному судье и отброшенной не считается`() = runBlocking {
        val store = Store()
        // «спорят» выше порога только в одном порядке — этого достаточно, чтобы пара шла дальше
        val above = DirectJudge.SIEVE_THRESHOLD + 0.05
        val s = sieve(store, reader { _, tail -> if (tail == " б") above else 0.05 })
        assertEquals(SieveDecision.Keep, s.decide(sticker(1, "а"), sticker(2, "б")))
        assertFalse(s.dropped(1, 2))
    }

    @Test
    fun `прочитанная пара не читается второй раз`() = runBlocking {
        val store = Store()
        val r = reader { _, _ -> 0.05 }
        sieve(store, r).decide(sticker(1, "а"), sticker(2, "б"))
        val again = reader { _, _ -> error("второе чтение") }
        assertEquals(SieveDecision.Drop, sieve(store, again).decide(sticker(1, "а"), sticker(2, "б")))
    }

    @Test
    fun `эталон не узнан — ни одна пара не отбрасывается`() = runBlocking {
        val store = Store()
        // чужая модель: всё ровно
        val s = sieve(store, Reader { _, _ -> 0.33 })
        assertTrue(s.decide(sticker(1, "а"), sticker(2, "б")) is SieveDecision.Off)
        assertTrue(s.decide(sticker(3, "в"), sticker(4, "г")) is SieveDecision.Off)
        assertTrue(store.rows.isEmpty())
        assertTrue(s.report().startsWith("выключено"))
    }

    @Test
    fun `сбой чтения выключает сито на весь прогон, пара не пропадает`() = runBlocking {
        val store = Store()
        val s = sieve(store, reader { _, _ -> LayerRead.Failed("сбой") })
        assertTrue(s.decide(sticker(1, "а"), sticker(2, "б")) is SieveDecision.Off)
        assertFalse(s.dropped(1, 2))
        assertTrue(s.decide(sticker(3, "в"), sticker(4, "г")) is SieveDecision.Off)
    }

    @Test
    fun `сторож остановил — прогон обрывается, решения нет`() = runBlocking {
        val store = Store()
        val s = sieve(store, reader { _, _ -> LayerRead.Stopped(GenerationEnd.WATCHDOG_CRITICAL) })
        assertEquals(SieveDecision.Stop(GenerationEnd.WATCHDOG_CRITICAL), s.decide(sticker(1, "а"), sticker(2, "б")))
        assertTrue(store.rows.isEmpty())
    }

    @Test
    fun `сторож прервал эталон до чтения пары`() = runBlocking {
        val store = Store()
        val r = Reader { _, _ -> LayerRead.Stopped(GenerationEnd.WATCHDOG_TIMEOUT) }
        val s = sieve(store, r)
        assertEquals(
            SieveDecision.Stop(GenerationEnd.WATCHDOG_TIMEOUT, checkingEtalon = true),
            s.decide(sticker(1, "а"), sticker(2, "б")),
        )
        assertEquals(1, r.reads)
        assertTrue(store.rows.isEmpty())
    }

    @Test
    fun `нет направления — сито молчит словами`() = runBlocking {
        val s = DirectSieve(DirectJudgeDirections.Parsed.Bad("нет файла"), Store(), "fp") { _, _, _, _ -> error("читать нельзя") }
        assertTrue(s.decide(sticker(1, "а"), sticker(2, "б")) is SieveDecision.Off)
        assertTrue(s.report().contains("нет файла"))
    }
}
