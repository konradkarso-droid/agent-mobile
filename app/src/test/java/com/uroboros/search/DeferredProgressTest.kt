package com.uroboros.search

import com.uroboros.llm.ConversationJournal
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

    private val request = DeferredSearch(id, entry.query, order.runAt, SearchChannel.APP)
    private val hit = SearchHit("Источник", "https://example.com/", "Выдержка")
    private val found = entry.copy(status = SearchStatus.FOUND, count = 1, notBefore = order.runAt,
        result = SearchResult(listOf(hit), null, null))

    private fun local(history: SearchHistory, blocked: Boolean = false) =
        WebSearch(history, MutableStateFlow(false), { blocked }, { true }, { error("Запрос доступа") },
            SearchProvider { error("Повторный поиск") }, now = { 200L })

    @Test fun placementAndOutcomeAreSeparateAndOnlyTheAppSeesTheReceipt() {
        val ready = Queue(listOf(order.copy(ready = true)), null)
        val placed = found.copy(inChatAt = 200L)
        assertEquals(Stage.READY, stage(ready))
        assertEquals(Stage.READY, stage(ready, found))
        assertEquals(Stage.IN_CHAT, stage(ready, placed))
        assertEquals(Stage.IN_CHAT, stage(cleared, placed))
        assertEquals(Stage.UNKNOWN, stage(ready, placed.copy(notBefore = 99L)))
        assertEquals(Stage.UNKNOWN, stage(ready, found.copy(status = SearchStatus.SEARCHING)))
        assertEquals(Stage.READY, stage(queued.copy(scheduled = emptySet()), found))
        assertEquals(Stage.UNKNOWN, stage(queued.copy(scheduled = emptySet()), found.copy(result = null)))
        assertEquals(Stage.RECORDED, stage(cleared, found))
        val failed = placed.copy(status = SearchStatus.TIMED_OUT, result = null)
        assertEquals(Stage.STOPPED, stage(cleared, failed))
        val line = DeferredProgress.inspect(cleared, SearchView(listOf(failed)), 200)!!.attention!!
        assertTrue(line.contains(SearchStatus.TIMED_OUT.label))
        assertTrue(line.contains("добавлено в ленту"))
        assertFalse(SearchView(listOf(placed)).historyText().contains("добавлено в ленту"))
        assertTrue(SearchView(listOf(placed)).historyText(showAppDelivery = true).contains("добавлено в ленту"))
        for (row in listOf(placed.copy(channel = SearchChannel.TELEGRAM), placed.copy(refresh = true),
            placed.copy(requestId = "обычный"), placed.copy(status = SearchStatus.SEARCHING))) {
            assertNull(DeferredProgress.inChat(row))
        }
    }

    @Test fun onlyDueUniqueAppOrdersCanLeaveTheQueue() {
        val telegram = DeferredSearchTelegram(1, 2, 3, "согласие")
        for (jobs in listOf(null, setOf(id), emptySet())) {
            for (ready in listOf(true, false)) {
                val row = request.copy(reply = if (ready) "готово" else null)
                fun pending(vararg rows: DeferredSearch, now: Long = 100L) =
                    DeferredProgress.pendingApp(rows.toList(), jobs, now)
                assertEquals(ready || jobs == emptySet<String>(), pending(row).isNotEmpty())
                assertTrue(pending(row, now = 99).isEmpty())
                assertTrue(pending(row, row.copy(query = "другая")).isEmpty())
                assertTrue(pending(row.copy(channel = SearchChannel.TELEGRAM)).isEmpty())
                assertTrue(pending(row.copy(telegram = telegram)).isEmpty())
                assertTrue(pending(row.copy(id = "обычный")).isEmpty())
            }
        }
    }

    @Test fun recoverTheExactAnswerAfterLosingTheJobAndFinishCleanupAfterRestart() = runBlocking {
        var encoded = "[]"
        val history = JsonSearchHistory({ encoded }) { encoded = it; true }
        var calls = 0
        val engine = WebSearch(history, MutableStateFlow(false), { false }, { true }, { true },
            SearchProvider { calls++; SearchPage(listOf(hit)) }, now = { 110L })
        val result = engine.search(entry.query, SearchChannel.APP, id, resume = true, notBefore = 100)
        val journal = ConversationJournal()
        val reopened = local(history)
        assertFalse(reopened.placeInApp(request) { false })
        assertNull(history.read().single().inChatAt)
        assertTrue(reopened.placeInApp(request) {
            assertEquals(result.chatText, it)
            journal.showDeferredSearch(id, request.query, it)
        })
        assertEquals(200L, history.read().single().inChatAt)
        assertTrue(local(history).placeInApp(request) { error("Повторная выдача") })
        assertTrue(local(history).placeInApp(request.copy(reply = result.chatText)) { error("Повторная выдача") })
        assertEquals(1, calls)
        assertEquals(1, journal.screenTurns.value.size)
        assertTrue(journal.history().isEmpty())
    }

    @Test fun incompleteOrConflictingEvidenceCannotSupplyAReply() = runBlocking {
        var encoded = "[]"
        val history = JsonSearchHistory({ encoded }) { encoded = it; true }
        for (rows in listOf(emptyList(), listOf(found, found), listOf(found.copy(requestId = other)),
            listOf(found.copy(notBefore = null)), listOf(found.copy(at = 99)), listOf(found.copy(query = "другая")),
            listOf(found.copy(notBefore = 99)), listOf(found.copy(result = null)),
            listOf(found.copy(refresh = true)), listOf(found.copy(status = SearchStatus.STOPPED)),
            listOf(found.copy(channel = SearchChannel.TELEGRAM)))) {
            assertTrue(history.write(rows))
            assertFalse(local(history).placeInApp(request) { error("Недостаточно данных") })
        }
        assertTrue(history.write(listOf(found)))
        val ready = request.copy(reply = "готово")
        assertFalse(local(history, blocked = true).placeInApp(ready) { error("Остановлен") })
        for (row in listOf(ready.copy(query = "другая"), ready.copy(channel = SearchChannel.TELEGRAM),
            ready.copy(telegram = DeferredSearchTelegram(1, 2, 3, "нет")), ready.copy(runAt = 101),
            ready.copy(runAt = 201), ready.copy(id = "не поручение"), ready.copy(reply = " "))) {
            assertFalse(local(history).placeInApp(row) { error("Выдача запрещена") })
        }
        assertNull(history.read().single().inChatAt)
    }

    @Test fun twoCollectorsCompetingForOneAnswerOnlyAppendOnce() = runBlocking {
        var encoded = "[]"
        val history = JsonSearchHistory({ encoded }) { encoded = it; true }
        assertTrue(history.write(listOf(found)))
        val engine = local(history)
        val entered = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val first = async {
            engine.placeInApp(request) {
                entered.complete(Unit)
                resume.await()
                true
            }
        }
        entered.await()
        val second = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            engine.placeInApp(request) { error("Второй показ") }
        }
        resume.complete(Unit)
        assertTrue(first.await())
        assertTrue(second.await())
        assertEquals(200L, history.read().single().inChatAt)
    }

    @Test fun evictedRowNeedsItsOwnReadyTextAndIsNeverRecreated() = runBlocking {
        val history = JsonSearchHistory({ "[]" }) { error("Не возвращаем запись в историю") }
        val engine = local(history)
        assertFalse(engine.placeInApp(request) { error("Нет ответа") })
        assertTrue(engine.placeInApp(request.copy(reply = "сохранённый ответ")) { it == "сохранённый ответ" })
        assertTrue(engine.snapshot().entries.isEmpty())
        val broken = JsonSearchHistory({ "{" }) { error("Не затираем повреждённую историю") }
        assertFalse(local(broken).placeInApp(request.copy(reply = "ответ")) { error("Неизвестна выдача") })
    }

    @Test fun retryAfterWriteFailureKeepsOneRowAndDoesNotDisplaceANewerSearch() = runBlocking {
        var encoded = "[]"
        var writable = true
        val history = JsonSearchHistory({ encoded }) { if (writable) encoded = it; writable }
        val newer = found.copy(id = "другая", requestId = other, at = 150L)
        assertTrue(history.write(listOf(newer, found.copy(result = null))))
        val ready = request.copy(reply = "первая выдача")
        val journal = ConversationJournal()
        val engine = local(history)
        suspend fun place() = engine.placeInApp(ready) { journal.showDeferredSearch(id, request.query, it) }
        writable = false
        assertFalse(place())
        assertNull(history.read().last().inChatAt)
        writable = true
        assertTrue(place())
        assertEquals(1, journal.screenTurns.value.size)
        assertFalse(journal.showDeferredSearch(id, request.query, "чужой текст"))
        assertEquals(newer, history.read().first())
        assertEquals(200L, history.read().last().inChatAt)
        assertTrue(journal.showDeferredSearch(other, request.query, "первая выдача"))
        assertEquals(2, journal.screenTurns.value.size)
        assertTrue(journal.history().isEmpty())
    }

    @Test fun reserveUsesOnlyTheMatchingEmptySlotAndKeepsTheServiceInCharge() {
        val target = DeferredSearchTelegram(1, 2, 3, "согласие")
        val telegram = DeferredSearch(target.requestId, request.query, 100, SearchChannel.TELEGRAM, target)
        val rows = listOf(telegram, request, request.copy(id = other))
        val reserved = request.copy(reservedReply = "ответ")
        val next = DeferredProgress.reserve(rows, found, "ответ")!!
        assertEquals(listOf(telegram, reserved, rows.last()), DeferredQueueJson.decode(DeferredQueueJson.encode(next)))
        assertNull(DeferredProgress.reserve(next, found, "иной текст"))
        assertTrue(DeferredProgress.pendingApp(next, null, 200).isEmpty())
        assertTrue(DeferredProgress.pendingApp(next, setOf(id, other), 200).isEmpty())
        assertEquals(listOf(reserved), DeferredProgress.pendingApp(next, setOf(other), 200))
        val held = queued.copy(orders = listOf(order.copy(reserved = true)))
        assertEquals(Stage.RESERVED, stage(held, found.copy(result = null)))
        assertEquals(Stage.UNKNOWN, stage(held.copy(scheduled = null)))
        assertEquals(Stage.READY, stage(held.copy(scheduled = emptySet())))
        assertEquals(Stage.IN_CHAT, stage(held, found.copy(inChatAt = 180L)))
        for (candidates in listOf(rows + request, rows.drop(2), listOf(telegram.copy(id = id)),
            listOf(request.copy(query = "другая")), listOf(request.copy(runAt = 99L)),
            listOf(request.copy(telegram = target)), listOf(request.copy(reply = "готово")))) {
            assertNull(DeferredProgress.reserve(candidates, found, "ответ"))
        }
        for (old in listOf(found.copy(refresh = true), found.copy(channel = SearchChannel.TELEGRAM),
            found.copy(at = 99L), found.copy(notBefore = null), found.copy(inChatAt = 101L),
            found.copy(result = null), found.copy(status = SearchStatus.STOPPED))) {
            assertNull(DeferredProgress.reserve(rows, old, "ответ"))
        }
    }

    @Test fun failedTransferDoesNotDestroyTheOnlyCopyOrStartTheNextLookup() = runBlocking {
        var encoded = "[]"
        val history = JsonSearchHistory({ encoded }) { encoded = it; true }
        assertTrue(history.write(listOf(found)))
        var writable = false
        var calls = 0
        var saved: DeferredSearch? = null
        val engine = WebSearch(history, MutableStateFlow(false), { false }, { true }, { true },
            SearchProvider { calls++; SearchPage(listOf(hit)) }, now = { 200L },
            reserveBeforeDrop = { old, text ->
                if (writable) saved = DeferredProgress.reserve(listOf(request), old, text)!!.single()
                writable
            })
        val failed = engine.search("новый", SearchChannel.APP)
        assertFalse(failed.historySaved)
        assertEquals(0, calls)
        assertEquals(found, history.read().single())
        writable = true
        assertTrue(engine.search("новый", SearchChannel.APP).historySaved)
        assertEquals(1, calls)
        assertNull(history.read().last().result)
        assertTrue(local(history).placeInApp(saved!!) { it.contains(hit.url) })
    }

    @Test fun refreshReservesOnlyOnActualEvictionAndNeverGrowsHistory() = runBlocking {
        var encoded = "[]"
        val history = JsonSearchHistory({ encoded }) { encoded = it; true }
        assertTrue(history.write(listOf(found)))
        var slots = listOf(request)
        var transfers = 0
        val engine = WebSearch(history, MutableStateFlow(false), { false }, { true }, { true },
            SearchProvider { SearchPage(emptyList()) }, now = { 200L },
            reserveBeforeDrop = { old, text ->
                transfers++
                slots = DeferredProgress.reserve(slots, old, text)!!
                true
            })
        repeat(24) {
            assertEquals(0, transfers)
            engine.search("обновить", SearchChannel.APP, refresh = true)
        }
        assertEquals(1, transfers)
        assertEquals(24, history.read().size)
        assertTrue(history.read().all { it.refresh })
        assertTrue(local(history).placeInApp(slots.single()) { it.contains(hit.url) })
        assertTrue(history.read().all { it.refresh })
    }

    // Три одинаковые фразы, разные номера и источники. В каждом из восьми
    // вариантов служба успела записать лишь выбранное подмножество ответов.
    @Test fun threeSearchesAcrossRestartsWithAndWithoutReservation() = runBlocking {
        for (protect in listOf(false, true)) {
            var delivered = 0
            var waiting = 0
            var lost = 0
            var calls = 0
            for (mask in 0..7) for (reverse in listOf(false, true))
                for (fail in listOf(false, true)) for (jobs in 0..2) {
                    var encoded = "[]"
                    var writable = true
                    val history = JsonSearchHistory({ encoded }) { if (writable) encoded = it; writable }
                    val ledger = ConversationJournal()
                    val expected = mutableMapOf<String, String>()
                    var queue = "[]"
                    fun rows() = DeferredQueueJson.decode(queue)
                    for (n in 0..2) {
                        val row = request.copy(id = id.dropLast(1) + n, runAt = request.runAt + n)
                        queue = DeferredQueueJson.encode(rows() + row)
                        val engine = WebSearch(history, MutableStateFlow(false), { false }, { true }, { true },
                            SearchProvider { calls++; SearchPage(listOf(hit.copy(url = hit.url + n))) },
                            now = { 110L + n }, reserveBeforeDrop = if (!protect) null else { old, text ->
                                DeferredProgress.reserve(rows(), old, text)?.let { queue = DeferredQueueJson.encode(it) }
                                true
                            })
                        val result = engine.search(row.query, row.channel, row.id, resume = true, notBefore = row.runAt)
                        assertEquals(SearchStatus.FOUND, result.status)
                        expected[row.id] = result.chatText
                        if (mask and (1 shl n) != 0) queue = DeferredQueueJson.encode(rows().map {
                            if (it.id == row.id) it.copy(reply = result.chatText) else it
                        })
                    }
                    val orders = if (reverse) rows().reversed() else rows()
                    val active = when (jobs) {
                        0 -> emptySet()
                        1 -> expected.keys
                        else -> null
                    }
                    // Даже после успеха оставляем очередь, как при сбое очистки.
                    repeat(3) { round ->
                        writable = !fail || round > 0
                        val reopened = local(history)
                        for (row in DeferredProgress.pendingApp(orders, active, 200)) {
                            reopened.placeInApp(row) {
                                assertEquals(expected[row.id], it)
                                ledger.showDeferredSearch(row.id, row.query, it)
                            }
                        }
                    }
                    val done = ledger.screenTurns.value.filterIsInstance<ConversationJournal.DocumentReply>()
                    assertTrue(ledger.history().isEmpty())
                    assertEquals(done.size, done.distinctBy { it.deferredId }.size)
                    assertEquals(done.map { it.deferredId }.toSet(),
                        history.read().filter { it.inChatAt != null }.map { it.requestId }.toSet())
                    for (row in orders) {
                        val present = done.any { it.deferredId == row.id && it.answer == expected[row.id] }
                        when {
                            row.reply == null && jobs != 0 -> { assertFalse(present); waiting++ }
                            !protect && row.reply == null && row.runAt < 102 -> { assertFalse(present); lost++ }
                            else -> { assertTrue(present); delivered++ }
                        }
                    }
                }
            assertEquals(288, calls)
            assertEquals(96, waiting)
            assertEquals(if (protect) 192 else 160, delivered)
            assertEquals(if (protect) 0 else 32, lost)
        }
    }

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
