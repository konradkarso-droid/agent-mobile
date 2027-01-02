package com.uroboros.will.tasks

import com.uroboros.documents.ChatDocuments
import com.uroboros.gate.TaskConversation
import com.uroboros.llm.ConversationJournal
import com.uroboros.safety.SafetyZoneSource
import com.uroboros.safety.SafetyZone
import com.uroboros.search.DeferredSearchTelegram
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class ChatTasksTest {
    private val plan = """[{"tool":"memory","goal":"Восстановить выбор"},{"tool":"write","goal":"Сравнить варианты"}]"""
    // Для проверок планировщика нужна просьба, которую нельзя разложить локально.
    private val request = "Проверь прошлый выбор и сравни варианты"
    private val store = object : ChatTasks.Storage {
        val data = ConcurrentHashMap<String, String>()
        override fun keys(): Set<String> = data.keys
        override fun read(key: String) = data[key]
        override fun write(key: String, value: String) { data[key] = value }
    }
    private val guard = object : SafetyZoneSource { override val zone = MutableStateFlow(SafetyZone.COMFORT) }
    private val recalls = AtomicInteger()
    private val sends = AtomicInteger()
    private val progress = java.util.concurrent.CopyOnWriteArrayList<String>()
    private fun tasks(scope: CoroutineScope, judge: suspend (String) -> String? = { "1" }, generate: suspend (String) -> String?) = ChatTasks(
        scope, guard, store, { true }, { true }, { _, _ -> recalls.incrementAndGet(); "Запись о выборе" },
        { _, _ -> error("Сеть закрыта") }, { _, text, _ ->
            if (text.startsWith("План\n")) {
                progress.add(text)
                true
            } else {
                sends.incrementAndGet()
                false
            }
        },
        judge, { _, material -> generate(material) },
    )
    private suspend fun until(test: () -> Boolean) = withTimeout(5000) { while (!test()) delay(5) }
    // commit записывает поручение и публикует его под одним замком.
    // Дожидаемся конца перехода, а статус и номер берём из одной записи.
    private suspend fun ChatTasks.untilApp(status: String, matches: (JSONObject) -> Boolean = { true }) {
        until {
            synchronized(this) {
                val row = store.read("app")?.let(::JSONObject)
                row != null && row.optString("state") == status && matches(row)
            }
        }
    }

    private fun state(key: String = "app") = store.read(key)?.let(::JSONObject)?.optString("state")

    private fun loadDictionary() {
        val name = com.uroboros.memory.nav.LemmaHolder.ASSET
        val file = listOf("src/main/assets", "app/src/main/assets").map { java.io.File(it, name) }.first { it.exists() }
        com.uroboros.memory.nav.LemmaHolder.load { file.inputStream() }
    }

    private fun stored(key: String = "app") = JSONObject(requireNotNull(store.read(key)))
    private fun stopped() = tasks(CoroutineScope(Job().apply { cancel() })) { error("Для очереди модель не нужна") }

    @Test fun directPlanKeepsBothActionsButNotUnstatedTools() {
        for (text in listOf("Вспомни прошлый выбор и сравни варианты", "Вспомни наш разговор, затем обобщи доводы",
            "Вспомни условия, сопоставь цены", "Вспомни наш выбор, а затем перескажи решение.")) {
            val steps = requireNotNull(ChatTaskPlan.direct(text)) { text }
            assertEquals(listOf("memory", "write"), (0..1).map { steps.getJSONObject(it).getString("tool") })
            assertNotNull(ChatTaskPlan.validate(steps.toString(), 0))
            assertTrue(ChatTaskPlan.accepts(text))
        }
        for (text in listOf("Если сможешь, вспомни решение и сравни варианты", "Вспомни прошлый выбор и не сравнивай варианты",
            "Вспомни цены и сравни варианты и отправь файл", "Вспомни выбор и сравни варианты завтра",
            "Вспомни выбор и сравни варианты в интернете", "Вспомни цены и сравни файлы", "«Вспомни выбор и сравни цены»",
            "Вспомни выбор и сравни варианты\nУточнение: только май", "Вспомни выбор и сравни цены?",
            "Вспомни прошлый выбор, поищи в интернете Android и сравни варианты")) {
            assertNull(text, ChatTaskPlan.direct(text))
        }
    }

    @Test fun queuePreparesOnlyThePlanAndNoStepIsExecutedEarly() = runBlocking {
        loadDictionary()
        val prepared = stopped()
        val initial = "Вспомни прошлый выбор и сравни варианты"
        prepared.submit(initial, "контекст")
        val response = prepared.submit("А потом составь краткую сводку разговора", "второй")
        assertTrue(response.contains("без модели"))
        val next = stored().getJSONArray("pending").getJSONObject(0)
        assertFalse(next.has("plan"))
        assertEquals(1, next.getJSONArray("prepared").length())
        val plans = AtomicInteger()
        val answers = AtomicInteger()
        val checks = AtomicInteger()
        val worker = tasks(this, { checks.incrementAndGet(); "1" }) {
            if (it.contains("материалы")) { answers.incrementAndGet(); "Готово" }
            else { plans.incrementAndGet(); plan }
        }
        worker.recover()
        worker.untilApp("done") { it.getString("id") == next.getString("id") }
        assertEquals(0, plans.get())
        assertEquals(1, recalls.get())
        assertEquals(2, answers.get())
        assertEquals(2, checks.get())
        assertEquals("queue", stored().getString("planSource"))
    }

    @Test fun validSingleWriteStepNeedsNoSecondPlanningPass() = runBlocking {
        val raw = """{"tool":"write","goal":"Описать решение"}"""
        val calls = AtomicInteger()
        val worker = tasks(this) { material ->
            if (material.contains("материалы")) "Итог" else { calls.incrementAndGet(); raw }
        }
        worker.submit(request, "")
        until { state() == "done" }
        assertEquals("wrapped", stored().getString("planSource"))
        assertEquals(1, calls.get())
        assertNull(ChatTaskPlan.singleStep(raw, 1))
        assertNull(ChatTaskPlan.singleStep("$raw,$raw", 0))
        assertNull(ChatTaskPlan.singleStep(raw.replace("write", "web"), 0))
        assertNull(ChatTaskPlan.singleStep("""{"tool":"write","goal":123}""", 0))
    }

    @Test fun followUpIsNotAnAnswerToPendingClarification() {
        loadDictionary()
        val worker = stopped()
        val follow = listOf("А потом вспомни прошлый выбор и сравни варианты",
            "Когда закончишь, вспомни прошлый выбор и сравни варианты",
            "А потом вспомни прошлый выбор, поищи в интернете Android и сравни варианты",
            "И ещё. Вспомни прошлый выбор и сравни варианты",
            "После этого составь краткую сводку разговора",
            "Потом найди сведения о Kotlin и сравни версии", request)
        val original = "Сравни расходы за май и июнь"
        worker.submit(original, "контекст")
        val current = stored()
        for (ask in listOf(false, true)) {
            current.put("ask", ask).put("state", if (ask) "paused" else "work")
            for (line in follow) {
                store.write("app", current.toString())
                assertTrue(line, worker.accepts(line))
                assertTrue(line, worker.submit(line, "другой контекст").contains("Место 1"))
                val saved = stored()
                assertEquals(original, saved.getString("request"))
                assertEquals(current.getString("state"), saved.getString("state"))
                assertEquals(current.getString("id"), saved.getJSONArray("pending").getJSONObject(0).getString("after"))
            }
            for (line in listOf("Потом решим, стоит ли сравнивать версии", "А потом?", "Потом не сравнивай версии",
                "Когда закончишь, «$request»", "Потом прочитай https://example.org и сравни варианты")) {
                assertFalse(line, worker.accepts(line))
            }
            assertFalse(ChatTaskPlan.canQueue("Найди завтра Kotlin и сравни версии"))
            assertTrue(worker.submit("Потом собери приложение на Android", "").contains("Кузница"))
            assertTrue(worker.submit("Что в очереди?", "").contains("поручения: 1"))
            worker.submit("Поправка, сравни только расходы за июнь", "")
            assertTrue(stored().getString("request").contains("только расходы"))
            assertEquals(1, stored().getJSONArray("pending").length())
        }
    }

    @Test fun queuedWhileRunningHoldsOrderAndResultsUntilShown() = runBlocking {
        loadDictionary()
        val gate = CompletableDeferred<Unit>()
        val plans = java.util.concurrent.CopyOnWriteArrayList<JSONObject>()
        val writes = AtomicInteger()
        val worker = tasks(this) { material ->
            if (material.contains("материалы")) "Итог " + writes.incrementAndGet()
            else {
                plans.add(JSONObject(material))
                gate.await()
                plan
            }
        }
        worker.submit(request, "первый контекст")
        until { plans.size == 1 }
        val root = stored().getString("id")
        val second = "Проверь прошлый выбор и сравни цены"
        val third = "Проверь прошлый выбор и сравни сроки"
        assertTrue(worker.submit("Потом $second", "второй контекст").contains("Место 1"))
        assertTrue(worker.submit("Затем $third", "третий контекст").contains("Место 2"))
        val waiting = stored().getJSONArray("pending")
        val mid = waiting.getJSONObject(0).getString("id")
        assertEquals(mid, waiting.getJSONObject(1).getString("after"))
        assertEquals(1, plans.size)
        assertEquals(0, recalls.get())
        gate.complete(Unit)
        until { worker.appStatus.value?.answer == "Итог 3" && state() == "done" }
        assertEquals(waiting.getJSONObject(1).getString("id"), stored().getString("id"))
        assertEquals(listOf(request, second, third), plans.map { it.getString("поручение") })
        assertEquals(listOf("первый контекст", "второй контекст", "третий контекст"), plans.map { it.getString("контекст") })
        assertEquals(3, recalls.get())
        assertEquals(3, writes.get())
        val unseen = requireNotNull(worker.appStatus.value).unseen
        assertEquals(listOf(root, mid), unseen.map { it.id })
        assertEquals(listOf("Итог 1", "Итог 2"), unseen.map { it.answer })
        worker.shown(setOf(root))
        assertEquals(mid, requireNotNull(worker.appStatus.value).unseen.single().id)
        worker.shown(setOf(root, mid))
        assertFalse(stored().has("unseen"))
        assertFalse(stored().has("pending"))
    }

    @Test fun clearingQueueSurvivesOlderCheckpoint() = runBlocking {
        loadDictionary()
        val gate = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val worker = tasks(this) { material ->
            if (material.contains("материалы")) "Результат"
            else { entered.complete(Unit); gate.await(); plan }
        }
        worker.submit(request, "")
        until { entered.isCompleted }
        repeat(4) { worker.submit("Потом $request $it", "") }
        val full = store.read("app")
        assertTrue(worker.submit("Потом $request", "").contains("заполнена"))
        assertEquals(full, store.read("app"))
        assertTrue(worker.submit("Очисти очередь", "").contains("Снял с очереди: 4"))
        assertEquals("work", state())
        gate.complete(Unit)
        until { state() == "done" }
        assertFalse(stored().has("pending"))
        assertEquals(1, recalls.get())
    }

    @Test fun cancellingParentRemovesDependents() {
        loadDictionary()
        val worker = stopped()
        worker.submit(request, "")
        worker.submit("Потом $request", "")
        assertTrue(worker.submit("Отмени поручение", "").contains("зависимых поручений: 1"))
        worker.recover()
        assertEquals("cancelled", state())
        assertFalse(stored().has("pending"))
    }

    @Test fun recoveryChecksCompletedParentBeforeHandoff() = runBlocking {
        loadDictionary()
        val stopped = stopped()
        stopped.submit(request, "")
        stopped.submit("Затем $request", "второе")
        val saved = stored().put("state", "done").put("plan", JSONArray(plan)).put("results", JSONArray().put("Факт").put("Итог"))
        val next = saved.getJSONArray("pending").getJSONObject(0)
        val resumed = tasks(this) { if (it.contains("материалы")) "Второй итог" else plan }
        next.put("after", "другая задача")
        store.write("app", saved.toString())
        resumed.recover()
        assertEquals(saved.getString("id"), stored().getString("id"))
        next.put("after", saved.getString("id"))
        for (missing in listOf(" ", JSONObject.NULL)) {
            saved.getJSONArray("results").put(0, missing)
            store.write("app", saved.toString())
            resumed.recover()
            assertEquals(saved.getString("id"), stored().getString("id"))
            assertEquals(0, recalls.get())
        }
        saved.getJSONArray("results").put(0, "Факт")
        store.write("app", saved.toString())
        resumed.recover()
        resumed.recover()
        resumed.untilApp("done") { it.getString("id") == next.getString("id") }
        assertEquals(1, recalls.get())
        assertEquals("Итог", requireNotNull(resumed.appStatus.value).unseen.single().answer)
    }

    @Test fun telegramQueuePreservesOwnerGrantAndReplyAddresses() = runBlocking {
        loadDictionary()
        val first = DeferredSearchTelegram(7, -8, 24, "grant", 42, 11)
        val second = first.copy(messageId = 25)
        val key = "tg:7:-8/11"
        val stopped = stopped()
        stopped.submit(request, "", first, 101)
        val follow = "Когда закончишь, $request"
        assertTrue(stopped.managing(follow, second))
        stopped.submit(follow, "", second, 102)
        assertTrue(stopped.ownsTelegramMessage(102))
        val before = store.read(key)
        stopped.submit(follow, "", second, 102)
        for (other in listOf(second.copy(ownerId = 43), second.copy(consentId = "new"))) {
            assertTrue(stopped.submit("Что в очереди?", "", other).contains("изменился доступ"))
            stopped.submit(follow, "", other)
            stopped.submit("Очисти очередь", "", other)
        }
        assertEquals(before, store.read(key))
        val recipients = java.util.concurrent.CopyOnWriteArrayList<DeferredSearchTelegram>()
        val worker = ChatTasks(this, guard, store, { true }, { true },
            { _, _ -> "Факт" }, { _, _ -> error("Сеть") }, { _, _, _ -> true }, { "1" },
            { _, material -> if (material.contains("материалы")) "Готово" else plan },
            deliverResult = { recipient, _, safe -> check(safe()); recipients.add(recipient); true })
        worker.recover()
        until { recipients.size == 2 && state(key) == "done" }
        assertEquals(listOf(first, second), recipients.toList())
        assertEquals(25L, stored(key).getLong("message"))
        assertTrue(worker.ownsTelegramMessage(101))
        assertTrue(worker.submit(request, "", first, 101).contains("уже было принято"))
        assertEquals(25L, stored(key).getLong("message"))
    }

    @Test fun changedGrantCannotTakeTheOldQueueOrItsHistory() {
        loadDictionary()
        val key = "tg:7:8"
        val first = DeferredSearchTelegram(7, 8, 24, "grant")
        val worker = stopped()
        worker.submit(request, "старый контекст", first, 101)
        worker.submit("Потом $request", "ещё один", first.copy(messageId = 25), 102)
        worker.submit(request, "новое", first.copy(messageId = 26, consentId = "other"), 103)
        val clean = stored(key)
        assertEquals("other", clean.getString("grant"))
        assertFalse(clean.has("pending"))
        assertFalse(clean.has("receipts"))
        assertEquals("новое", clean.getString("context"))
        assertEquals(0, clean.getJSONArray("events").length())
    }

    @Test fun restoredQueueWaitsForPowerBeforeStartingTheNextTask() = runBlocking {
        loadDictionary()
        val stopped = stopped()
        stopped.submit(request, "")
        stopped.submit("Потом $request", "второе")
        val ready = java.util.concurrent.atomic.AtomicBoolean(false)
        val worker = ChatTasks(this, guard, store, { ready.get() }, { true },
            { _, _ -> recalls.incrementAndGet(); "Факт" }, { _, _ -> error("Сеть") },
            { _, _, _ -> error("Отправка") }, { "1" },
            { _, material -> if (material.contains("материалы")) "Итог" else plan })
        worker.recover()
        worker.untilApp("paused")
        assertEquals(0, recalls.get())
        assertEquals(1, stored().getJSONArray("pending").length())
        ready.set(true)
        worker.recover()
        worker.untilApp("done") { it.optString("context") == "второе" }
        assertEquals(2, recalls.get())
    }

    @Test fun uncertainDeliveryDoesNotAdvanceEvenAfterRestart() = runBlocking {
        loadDictionary()
        val first = DeferredSearchTelegram(7, 8, 9, "grant")
        val stopped = stopped()
        stopped.submit(request, "", first)
        stopped.submit("Потом $request", "", first.copy(messageId = 10))
        tasks(this) { if (it.contains("материалы")) "Готово" else plan }.recover()
        until { sends.get() == 1 }
        val restored = tasks(this) { error("Повтор") }
        restored.recover()
        assertEquals("sending", state("tg:7:8"))
        assertEquals(1, stored("tg:7:8").getJSONArray("pending").length())
        assertEquals(1, recalls.get())
        assertEquals(1, sends.get())
    }

    @Test fun oldPauseStaysAvailableWithoutOpeningANewTurn() = runBlocking {
        val row = JSONObject().put("id", "old").put("request", request).put("state", "paused")
            .put("why", "Нужен план").put("retry", false).put("results", JSONArray())
            .put("events", JSONArray()).put("context", "")
        store.write("app", row.toString())
        val worker = tasks(this) { error("Ждём решения владельца") }
        val journal = ConversationJournal()
        repeat(2) {
            worker.recover()
            val old = requireNotNull(worker.appStatus.value)
            assertTrue(old.answer.contains("Нужен план"))
            journal.showTask(old.id, old.question, old.answer, updateOnly = old.updateOnly)
            assertTrue(journal.screenTurns.value.isEmpty())
        }
        assertEquals(row.toString(), store.read("app"))
        assertTrue(worker.accepts("Продолжи"))
        journal.showTask("old", request, "Идёт работа")
        val paused = requireNotNull(worker.appStatus.value)
        journal.showTask(paused.id, paused.question, paused.answer, updateOnly = paused.updateOnly)
        assertEquals(paused.answer, (journal.screenTurns.value.single() as ConversationJournal.Web).answer)
    }

    @Test fun temporaryPauseExplainsItselfOnceAndContinuesWithoutPrompt() = runBlocking {
        val tg = DeferredSearchTelegram(7, 8, 12, "grant")
        val notices = java.util.concurrent.CopyOnWriteArrayList<String>()
        val restored = java.util.concurrent.atomic.AtomicBoolean(false)
        val worker = ChatTasks(this, guard, store, { restored.get() }, { true },
            { _, _ -> "Выбор" }, { _, _ -> null },
            { _, text, allowed ->
                if (allowed()) notices.add(text)
                true
            }, { "1" }, { _, _ -> plan }, waitReason = { "заряд 18%" }, mayNotify = { true })
        worker.submit(request, "", tg)
        until { notices.isNotEmpty() }
        assertTrue(notices.single().contains("18%"))
        assertTrue(notices.single().contains("сам вернусь"))
        repeat(3) { worker.recover(); delay(10) }
        assertEquals(1, notices.size)
        restored.set(true)
        until { worker.recover(); notices.any { it.startsWith("План") } }
        assertEquals(1, notices.count { it.contains("18%") })
    }

    @Test fun powerReturnsDuringNotificationAndOnlyOneWakeIsNeeded() = runBlocking {
        val tg = DeferredSearchTelegram(7, 8, 12, "grant")
        val entered = CompletableDeferred<Unit>()
        val leave = CompletableDeferred<Unit>()
        val resumed = CompletableDeferred<Unit>()
        val ready = java.util.concurrent.atomic.AtomicBoolean(false)
        val worker = ChatTasks(this, guard, store, { ready.get() }, { true },
            { _, _ -> null }, { _, _ -> null },
            { _, text, _ ->
                if (text.startsWith("Пауза")) { entered.complete(Unit); leave.await() }
                true
            }, { null }, { _, _ -> resumed.complete(Unit); null },
            waitReason = { "заряд 18%" }, mayNotify = { true })
        worker.submit(request, "", tg)
        try {
            withTimeout(5000) { entered.await() }
            ready.set(true)
            worker.recover()
        } finally { leave.complete(Unit) }
        withTimeout(5000) { resumed.await() }
        Unit
    }

    @Test fun blockedNotificationDoesNotLeakOrRunTheModel() = runBlocking {
        val tg = DeferredSearchTelegram(7, 8, 12, "grant")
        val worker = ChatTasks(this, guard, store, { false }, { false },
            { _, _ -> error("память") }, { _, _ -> error("сеть") },
            { _, _, _ -> error("отправка") }, { error("суд") }, { _, _ -> error("модель") },
            waitReason = { "жду охлаждения" }, mayNotify = { false })
        worker.submit(request, "", tg)
        until { state("tg:7:8") == "paused" }
        assertTrue(JSONObject(store.read("tg:7:8")!!).getBoolean("retry"))
        assertFalse(JSONObject(store.read("tg:7:8")!!).has("notice"))
    }

    @Test fun automaticRetryIsStillVisibleWhileWaitingForTheModel() = runBlocking {
        val row = JSONObject().put("id", "active").put("request", request).put("state", "paused")
            .put("why", "Жду модель").put("retry", true).put("results", JSONArray())
            .put("events", JSONArray()).put("context", "")
        store.write("app", row.toString())
        val worker = ChatTasks(this, guard, store, { true }, { false },
            { _, _ -> error("память") }, { _, _ -> error("поиск") }, { _, _, _ -> error("отправка") },
            { error("суд") }, { _, _ -> error("модель") })
        worker.recover()
        val active = requireNotNull(worker.appStatus.value)
        assertFalse(active.updateOnly)
        assertTrue(active.answer.contains("Жду модель"))
    }

    @Test fun freshPauseRemainsVisibleAcrossRecovery() = runBlocking {
        val worker = tasks(this) { "план не разобран" }
        worker.submit(request, "")
        worker.untilApp("paused")
        worker.recover()
        val fresh = requireNotNull(worker.appStatus.value)
        assertTrue(fresh.answer.contains("Пауза"))
        assertFalse(fresh.updateOnly)
    }

    @Test fun forgeNeedsAnActionAndLocalConsent() = runBlocking {
        val worker = tasks(this) { error("модель") }
        val run = "Собери в Кузнице заказ forge-stage-admission"
        for (text in listOf(run, "Запусти Кузницу", "Выполни заказ forge-stage-admission")) {
            assertTrue(text, ChatTaskPlan.forgeRequest(text))
            assertTrue(worker.accepts(text))
            assertTrue(worker.submit(text, "").contains("подтвердите"))
        }
        for (text in listOf("Кто вызывает ForgeTask.start?", "Проверь постановку заказа forge-stage-admission",
            "Не запускай Кузницу", "Объясни, как запустить Кузницу", "«$run»", "Собери обзор по Kotlin", "Собери информацию о Кузнице")) {
            assertFalse(text, ChatTaskPlan.forgeRequest(text))
        }
        val telegram = DeferredSearchTelegram(1, 2, 3, "grant")
        assertTrue(worker.submit(run, "", telegram).contains("в чате приложения"))
        assertTrue(store.keys().isEmpty())
    }

    @Test fun recoveredForgeRequestPausesBeforeAnyAttemptEvenAfterAmendment() = runBlocking {
        val calls = AtomicInteger()
        val worker = ChatTasks(this, guard, store, { true }, { calls.incrementAndGet(); true },
            { _, _ -> error("память") }, { _, _ -> error("поиск") }, { _, _, _ -> error("отправка") },
            { error("суд") }, { _, _ -> calls.incrementAndGet(); null })
        val row = JSONObject().put("id", "old").put("version", 4).put("state", "work")
            .put("request", "Составь обзор\nУточнение: Запусти Кузницу для заказа forge-stage-admission")
            .put("plan", JSONArray(plan)).put("attempts", 1).put("results", JSONArray())
            .put("events", JSONArray()).put("context", "")
        store.write("app", row.toString())
        worker.recover()
        until { state() == "paused" }
        val paused = JSONObject(store.read("app")!!)
        assertFalse(paused.has("plan"))
        assertEquals(1, paused.getInt("attempts"))
        assertFalse(paused.getBoolean("retry"))
        assertTrue(paused.getString("why").contains("подтвердите"))
        worker.submit("Продолжи", "")
        until { state() == "paused" }
        val again = JSONObject(store.read("app")!!)
        assertEquals(5, again.getInt("version"))
        assertEquals(0, again.getInt("attempts"))
        assertEquals(0, calls.get())
    }

    @Test fun aReportOfAnEarlierMistakeIsNotANewAssignment() {
        assertFalse(ChatTaskPlan.accepts("Я уже сказал его имя, а ты вместо файла в своем репо Библию открыл. Передам в работу, пусть поправят) а то во время кодинга может выйти неловко)"))
    }

    @Test fun intakeIsRecordedBeforeModelPlanWithoutBlockingTextResult() = runBlocking {
        val observed = CompletableDeferred<JSONObject>()
        val proceed = CompletableDeferred<Unit>()
        val worker = tasks(this) { material ->
            if (material.contains("материалы")) "Итог" else {
                observed.complete(JSONObject(requireNotNull(store.read("app"))))
                proceed.await()
                plan
            }
        }
        val accepted = worker.submit(request, "")
        val before = withTimeout(5000) { observed.await() }
        try {
            assertFalse(before.has("plan"))
            assertTrue(before.getJSONArray("intakeMissing").length() > 0)
            assertEquals("Составляю короткий план…", accepted)
            assertEquals(accepted, worker.appStatus.value!!.answer)
        } finally { proceed.complete(Unit) }
        worker.untilApp("done")
        assertEquals("Итог", worker.appStatus.value?.answer)
    }

    @Test fun ordinaryPauseShowsOnlyTheActualReason() = runBlocking {
        val worker = tasks(this) { "план не получился" }
        worker.submit(request, "")
        worker.untilApp("paused")
        assertEquals("Пауза. Не получился проверяемый короткий план. Выполнено пунктов: 0.",
            worker.appStatus.value!!.answer)
        assertTrue(JSONObject(requireNotNull(store.read("app"))).getJSONArray("intakeMissing").length() > 0)
    }

    @Test fun planMayHaveProseButMayNotContainTwoCompetingPlans() {
        assertNotNull(ChatTaskPlan.validate("Вот план.\n$plan\nГотово.", 0))
        assertNull(ChatTaskPlan.validate("$plan $plan", 0))
        assertNull(ChatTaskPlan.control("Я уже сказал его имя, а ты вместо файла открыл сайт", true, false))
    }

    @Test fun editsAndExportsWordWithoutModelOrJudge() = runBlocking {
        val agent = ChatTasks(this, guard, store, { true }, { false },
            { _, _ -> error("память") }, { _, _ -> error("поиск") }, { _, _, _ -> error("телеграм") },
            { error("суд") }, { _, _ -> error("модель") })
        val task = "Замени «завтра» на «сегодня» в документе"
        assertTrue(agent.accepts(task))
        agent.submit(task, "", appDocument = ChatDocuments.Attachment("Срок.docx", "docx", "Срок завтра"),
            newAppAttachment = true)
        agent.untilApp("done")
        assertTrue(JSONObject(requireNotNull(store.read("app"))).getJSONArray("intakeMissing").length() > 0)
        val file = requireNotNull(agent.appFile())
        assertEquals("result.docx", file.first)
        assertEquals("Срок сегодня", com.uroboros.documents.DocumentText.read("docx", file.second))
        assertTrue(agent.appStatus.value!!.question.endsWith("Вложение · Срок.docx"))
    }

    @Test fun documentTaskUsesTheSelectedAttachmentWhenLatestIsUnavailable() = runBlocking {
        val originalKey = "tg:7:8:msg:10"
        val selectedKeys = mutableListOf<String>()
        val source = JSONObject().put("format", "txt").put("text", "Срок завтра")
        val tg = DeferredSearchTelegram(7, 8, 12, "grant")
        val delivered = CompletableDeferred<String>()
        val agent = ChatTasks(this, guard, store, { true }, { false },
            { _, _ -> error("память") }, { _, _ -> error("поиск") }, { _, _, _ -> true },
            { error("суд") }, { _, _ -> error("модель") }, { false },
            { key -> selectedKeys += key; if (key == originalKey) source else null },
            { _, _, bytes, _ ->
                delivered.complete(com.uroboros.documents.DocumentText.read("txt", bytes))
                true
            })
        agent.submit("Замени «завтра» на «сегодня»", "", tg, lineId = 12, sourceKey = originalKey)
        assertEquals("Срок сегодня", withTimeout(5000) { delivered.await() })
        assertEquals(listOf(originalKey), selectedKeys)
    }

    @Test fun longDocumentIsCutForTheModelInsteadOfRefusing() = runBlocking {
        val materials = java.util.concurrent.CopyOnWriteArrayList<String>()
        val agent = ChatTasks(this, guard, store, { true }, { true },
            { _, _ -> error("память") }, { _, _ -> error("поиск") }, { _, _, _ -> error("телеграм") },
            { error("суд") }, { _, material -> materials.add(material); "Пересказ" })
        agent.submit("Прочти документ и сохрани краткий пересказ в TXT", "",
            appDocument = ChatDocuments.Attachment("Длинный.txt", "txt", "а".repeat(3000)))
        agent.untilApp("done")
        val source = JSONObject(materials.single()).getString("источник")
        assertTrue("источник срезан до 2200 знаков с отметкой",
            source.startsWith("а".repeat(2200)) && source.endsWith("\n[...обрезано до 2200 знаков]"))
        assertEquals("Пересказ", com.uroboros.documents.DocumentText.read("txt", requireNotNull(agent.appFile()).second))
    }

    @Test fun aResultFromAnOldAppReadRequestIsNotOfferedForExport() = runBlocking {
        val oldResult = JSONObject().put("format", "docx").put("results", JSONArray().put("Текст документа"))
            .put("state", "done")
        store.write("app-file", oldResult.toString())
        store.write("app", oldResult.put("request", "прочти вложенный документ и скажи, о чём он").toString())
        val agent = ChatTasks(this, guard, store, { true }, { false },
            { _, _ -> error("память") }, { _, _ -> error("поиск") }, { _, _, _ -> error("телеграм") },
            { error("суд") }, { _, _ -> error("модель") }, { true })
        agent.recover()
        assertFalse(agent.accepts("Прочитай"))
        assertFalse(agent.hasAppFile())
        assertNull(agent.appFile())
        assertNull(agent.appStatus.value)
    }

    @Test fun interruptedProcessResumesAtFirstUnconfirmedStep() = runBlocking {
        val first = CoroutineScope(Job())
        val executing = CompletableDeferred<Unit>()
        tasks(first) { if (it.contains("материалы")) { executing.complete(Unit); awaitCancellation() } else plan }
            .submit(request, "")
        withTimeout(5000) { executing.await() }
        first.coroutineContext.job.cancelAndJoin()
        tasks(this) { "Сравнение готово" }.recover()
        until { state() == "done" }
        assertEquals(1, recalls.get())
    }

    @Test fun watchdogCutDiscardsPartialTextAndRechecksCheckpoint() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val attempts = AtomicInteger()
        val worker = tasks(this) {
            if (!it.contains("материалы")) plan else if (attempts.getAndIncrement() == 0) {
                entered.complete(Unit); release.await(); "Оборванный текст"
            } else "Проверенный итог"
        }
        worker.submit(request, "")
        withTimeout(5000) { entered.await() }
        worker.watchdogCut()
        assertEquals("paused", state())
        release.complete(Unit)
        until { worker.recover(); state() == "done" }
        assertEquals(1, recalls.get())
        assertEquals("Проверенный итог", worker.appStatus.value?.answer)
    }

    @Test fun shortJudgeCanRequestOneCorrection() = runBlocking {
        val verdicts = AtomicInteger()
        val drafts = AtomicInteger()
        val worker = tasks(this, { if (verdicts.incrementAndGet() == 1) "0" else "1" }) {
            if (it.contains("материалы")) "Черновик ${drafts.incrementAndGet()}" else plan
        }
        worker.submit(request, "")
        worker.untilApp("done")
        assertEquals("Черновик 2", worker.appStatus.value?.answer)
        assertEquals(1, recalls.get())
        assertEquals(2, verdicts.get())
    }

    @Test fun rejectedDuplicateNeverGetsASecondVoteOrAnotherAutomaticRun() = runBlocking {
        val votes = AtomicInteger()
        val generations = AtomicInteger()
        val worker = tasks(this, { if (votes.incrementAndGet() == 1) "0" else "1" }) {
            generations.incrementAndGet()
            if (it.contains("материалы")) "Без изменений" else plan
        }
        worker.submit(request, "")
        until { state() == "paused" }
        repeat(3) { worker.recover() }
        val row = JSONObject(store.read("app")!!)
        assertFalse(row.getBoolean("retry"))
        assertTrue(row.getString("why").contains("повторила"))
        assertEquals(1, row.getJSONArray("results").length())
        assertEquals(3, generations.get()) // план, черновик, одна правка
        assertEquals(1, votes.get())
        assertEquals(1, recalls.get())
    }

    @Test fun interruptionBeforeRepairKeepsTheOriginalGoalAndRejectedDraft() = runBlocking {
        val first = CoroutineScope(Job())
        val repairing = CompletableDeferred<Unit>()
        tasks(first, { "0" }) {
            when {
                it.contains("исправление") -> { repairing.complete(Unit); awaitCancellation() }
                it.contains("материалы") -> "Первый текст"
                else -> plan
            }
        }.submit(request, "")
        withTimeout(5000) { repairing.await() }
        first.coroutineContext.job.cancelAndJoin()
        val inputs = java.util.concurrent.CopyOnWriteArrayList<String>()
        val next = tasks(this) { inputs.add(it); "Исправленный текст" }
        next.recover()
        next.untilApp("done")
        val input = JSONObject(inputs.single())
        assertEquals(request, input.getString("поручение"))
        assertEquals("Первый текст", input.getString("черновик"))
        assertTrue(input.has("исправление"))
        assertEquals(1, recalls.get())
        assertEquals("Исправленный текст", next.appStatus.value?.answer)
        val row = JSONObject(store.read("app")!!)
        assertFalse(row.has("rewrite") || row.has("draft") || row.has("repair"))
    }

    @Test fun missingOrAmbiguousVerdictLeavesDraftOpen() = runBlocking {
        val worker = tasks(this, { "2" }) { if (it.contains("материалы")) "Черновик" else plan }
        worker.submit(request, "")
        until { state() == "paused" }
        val row = JSONObject(store.read("app")!!)
        assertEquals("Черновик", row.getString("draft"))
        assertEquals(1, row.getJSONArray("results").length())
    }

    @Test fun restartDuringVerificationOnlyRepeatsVerification() = runBlocking {
        val first = CoroutineScope(Job())
        val verifying = CompletableDeferred<Unit>()
        tasks(first, { verifying.complete(Unit); awaitCancellation() }) {
            if (it.contains("материалы")) "Сохранённый ответ" else plan
        }.submit(request, "")
        withTimeout(5000) { verifying.await() }
        first.coroutineContext.job.cancelAndJoin()
        val next = tasks(this) { error("Черновик уже сохранён") }
        next.recover()
        next.untilApp("done")
        assertEquals("Сохранённый ответ", next.appStatus.value?.answer)
        assertFalse(requireNotNull(next.appStatus.value).updateOnly)
    }

    @Test fun warmPhoneWaitsBeforePlanningAndBeforeJudging() = runBlocking {
        val generated = AtomicInteger()
        val judged = AtomicInteger()
        guard.zone.value = SafetyZone.WARNING
        val worker = tasks(this, { judged.incrementAndGet(); "1" }) {
            generated.incrementAndGet()
            if (it.contains("материалы")) {
                guard.zone.value = SafetyZone.WARNING
                "Итог"
            } else plan
        }
        worker.submit(request, "")
        until { JSONObject(store.read("app")!!).optInt("attempts") == 1 }
        assertEquals(0, generated.get())
        guard.zone.value = SafetyZone.COMFORT
        until { JSONObject(store.read("app")!!).optString("draft") == "Итог" }
        assertEquals(0, judged.get())
        guard.zone.value = SafetyZone.COMFORT
        until { state() == "done" }
        assertEquals(2, generated.get())
        assertEquals(1, judged.get())
    }

    @Test fun comparisonResumesAfterCoolingWithoutRepeatingRecallOrSearch() = runBlocking {
        val file = listOf("src/main/assets", "app/src/main/assets").map {
            java.io.File(it, com.uroboros.memory.nav.LemmaHolder.ASSET)
        }.first { it.exists() }
        com.uroboros.memory.nav.LemmaHolder.load { file.inputStream() }
        val work = "Вспомни прошлый выбор, поищи в интернете Android и сравни варианты"
        val searches = AtomicInteger()
        val calls = AtomicInteger()
        fun worker(scope: CoroutineScope) = ChatTasks(scope, guard, store, { true }, { true },
            { _, _ -> recalls.incrementAndGet(); "Выбор вчера" },
            { query, _ ->
                assertEquals("Android", query.query)
                searches.incrementAndGet()
                guard.zone.value = SafetyZone.WARNING
                "Второй вариант из статьи\nhttps://example.org/source"
            }, { _, _, _ -> error("Поручение в приложении") }, { "1" }, { _, material ->
                calls.incrementAndGet()
                if (JSONObject(material).has("материалы")) {
                    assertTrue(material.contains("Выбор вчера") && material.contains("Второй вариант из статьи"))
                    "Сравнение двух вариантов"
                } else """[{"tool":"memory","goal":"Вспомнить выбор"},{"tool":"web","goal":"Найти Android"},{"tool":"write","goal":"Сравнить варианты"}]"""
            })
        val initial = CoroutineScope(Job())
        worker(initial).submit(work, "")
        until { JSONObject(store.read("app")!!).getJSONArray("results").length() == 2 }
        initial.coroutineContext.job.cancelAndJoin()
        guard.zone.value = SafetyZone.COMFORT
        val resumed = worker(this)
        resumed.recover()
        resumed.untilApp("done")
        assertEquals("Сравнение двух вариантов", resumed.appStatus.value?.answer)
        assertEquals(1, recalls.get())
        assertEquals(1, searches.get())
        assertEquals(2, calls.get())
    }

    @Test fun onlyTheCompletedTextReceivesTheResultLayout() = runBlocking {
        val target = DeferredSearchTelegram(7, -8, 24, "grant", 42, 11)
        val results = java.util.concurrent.CopyOnWriteArrayList<String>()
        val worker = ChatTasks(this, guard, store, { true }, { true },
            { _, _ -> "Запись о выборе" }, { _, _ -> error("Сеть закрыта") },
            { recipient, text, safe ->
                check(recipient == target && safe())
                progress.add(text)
                true
            }, { "1" }, { _, material -> if (material.contains("материалы")) "Итог" else plan },
            deliverResult = { recipient, text, safe ->
                check(recipient == target && safe())
                results.add(text)
                true
            })
        worker.submit(request, "", target)
        until { state("tg:7:-8/11") == "done" }
        assertEquals(2, progress.size)
        assertTrue(progress.all { it.startsWith("План\n") })
        assertEquals(listOf("Итог"), results.toList())
    }

    @Test fun groupTopicsKeepIndependentPlansAndReplyAddresses() = runBlocking {
        val worker = tasks(this) { if (it.contains("материалы")) "Итог" else plan }
        for (thread in listOf(11L, 22L)) {
            worker.submit(request, "", DeferredSearchTelegram(7, -8, thread + 1, "grant", 42, thread))
        }
        until { sends.get() == 2 }
        for (thread in listOf(11L, 22L)) {
            val row = JSONObject(store.read("tg:7:-8/$thread")!!)
            assertEquals(42L, row.getLong("owner"))
            assertEquals(thread, row.getLong("thread"))
        }
    }

    @Test fun uncertainDeliveryIsNeverRepeatedOnStartup() = runBlocking {
        val tg = DeferredSearchTelegram(7, 8, 9, "grant")
        val worker = tasks(this) { if (it.contains("материалы")) "Итог" else plan }
        worker.submit(request, "", tg)
        until { sends.get() == 1 }
        val restored = tasks(this) { error("Повторная генерация") }
        restored.recover()
        assertTrue(restored.submit(request, "", tg).contains("не подтверждена"))
        assertEquals(1, sends.get())
        assertEquals(2, progress.size)
        assertTrue(progress.first().contains("→ Восстановить выбор"))
        assertTrue(progress.last().contains("✓ Восстановить выбор"))
        assertTrue(progress.last().contains("→ Сравнить варианты"))
    }

    @Test fun ordinaryRequestUsesDictionaryAndKeepsTwoDifferentSearchTopics() {
        loadDictionary()
        assertTrue(ChatTaskPlan.accepts(request))
        val two = "Поищи в интернете Kotlin, поищи в интернете Android и сравни результаты"
        assertEquals(listOf("Kotlin", "Android"), ChatTaskPlan.webQueries(two))
        val direct = ChatTaskPlan.searchAndWrite(two, ChatTaskPlan.webQueries(two))!!
        assertEquals(listOf("web", "web", "write"), (0 until direct.length()).map { direct.getJSONObject(it).getString("tool") })
    }

    @Test fun validatesPlanAgainstAvailableToolsAndSize() {
        assertNotNull(ChatTaskPlan.validate(plan, 0))
        assertNull(ChatTaskPlan.validate(plan, 1))
        assertNull(ChatTaskPlan.validate(plan.replace("memory", "web"), 0))
        assertNull(ChatTaskPlan.validate(plan.replace("write", "send"), 0))
        assertNull(ChatTaskPlan.validate(JSONArray().toString(), 0))
    }

    @Test fun quotedRequestDoesNotStartTaskAndOfflineAppliesToWholeRequest() {
        assertFalse(ChatTaskPlan.accepts("Он сказал: «Вспомни и сравни»"))
        assertTrue(ChatTaskPlan.webQueries("Поищи в интернете данные и сравни, но без сети").isEmpty())
        assertFalse(ChatTaskPlan.accepts("Спасибо, очень интересно."))
    }

    @Test fun correctionsNeedRepeatedEvidenceAndIgnoreWatchdogCuts() {
        val history = JSONArray()
        TaskReview.record(history, "a", "memory", "missing", "a", "model")
        TaskReview.record(history, "a", "memory", "missing", "a", "model")
        TaskReview.record(history, "b", "watchdog", "cut", "b", "model")
        assertNull(TaskReview.select(history, "next", "model", false))
        TaskReview.record(history, "c", "memory", "missing", "c", "model")
        assertEquals("memory", TaskReview.select(history, "next", "model", false))
        repeat(TaskReview.WINDOW) { TaskReview.record(history, "ok-$it", "memory", "ok", "ok-$it", "model") }
        assertEquals(TaskReview.WINDOW, history.length())
        assertNull(TaskReview.select(history, "next", "model", false))
    }

    @Test fun anOrdinaryWishUsesTheConversationWithoutAPlannerOrNetwork() = runBlocking {
        var calls = 0
        val agent = tasks(this) { material ->
            calls++
            assertTrue(material.contains("материалы"))
            assertTrue(material.contains("первый легче"))
            "Первый легче, второй дешевле."
        }
        val text = "Мне бы сравнить два варианта"
        assertTrue(agent.accepts(text))
        agent.submit(text, "первый легче, второй дешевле")
        until { state() == "done" }
        assertEquals(1, calls)
        assertEquals(0, recalls.get())
        assertNotNull(ChatTaskPlan.conversationGoal("Мне нужна короткая сводка нашего разговора"))
        assertNotNull(ChatTaskPlan.conversationGoal("Хочу подвести итоги обсуждения"))
        for (line in listOf("Интересно, как ты сравниваешь варианты", "Мне не нужна сводка разговора",
            "Он сказал, что хотел бы сравнить два варианта", "Можно ли сравнить варианты?",
            "Мне бы завтра сравнить варианты", "Мне бы сравнить варианты и отправь файл",
            "Мне бы сравнить два варианта в интернете", "Сравни HTTP и HTTPS")) {
            assertNull(line, ChatTaskPlan.conversationGoal(line))
        }
    }

    private fun screenTurn(text: String, answer: String = "Ответ", at: Long = 1L) =
        com.uroboros.llm.ConversationJournal.Turn(text, answer, text, at = at)

    private fun telegramLine(text: String, who: String = "a", sent: Long = 1L, agent: Boolean = false) =
        com.uroboros.gate.ChatFeed.Line(agent, who, text, true, at = sent, sender = who, addressed = !agent)

    @Test fun `обе ленты сохраняют условие за границей недавней истории`() {
        val early = "Пишем без сети."
        val turns = listOf(screenTurn(early)) + List(6) { screenTurn("Ход $it") }
        val lines = listOf(telegramLine(early)) + List(6) { telegramLine("Ход $it") } + telegramLine(request)
        for (text in listOf(TaskConversation.screen(turns, 2, emptyList()),
            TaskConversation.telegram(lines, "a", null, null))) {
            assertTrue(text.contains(early))
            assertTrue(text.contains("Ход 5"))
            assertFalse(text.contains(request))
            assertTrue(text.length <= 2200)
        }
        assertFalse(TaskConversation.telegram(lines, "b", null, null).contains(early))
        assertFalse(TaskConversation.telegram(lines, null, null, null).contains(early))
        assertFalse(TaskConversation.screen(emptyList(), 2, emptyList()).contains(early))
    }

    @Test fun `лимит не отсекает отрицание и не портит пару UTF16`() {
        val early = "Не отправляй исходник."
        val answer = "😀".repeat(1099)
        val context = TaskConversation.screen(listOf(screenTurn(early, answer)), 2, emptyList())
        assertTrue(context.contains(early))
        assertTrue(context.length <= 2200)
        assertFalse(context.contains("😀"))
        assertTrue(context.contains("уточни"))
        val tooLong = TaskConversation.screen(listOf(screenTurn("не " + "слово ".repeat(600) + "отправляй")), 2, emptyList())
        assertFalse(tooLong.contains("отправляй"))
        assertTrue(tooLong.contains("не видна"))
    }

    @Test fun `прошлый разговор и слова агента не становятся условиями человека`() {
        val old = "Решили без сети."
        val late = 4L * 3600000
        assertFalse(TaskConversation.screen(listOf(screenTurn(old)), late, emptyList()).contains(old))
        val lines = listOf(telegramLine(old), telegramLine(request, sent = late))
        assertFalse(TaskConversation.telegram(lines, "a", null, null).contains(old))
        assertFalse(TaskConversation.telegram(lines, "a", 100, null).contains(old))
        val history = listOf(telegramLine(old, agent = true), telegramLine(old, "b")) +
            List(6) { telegramLine("Тема $it") } + telegramLine(request)
        assertFalse(TaskConversation.telegram(history, "a", null, null).contains(old))
    }

    @Test fun `при исправлении плана и проверке черновика условие остаётся в материале`() = runBlocking {
        val condition = "Без внешнего сервера."
        val history = TaskConversation.screen(listOf(screenTurn(condition)) + List(6) { screenTurn("Выбор $it") }, 3, emptyList())
        val inputs = java.util.concurrent.CopyOnWriteArrayList<String>()
        val worker = tasks(this, judge = { inputs += it; "1" }) {
            inputs += it
            when (inputs.size) {
                1 -> "не план"
                2 -> plan
                else -> "Результат"
            }
        }
        worker.submit(request, history)
        until { state() == "done" || state() == "paused" }
        assertEquals("done", state())
        assertEquals(4, inputs.size)
        assertTrue(inputs.all { it.contains(condition) })
    }

    @Test fun `уточнение не заменяет условия чужим результатом и не накапливает повторы`() {
        val agent = tasks(CoroutineScope(Dispatchers.Unconfined)) { error("модель не нужна") }
        val base = "Только локальный режим."
        val row = JSONObject().put("context", base)
        agent.amendContext(row, JSONArray().put("первый"))
        assertTrue(row.getString("context").contains("первый"))
        agent.amendContext(row, JSONArray().put("второй"))
        assertFalse(row.getString("context").contains("первый"))
        assertTrue(row.getString("context").startsWith(base))
        agent.amendContext(row, JSONArray().put("текст".repeat(600)))
        assertEquals(base, row.getString("context"))
    }
    @Test fun `при смене автора переносим только его прежнее условие в той же ветке`() {
        val first = telegramLine("Только локально.", "a").copy(signature = "Иван")
        val second = first.copy(sender = "b", text = "С сетью.")
        val before = listOf(first, second) + List(6) { telegramLine("Ход $it") }
        for ((own, other) in listOf(first to second, second to first)) {
            val current = own.copy(text = request)
            fun history(asked: Boolean) = TaskConversation.telegram(
                before + current.copy(addressed = asked), own.sender, null, null)
            assertTrue(history(true).contains(own.text))
            assertFalse(history(true).contains(other.text))
            assertFalse(history(false).contains(own.text))
        }
    }

}
