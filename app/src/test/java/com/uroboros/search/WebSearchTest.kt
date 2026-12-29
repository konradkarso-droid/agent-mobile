package com.uroboros.search

import com.uroboros.memory.ActionGate
import com.uroboros.memory.ActionType
import com.uroboros.memory.GateResult
import java.time.ZonedDateTime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebSearchTest {
    private class Store : SearchHistory {
        var json = "[]"
        var writable = true
        private val history = JsonSearchHistory({ json }) { encoded ->
            writable.also { if (it) json = encoded }
        }
        var rows: List<SearchEntry>
            get() = read()
            set(value) { check(write(value)) }

        override fun read() = history.read()
        override fun write(entries: List<SearchEntry>) = history.write(entries)
    }

    private val stopped = MutableStateFlow(false)

    private fun engine(
        store: Store = Store(),
        allowed: Boolean = true,
        provider: SearchProvider,
    ) = WebSearch(store, stopped, { stopped.value }, { true }, { allowed }, provider)

    private val sample = SearchHit("Статья", "https://example.com/article", "Метка внешнего текста")

    @Test
    fun reopeningRestoresTheSameReplyAndKeepsHistoryListShort() = runBlocking {
        val store = Store()
        val engine = engine(store) { SearchPage(listOf(sample)) }
        val reply = engine.search("пример", SearchChannel.TELEGRAM, "bot:chat:msg")
        assertTrue(reply.text.contains(sample.description))
        val shared = engine.snapshot()
        assertEquals(SearchChannel.TELEGRAM, shared.entries.single().channel)
        assertEquals(reply.text, shared.latestText())
        assertTrue(shared.historyText().contains("пример"))
        assertFalse(shared.historyText().contains(sample.description))
        assertFalse(shared.historyText().contains(sample.url))
        val reopened = engine(store) { error("Просмотр истории не вызывает сеть") }.snapshot()
        assertEquals(shared.entries, reopened.entries)
        assertEquals(reply, reopened.latestReply())
    }

    @Test
    fun aDeferredJobCanRecoverItsResultWithoutRepeatingTheSearch() = runBlocking {
        val id = "deferred:1:2:3"
        val store = Store()
        val reply = engine(store) { SearchPage(listOf(sample)) }
            .search("пример", SearchChannel.TELEGRAM, id, resume = true)
        val restarted = engine(store) { error("Сохранённый поиск не выполняется снова") }
        assertEquals(reply, restarted.search("пример", SearchChannel.TELEGRAM, id, resume = true))
        assertEquals(1, restarted.snapshot().entries.size)
        assertTrue(restarted.search("пример", SearchChannel.TELEGRAM, id).duplicate)
    }

    @Test
    fun historyShowsSearchesFromBothChannels() = runBlocking {
        val engine = engine { SearchPage(listOf(sample)) }
        engine.search("из Telegram", SearchChannel.TELEGRAM)
        engine.search("первый из приложения", SearchChannel.APP)
        engine.search("последний из приложения", SearchChannel.APP)
        val text = engine.snapshot().historyText()
        assertTrue(text.contains("из Telegram"))
        assertTrue(text.contains("последний из приложения"))
        assertFalse(text.contains(sample.description))
    }

    @Test
    fun refreshDoesNotReplaceTheStoredAnswer() = runBlocking {
        val store = Store()
        val engine = engine(store) { SearchPage(listOf(sample), answer = "Проверенный ответ [1]") }
        val reply = engine.search("пример", SearchChannel.TELEGRAM)
        assertTrue(reply.text.contains("Проверенный ответ [1]"))
        assertTrue(reply.text.contains(sample.url))
        engine.search("Обновить источники", SearchChannel.TELEGRAM, refresh = true) {
            SearchPage(emptyList(), status = SearchStatus.UPDATED, detail = "Обновление завершено")
        }
        val view = engine.snapshot()
        assertEquals(reply, view.latestReply())
        assertTrue(reply.chatText.startsWith("Проверенный ответ [1]"))
        assertEquals("Проверенный ответ [1]", reply.screenLead)
        assertTrue(reply.chatText.contains(sample.url))
        assertEquals(listOf(sample.url), reply.sourceUrls)
        assertFalse(view.historyText().contains("Обновить источники"))
        assertFalse(view.historyText().contains("Проверенный ответ"))
        assertEquals(reply, engine(store) { error("Просмотр результата не запускает поиск") }.snapshot().latestReply())
    }

    @Test
    fun anotherSearchReplacesOnlyTheStoredReplyOfThePreviousSearch() = runBlocking {
        val store = Store()
        val search = engine(store) { query -> SearchPage(listOf(sample), answer = "Выдача $query [1]") }
        search.search("первый", SearchChannel.APP)
        val reply = search.search("второй", SearchChannel.TELEGRAM)
        val reopened = engine(store) { error("Повторный поиск не нужен") }.snapshot()
        assertEquals(reply, reopened.latestReply())
        assertEquals(listOf("второй", "первый"), reopened.entries.map { it.query })
        assertNull(reopened.entries.last().result)
        assertFalse(store.json.contains("Выдача первый"))
    }

    @Test
    fun oldHistoryWithoutAReplyStillOpens() = runBlocking {
        val store = Store().apply {
            json = """[{"id":"id","request":"msg","query":"тепло","channel":"APP","at":0,"status":"FOUND","count":1}]"""
        }
        val reopened = engine(store) { error("Старые запросы не выполняются заново") }.snapshot()
        assertFalse(reopened.storageError)
        assertEquals("тепло", reopened.entries.single().query)
        assertTrue(reopened.latestText().contains("Выдержки больше недоступны"))
        assertTrue(reopened.latestReply().sourceUrls.isEmpty())
    }

    @Test
    fun resumeAfterRestartMarksAnInterruptedRequestWithoutRetrying() = runBlocking {
        val store = Store().apply {
            rows = listOf(SearchEntry("id", "message-id", "тепло", SearchChannel.TELEGRAM, 0, SearchStatus.SEARCHING))
        }
        val engine = engine(store) { error("Повтор отправил бы ещё один запрос") }
        assertEquals(SearchStatus.STOPPED, engine.snapshot().entries.single().status)
        assertTrue(engine.search("тепло", SearchChannel.TELEGRAM, "message-id").duplicate)
    }

    @Test
    fun refusesCallsWithoutPermissionOrWritableHistory() = runBlocking {
        var called = false
        val provider = SearchProvider {
            called = true
            SearchPage(emptyList())
        }
        val denied = engine(allowed = false, provider = provider)
        denied.search("проверка", SearchChannel.APP)
        assertEquals(SearchStatus.DENIED, denied.snapshot().entries.single().status)

        val changedOwner = engine(provider = provider)
        changedOwner.search("проверка", SearchChannel.TELEGRAM, stillAllowed = { false })
        assertEquals(SearchStatus.DENIED, changedOwner.snapshot().entries.single().status)

        val broken = engine(Store().apply { writable = false }, provider = provider)
        assertEquals(SearchStatus.STORAGE_ERROR.label, broken.search("проверка", SearchChannel.APP).text)
        assertFalse(called)
    }

    @Test
    fun bothChannelsSeeRunningStatusAndStopCancelsProvider() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val closed = CompletableDeferred<Unit>()
        val store = Store()
        val engine = engine(store) {
            started.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                closed.complete(Unit)
            }
        }
        val running = async { engine.search("первый", SearchChannel.APP) }
        started.await()
        assertEquals(SearchStatus.SEARCHING, engine.snapshot().entries.single().status)
        assertEquals(SearchStatus.BUSY.label, engine.search("второй", SearchChannel.TELEGRAM).text)
        stopped.value = true
        running.await()
        closed.await()
        assertEquals(SearchStatus.STOPPED, engine.snapshot().entries.single().status)
        assertEquals(SearchStatus.STOPPED, store.rows.single().status)
    }

    @Test
    fun emptyPageAndMissingUsableSnippetsHaveDifferentStates() = runBlocking {
        val empty = engine { SearchPage(emptyList()) }
        val missing = engine { SearchPage(emptyList(), reportedHits = true) }
        empty.search("нет совпадений", SearchChannel.APP)
        missing.search("выдержки пусты", SearchChannel.TELEGRAM)
        assertEquals(SearchStatus.EMPTY, empty.snapshot().entries.single().status)
        assertEquals(SearchStatus.INSUFFICIENT, missing.snapshot().entries.single().status)
    }

    @Test
    fun sourceUrlsAreDisplayOnlyAndRejectNonHttpsOrUserInfo() {
        assertNull(SearchHit.from("Документ", "file:///storage/emulated/0/data.pdf", "Текст"))
        assertNull(SearchHit.from("Документ", "https://name@example.com/private", "Текст"))
        val hit = SearchHit.from("A\u202eb", "https://example.com/", "строка\nтекста")!!
        assertEquals("Ab", hit.title)
        assertEquals("строка текста", hit.description)
    }

    @Test
    fun directOwnerWordsUseTheSameCommandsAsTheExplicitEntryPoints() {
        assertEquals(
            SearchCommand.Find("как отключить превью ссылки?"),
            SearchCommand.fromOwnerWords("Уроборос, пожалуйста, найди в интернете, как отключить превью ссылки?"),
        )
        assertEquals(SearchCommand.Find("инструкция для МГ-42"), SearchCommand.fromOwnerWords("Погугли инструкция для МГ-42"))
        assertEquals(SearchCommand.Find("новости"), SearchCommand.fromOwnerWords("Поищи, пожалуйста, в сети новости"))
        assertEquals(
            SearchCommand.Find("расписание?"),
            SearchCommand.fromOwnerWords("Можешь посмотреть онлайн расписание?"),
        )
        assertEquals(SearchCommand.Last, SearchCommand.fromOwnerWords("Что ты нашёл в интернете?"))
        assertEquals(SearchCommand.Last, SearchCommand.fromOwnerWords("Что нашлось?"))
        assertEquals(SearchCommand.Last, SearchCommand.fromOwnerWords("И что нашел?"))
        assertEquals(SearchCommand.Last, SearchCommand.fromOwnerWords("Пришли ссылки на новости."))
        assertNull(SearchCommand.fromOwnerWords("Что нашёл в памяти?"))
        assertEquals(SearchCommand.Last, SearchCommand.fromOwnerWords("Покажи последний поиск"))
        assertEquals(SearchCommand.History, SearchCommand.fromOwnerWords("Покажи историю веб-поисков"))
        assertEquals(SearchCommand.History, SearchCommand.fromOwnerWords("Покажи историю поиска"))
        assertEquals(SearchCommand.History, SearchCommand.fromOwnerWords("Что искал?"))
        assertEquals(SearchCommand.Find("как работает SQLite"), SearchCommand.fromOwnerWords("Поищи как работает SQLite"))
        assertEquals(SearchCommand.Refresh, SearchCommand.fromOwnerWords("Обнови источники"))
        assertEquals(SearchCommand.Refresh, SearchCommand.parse("/search_refresh@mybot", "MyBot"))
        assertNull(SearchCommand.fromOwnerWords("Поищи в памяти обещание"))
    }

    @Test
    fun requestsToSearchLaterHaveNoImmediateSearchCommand() {
        listOf(
            "Поищи через час",
            "Через час поищи в интернете расписание",
            "Поищи в интернете через час новости",
            "Поищи в интернете новости через час",
            "Поищи, пожалуйста, через два часа",
            "Проверь в интернете сегодня в 19:00 расписание",
            "Погугли новости, вечером",
        ).forEach { assertTrue(it, SearchCommand.fromOwnerWords(it) is SearchCommand.Deferred) }
        assertEquals(
            SearchCommand.Find("какая погода вечером?"),
            SearchCommand.fromOwnerWords("Посмотри в интернете, какая погода вечером?"),
        )
        assertEquals(
            SearchCommand.Find("фильм «Через час»"),
            SearchCommand.fromOwnerWords("Погугли фильм «Через час»"),
        )
        assertNull(SearchCommand.fromOwnerWords("Напомни о встрече вечером"))
        assertNull(SearchCommand.fromOwnerWords("Ты обещал поискать через час"))
    }

    @Test
    fun deferredCommandKeepsOnlyTheTopicAndTheExplicitTime() {
        assertEquals(
            SearchCommand.Deferred("расписание", "Через час"),
            SearchCommand.fromOwnerWords("Агент, Через час поищи в интернете расписание"),
        )
        assertEquals(
            SearchCommand.Deferred("новости за вчера", "через полчаса"),
            SearchCommand.fromOwnerWords("Погугли новости за вчера, через полчаса"),
        )
        assertEquals(
            SearchCommand.Deferred("погода в 16:00", "сегодня в 19:00"),
            SearchCommand.fromOwnerWords("Проверь в интернете сегодня в 19:00 погода в 16:00"),
        )
        assertEquals(SearchCommand.Deferred("", "через час"), SearchCommand.fromOwnerWords("Поищи через час"))
        assertEquals(
            SearchCommand.Deferred("", "через час"),
            SearchCommand.fromOwnerWords("Поищи через час в памяти обещание"),
        )
    }

    @Test
    fun deferredTimeMustBeAnExplicitValidTimeInTheFuture() {
        val now = ZonedDateTime.parse("2026-11-26T15:15:00+08:00")
        fun millis(value: ZonedDateTime) = value.toInstant().toEpochMilli()
        assertEquals(millis(now.plusHours(1)), DeferredSearchParser.runAt("через час", now))
        assertEquals(millis(now.plusMinutes(30)), DeferredSearchParser.runAt("через полчаса", now))
        assertEquals(millis(now.plusHours(2)), DeferredSearchParser.runAt("через два часа", now))
        assertEquals(millis(now.plusDays(1).withHour(10)), DeferredSearchParser.runAt("завтра в 10:15", now))
        assertEquals(millis(now.withHour(19).withMinute(0)), DeferredSearchParser.runAt("сегодня в 19:00", now))
        listOf("позже", "вечером", "через 0 минут", "сегодня в 08:00", "в 25:00", "в 19:70").forEach {
            assertNull(it, DeferredSearchParser.runAt(it, now))
        }
    }

    @Test
    fun quotesPromisesAndOrdinaryConversationDoNotRequestNetworkAccess() {
        listOf(
            "Ты обещал поискать в интернете новости!",
            "Я сам погуглю новости.",
            "«Поищи в интернете новости»",
            "Он написал: погугли новости",
            "Не ищи в интернете новости",
            "Найди запись в памяти",
            "Как искать в интернете?",
            "Поищи в интернете: :",
        ).forEach { assertNull(it, SearchCommand.fromOwnerWords(it)) }
        assertFalse(SearchCommand.isOwnerDirect(true, "1", "1", false, false, false, false, quoted = true))
    }

    @Test
    fun commandAndHistoryAreForTheOwnerInDirectChat() {
        assertEquals(SearchCommand.Find("размер APK"), SearchCommand.parse("/search@mybot размер APK", "MyBot"))
        assertEquals(SearchCommand.History, SearchCommand.parse("/search_history", "MyBot"))
        assertEquals(SearchCommand.Last, SearchCommand.parse("/search_last", "MyBot"))
        assertNull(SearchCommand.parse("/search@other размер APK", "MyBot"))
        assertTrue(SearchCommand.isOwnerDirect(true, "1", "1", false, false, false, false))
        assertFalse(SearchCommand.isOwnerDirect(false, "1", "1", false, false, false, false))
        assertFalse(SearchCommand.isOwnerDirect(true, "1", "2", false, false, false, false))
        assertFalse(SearchCommand.isOwnerDirect(true, "1", "1", false, true, false, false))
        assertFalse(SearchCommand.isOwnerDirect(true, "1", "1", false, false, true, false))
    }
    @Test
    fun backgroundRefreshSharesTheSearchLockAndStopsWithoutWritingHistory() = runBlocking {
        val store = Store()
        val engine = engine(store) { SearchPage(emptyList()) }
        val started = CompletableDeferred<Unit>()
        val stoppedRequest = CompletableDeferred<Unit>()
        val background = async {
            engine.background {
                started.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    stoppedRequest.complete(Unit)
                }
            }
        }
        started.await()
        assertEquals(SearchStatus.BUSY.label, engine.search("запрос", SearchChannel.APP).text)
        stopped.value = true
        assertEquals(SearchStatus.STOPPED, background.await().status)
        stoppedRequest.await()
        assertTrue(store.rows.isEmpty())
        stopped.value = false
        assertEquals(SearchStatus.UPDATED, engine.background {
            SearchPage(emptyList(), status = SearchStatus.UPDATED)
        }.status)
        assertTrue(engine.snapshot().entries.isEmpty())
    }

    @Test
    fun scheduledRefreshRequiresItsOwnStandingConsent() {
        val now = 1_000L
        val request = scheduledRefreshRequest()
        val grant = grantScheduledRefresh(now)
        assertEquals(GateResult.DENY, ActionGate.evaluate(request, now = now).result)
        assertEquals(GateResult.ALLOW, ActionGate.evaluate(request, now = now, consent = grant).result)
        assertEquals(GateResult.DENY, ActionGate.evaluate(
            request.copy(requestedBy = "web-search/crawl/TELEGRAM"), now = now, consent = grant,
        ).result)
        assertEquals(GateResult.DENY, ActionGate.evaluate(
            request.copy(type = ActionType.SEND_MESSAGE), now = now, consent = grant,
        ).result)
    }

    @Test
    fun automaticRefreshCommandsRequireUnambiguousOwnerWords() {
        assertEquals(SearchCommand.AutoRefresh.Enable,
            SearchCommand.fromOwnerWords("Уроборос, обновляй источники автоматически."))
        assertEquals(SearchCommand.AutoRefresh.Disable,
            SearchCommand.fromOwnerWords("Выключи автообновление источников"))
        assertEquals(SearchCommand.AutoRefresh.Status,
            SearchCommand.fromOwnerWords("Покажи статус автообновления"))
        assertEquals(SearchCommand.AutoRefresh.Status,
            SearchCommand.parse("/search_auto_status@mybot", "mybot"))
        assertEquals(SearchCommand.AutoRefresh.Disable,
            SearchCommand.parse("/search_auto_off", "mybot"))
        assertNull(SearchCommand.parse("/search_auto_on@otherbot", "mybot"))
        assertNull(SearchCommand.parse("/search_auto_on любое", "mybot"))
        assertNull(SearchCommand.fromOwnerWords("«Обновляй источники автоматически»"))
        assertNull(SearchCommand.fromOwnerWords("Не включай автообновление источников"))
        assertNull(SearchCommand.fromOwnerWords("Он попросил включить автообновление источников"))
    }


    @Test
    fun automaticRetryExplainsPowerAndPreservesOfflineHits() {
        assertTrue(SearchRetry.powerReason(false, null, false, 30, true, null)!!.contains("питания"))
        assertTrue(SearchRetry.powerReason(true, 19, false, 30, true, null)!!.contains("19%"))
        assertTrue(SearchRetry.powerReason(true, 19, true, 30, false, 42.0)!!.contains("42.0"))
        assertNull(SearchRetry.powerReason(true, 19, true, 30, true, 33.0))
        assertNull(SearchRetry.powerReason(true, 30, false, 30, true, 32.0))
        assertNull(SearchRetry.reason(SearchStatus.FOUND, "жарко", true))
        assertNull(SearchRetry.reason(SearchStatus.DENIED, null, true))
        assertNull(SearchRetry.reason(SearchStatus.EMPTY, null, false))
        assertTrue(SearchRetry.reason(SearchStatus.INDEX_EMPTY, null, true)!!.contains("интернет"))
        assertEquals("жарко", SearchRetry.reason(SearchStatus.STOPPED, "жарко", false))
    }

    @Test
    fun onlyScheduledWorkResumesAfterCoolingWithoutDuplicatingAResult() = runBlocking {
        var calls = 0
        val store = Store()
        val key = "deferred:one"
        stopped.value = true
        val first = engine(store) { error("во время перегрева провайдер не нужен") }
        assertEquals(SearchStatus.STOPPED, first.search("тема", SearchChannel.APP, key).status)
        stopped.value = false
        val second = engine(store) { calls++; SearchPage(listOf(sample)) }
        suspend fun resume(phrase: String, allowed: Boolean = true) = second.search(
            phrase, SearchChannel.APP, key, stillAllowed = { allowed }, resume = true, retryInterrupted = true)
        assertEquals(SearchStatus.STOPPED, resume("тема", false).status)
        assertEquals(SearchStatus.STOPPED, resume("другая").status)
        assertEquals(0, calls)
        repeat(2) { assertEquals(SearchStatus.FOUND, resume("тема").status) }
        assertEquals(1, calls)
        assertEquals(1, store.rows.size)
    }

    @Test
    fun afterAdmissionOnlyPublicOwnerQuestionsContinue() {
        assertEquals("Чем отличаются Kotlin и Java", SearchIntent.afterGap("Чем отличаются Kotlin и Java?"))
        listOf("Какой пароль у Telegram?", "Как работает мой бот в Telegram?", "Почему Android не работает?",
            "Как устроен токен Telegram?", "Что делает Kotlin? Без поиска.", "Как устроен Python без сети?",
            "Он спросил, как работает Android?", "Как устроен Android https://example.org?",
            "Скачай Windows", "Какие у нас настройки Linux?", "Кто был в чате?").forEach {
            assertNull(it, SearchIntent.afterGap(it))
        }
    }

    @Test
    fun publicFactsNeedNoCommandAndLocalConversationStaysLocal() {
        listOf("Когда вышел Python 3.14?", "Поддерживает ли Android 15 Kotlin?",
            "Что изменилось в версии Windows 11?", "When was Kotlin released?").forEach {
            assertTrue(it, SearchCommand.fromOwnerWords(it) is SearchCommand.Find)
        }
        listOf("Поддерживает ли мой телефон Android?", "Поддерживает ли он Python?",
            "Когда вышел Python без интернета?", "Когда я вышел из Telegram?",
            "Он спросил, когда вышел Python?", "Поддерживает ли проект ключ token=123 в Kotlin?",
            "Когда вышел из дома брат?", "Когда вышел Python? А где мой файл?").forEach {
            assertNull(it, SearchCommand.fromOwnerWords(it))
        }
    }
}
