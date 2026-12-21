package com.uroboros.will.tasks

import com.uroboros.safety.SafetyZone
import com.uroboros.safety.SafetyZoneSource
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class ChatTaskTrajectoryTest {
    private val store = object : ChatTasks.Storage {
        val data = ConcurrentHashMap<String, String>()
        override fun keys() = data.keys
        override fun read(key: String) = data[key]
        override fun write(key: String, value: String) { data[key] = value }
    }
    private val guard = object : SafetyZoneSource { override val zone = MutableStateFlow(SafetyZone.COMFORT) }
    private val plan = """[{"tool":"memory","goal":"Восстановить запись"},{"tool":"write","goal":"Подготовить итог"}]"""
    private fun row() = JSONObject(requireNotNull(store.read("app")))
    private suspend fun until(test: () -> Boolean) = withTimeout(5000) { while (!test()) delay(5) }
    private fun task(scope: CoroutineScope, recall: suspend () -> String?, generate: suspend (String) -> String?) =
        ChatTasks(scope, guard, store, { true }, { true },
            { _, _ -> recall() }, { _, _ -> error("web") }, { _, _, _ -> error("telegram") },
            { "1" }, { _, material -> generate(material) }, modelId = { "model-a" })

    @Test fun traceExistsBeforeToolAndNextTaskLearnsWithoutExtraModelCalls() = runBlocking {
        val calls = AtomicInteger()
        val before = CompletableDeferred<JSONObject>()
        var fail = false
        val agent = task(this, {
            before.complete(row())
            if (fail) null else "Запись"
        }) { material ->
            calls.incrementAndGet()
            if (material.contains("материалы")) "Итог" else plan
        }
        agent.submit("Вспомни запись и подготовь итог", "")
        val initial = withTimeout(5000) { before.await() }
        val route = initial.getJSONObject("trajectoryRoute").getJSONArray("points")
        assertEquals(2, route.length())
        assertEquals(0, route.getJSONObject(0).getJSONObject("forecast").getInt("confirmed"))
        assertFalse(initial.getJSONArray("trajectoryTrace").getJSONObject(0).has("actual"))
        until { row().optString("state") == "done" && agent.appStatus.value?.answer == "Итог" }
        assertEquals(2, calls.get())
        assertTrue(agent.appStatus.value!!.trajectory.contains("без ставки 2"))
        fail = true
        agent.submit("Вспомни другую запись и подготовь итог", "")
        until { row().optString("state") == "paused" }
        val latest = row()
        val second = latest.getJSONArray("trajectoryTrace").let { it.getJSONObject(it.length() - 1) }
        assertEquals(1, second.getJSONObject("routeForecast").getInt("confirmed"))
        assertEquals(1, second.getJSONObject("forecast").getInt("confirmed"))
        assertEquals("UNCONFIRMED", second.getString("actual"))
        assertEquals(3, calls.get())
        assertTrue(TaskTrajectory.summary(latest).contains("разошлось 1"))
    }

    @Test fun watchdogCutIsNotAResultOrANegativeTrainingExample() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val agent = task(this, {
            if (calls.getAndIncrement() == 0) {
                entered.complete(Unit)
                release.await()
                "поздний результат"
            } else "новый результат"
        }) { material -> if (material.contains("материалы")) "Итог" else plan }
        agent.submit("Вспомни запись и подготовь итог", "")
        withTimeout(5000) { entered.await() }
        assertFalse(row().getJSONArray("trajectoryTrace").getJSONObject(0).has("actual"))
        try {
            agent.watchdogCut()
            assertEquals("INTERRUPTED", row().getJSONArray("trajectoryTrace").getJSONObject(0).getString("actual"))
            assertEquals(0, row().getJSONArray("results").length())
            assertTrue(TaskTrajectory.summary(row()).contains("не измерено 1"))
        } finally { release.complete(Unit) }
        until { agent.recover(); row().optString("state") == "done" }
        val trace = row().getJSONArray("trajectoryTrace")
        assertEquals(3, trace.length())
        assertEquals("INTERRUPTED", trace.getJSONObject(0).getString("actual"))
        assertEquals("CONFIRMED", trace.getJSONObject(1).getString("actual"))
        assertNotEquals(trace.getJSONObject(0).getString("id"), trace.getJSONObject(1).getString("id"))
        assertEquals("новый результат", row().getJSONArray("results").getString(0))
    }
    @Test fun manualResumeChangesVersionAndPreservesBothFacts() = runBlocking {
        var fail = true
        val agent = task(this, { if (fail) null else "Запись" }) { material ->
            if (material.contains("материалы")) "Итог" else plan
        }
        agent.submit("Вспомни запись и подготовь итог", "")
        until { row().optString("state") == "paused" }
        val first = row().getJSONArray("trajectoryTrace").getJSONObject(0)
        assertEquals("UNCONFIRMED", first.getString("actual"))
        fail = false
        agent.submit("Продолжи", "")
        until { row().optString("state") == "done" }
        val trace = row().getJSONArray("trajectoryTrace")
        assertEquals(3, trace.length())
        val retry = trace.getJSONObject(1)
        assertEquals(first.getInt("version") + 1, retry.getInt("version"))
        assertNotEquals(first.getString("id"), retry.getString("id"))
        assertEquals("CONFIRMED", retry.getString("actual"))
        assertEquals("UNCONFIRMED", trace.getJSONObject(0).getString("actual"))
    }

    @Test fun recoveryAfterProcessDeathChangesAttemptAndPreservesBothRecords() = runBlocking {
        val initialScope = CoroutineScope(Job())
        val entered = CompletableDeferred<Unit>()
        task(initialScope, {
            entered.complete(Unit)
            awaitCancellation()
        }) { plan }.submit("Вспомни запись и подготовь итог", "")
        withTimeout(5000) { entered.await() }
        val pending = row().getJSONArray("trajectoryTrace").getJSONObject(0)
        assertFalse(pending.has("actual"))
        initialScope.coroutineContext.job.cancelAndJoin()
        val restored = task(this, { "Запись" }) { material ->
            if (material.contains("материалы")) "Итог" else error("План уже сохранён")
        }
        restored.recover()
        until { row().optString("state") == "done" }
        val trace = row().getJSONArray("trajectoryTrace")
        assertEquals(3, trace.length())
        assertEquals("INTERRUPTED", trace.getJSONObject(0).getString("actual"))
        val retry = trace.getJSONObject(1)
        assertEquals(pending.getInt("version"), retry.getInt("version"))
        assertNotEquals(pending.getString("id"), retry.getString("id"))
        assertEquals("CONFIRMED", retry.getString("actual"))
        assertEquals(0, retry.getJSONObject("forecast").getInt("confirmed"))
    }

    @Test fun terminalTelegramStatusHasLastComparisonWithoutFullRoute() = runBlocking {
        val messages = java.util.concurrent.CopyOnWriteArrayList<String>()
        val tg = com.uroboros.search.DeferredSearchTelegram(7, 8, 9, "grant")
        val agent = ChatTasks(this, guard, store, { true }, { true },
            { _, _ -> "Запись" }, { _, _ -> error("web") }, { _, text, _ -> messages.add(text); true },
            { "1" }, { _, material -> if (material.contains("материалы")) "Итог" else plan },
            modelId = { "model-a" })
        agent.submit("Вспомни запись и подготовь итог", "", tg)
        until { JSONObject(requireNotNull(store.read("tg:7:8"))).optString("state") == "done" }
        assertEquals(3, messages.size)
        assertEquals("Итог", messages.last())
        assertTrue(messages.first().contains("Траектория: точка 1"))
        assertFalse(messages.first().contains("прогноз до действий"))
        val status = agent.submit("Как задача?", "", tg.copy(messageId = 10))
        assertTrue(status.contains("Последняя точка 2: подтверждён · не было ставки"))
        assertFalse(status.contains("Постановка Кузницы:"))
        assertFalse(status.contains("прогноз до действий"))
    }

    @Test fun oneHintAfterTwoSeparateMissesAndNoExtraCalls() = runBlocking {
        val prompts = java.util.concurrent.CopyOnWriteArrayList<String>()
        val calls = AtomicInteger()
        var recall: String? = null
        val agent = ChatTasks(this, guard, store, { true }, { true },
            { _, _ -> recall }, { _, _ -> error("web") }, { _, _, _ -> error("telegram") },
            { "1" }, { instruction, material ->
                calls.incrementAndGet()
                if ("материалы" in material) "Итог" else { prompts.add(instruction); plan }
            }, modelId = { "model-a" })
        repeat(2) {
            agent.submit("Вспомни запись $it и подготовь итог", "")
            until { row().optString("state") == "paused" }
            agent.submit("Отмени", "")
            until { row().optString("state") == "cancelled" }
        }
        recall = "Запись"
        agent.submit("Вспомни следующую запись и подготовь итог", "")
        until { row().optString("state") == "done" }
        assertTrue("memory · шаг дал результат" in TaskTrajectory.summary(row()))
        assertTrue("Влияние подсказки не установлено" in TaskTrajectory.compact(row()))
        agent.submit("Вспомни новую запись и подготовь итог", "")
        until { row().optString("state") == "done" }
        assertEquals(listOf(false, false, true, false), prompts.map { "Уточни предмет воспоминания" in it })
        assertEquals(6, calls.get())
        assertFalse(row().getJSONArray("events").toString().contains("Вспомни"))
    }
}
