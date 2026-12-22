package com.uroboros.search

import com.uroboros.search.DeferredProgress.Order
import com.uroboros.search.DeferredProgress.Queue
import com.uroboros.search.DeferredProgress.Stage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DeferredProgressTest {
    private val id = "deferred:00000000-0000-4000-8000-000000000001"
    private val other = id.dropLast(1) + "2"
    private val order = Order(id, 100)
    private val queued = Queue(listOf(order), setOf(id))
    private val cleared = Queue(emptyList(), emptySet())
    private val entry = SearchEntry("row", id, "личная тема", SearchChannel.APP, 100, SearchStatus.EMPTY)

    private fun stage(queue: Queue?, vararg entries: SearchEntry, now: Long = 100) =
        DeferredProgress.inspect(queue, SearchView(entries.toList()), now)?.stage

    @Test fun noDeadlineIsInferredFromMinimumLatency() {
        assertEquals(Stage.WAITING_TIME, stage(queued, now = 99))
        assertEquals(Stage.WAITING_ANDROID, stage(queued))
        assertEquals(Stage.WAITING_ANDROID, stage(queued, now = Long.MAX_VALUE))
    }

    @Test fun aMissingJobShowsBeforeItsTimeEvenWithOtherSuccessesAndScheduledJobs() {
        val queue = Queue(listOf(Order(other, 50), order), setOf(other))
        for (orders in listOf(queue.orders, queue.orders.reversed())) {
            assertEquals(Stage.MISSING_JOB, stage(queue.copy(orders = orders), entry.copy(requestId = other), now = 70))
        }
        assertEquals(Stage.MISSING_JOB, stage(queue, now = 70))
    }

    @Test fun missingReadingsAreNotFailuresOrSuccesses() {
        assertEquals(Stage.UNKNOWN, stage(null, entry))
        assertEquals(Stage.UNKNOWN, stage(queued.copy(scheduled = null)))
        assertEquals(Stage.UNKNOWN, stage(queued.copy(orders = listOf(order, order))))
        assertEquals(Stage.UNKNOWN, stage(queued, entry, entry.copy(id = "another")))
        assertEquals(Stage.UNKNOWN, DeferredProgress.inspect(queued, SearchView(storageError = true), 100)?.stage)
    }

    @Test fun unrelatedHistoryNeverClosesOrExposesAnOrder() {
        for (foreign in listOf(entry.copy(channel = SearchChannel.TELEGRAM), entry.copy(refresh = true),
            entry.copy(requestId = "deferred:1:2:3"), entry.copy(requestId = "task:0:1"),
            entry.copy(requestId = id.substringAfter(':')))) {
            assertNull(stage(cleared, foreign))
            assertEquals(Stage.WAITING_ANDROID, stage(queued, foreign))
        }
        assertNull(stage(cleared))
        assertNull(stage(Queue(emptyList(), setOf(id))))
        val line = DeferredProgress.inspect(cleared, SearchView(listOf(entry)), 100)!!.line
        assertFalse(line.contains(entry.query))
        assertFalse(line.contains(id))
        assertTrue(line.contains(SearchStatus.EMPTY.label))
    }

    @Test fun completionSurvivesSchedulerCleanupAndAbsenceOfOldTimingData() {
        for (queue in listOf(queued, queued.copy(scheduled = emptySet()), cleared)) {
            assertEquals(Stage.RUNNING, stage(queue, entry.copy(status = SearchStatus.SEARCHING)))
            assertEquals(Stage.RECORDED, stage(queue, entry))
            for (status in listOf(SearchStatus.STOPPED, SearchStatus.DENIED, SearchStatus.TIMED_OUT)) {
                assertEquals(Stage.STOPPED, stage(queue, entry.copy(status = status)))
            }
        }
        assertEquals(Stage.EARLY, stage(queued, entry.copy(at = 99)))
        assertEquals(Stage.RECORDED, stage(cleared, entry.copy(at = 99)))
    }

    @Test fun normalProgressIsSilentInTheMeter() {
        for (status in listOf(SearchStatus.FOUND, SearchStatus.EMPTY, SearchStatus.SEARCHING)) {
            val view = SearchView(listOf(entry.copy(status = status)))
            assertNull(DeferredProgress.inspect(queued, view, 110)!!.attention)
        }
        assertNull(DeferredProgress.inspect(queued, SearchView(), 110)!!.attention)
        val missing = DeferredProgress.inspect(queued.copy(scheduled = emptySet()), SearchView(), 80)!!
        assertNotNull(missing.attention)
    }

    @Test fun actualSearchAndReopeningKeepFirstDeviationEvenAfterSuccess() = runBlocking {
        var encoded = "[]"
        val history = JsonSearchHistory({ encoded }) { encoded = it; true }
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        var calls = 0
        fun engine() = WebSearch(history, MutableStateFlow(false), { false }, { true }, { true },
            SearchProvider {
                calls++
                started.complete(Unit)
                finish.await()
                SearchPage(listOf(SearchHit("Источник", "https://example.com/", "Текст")))
            }, now = { 99L })
        val search = engine()
        val work = async { search.search(entry.query, SearchChannel.APP, id, resume = true, notBefore = 100) }
        started.await()
        val active = search.snapshot()
        finish.complete(Unit)
        assertTrue(work.await().historySaved)
        assertEquals(SearchStatus.SEARCHING, active.entries.single().status)
        assertEquals(Stage.EARLY, DeferredProgress.inspect(queued, active, 99)?.stage)
        val reopened = engine()
        val final = reopened.snapshot()
        assertEquals(SearchStatus.FOUND, final.entries.single().status)
        assertEquals(100L, final.entries.single().notBefore)
        assertEquals(Stage.EARLY, DeferredProgress.inspect(cleared, final, 101)?.stage)
        assertTrue(reopened.search(entry.query, SearchChannel.APP, id, resume = true).historySaved)
        assertEquals(1, calls)
    }
}
