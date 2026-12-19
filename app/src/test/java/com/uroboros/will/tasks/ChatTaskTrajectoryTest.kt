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
            { "1" }, { _, material -> generate(material) })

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
        val agent = task(this, {
            entered.complete(Unit)
            release.await()
            "поздний результат"
        }) { plan }
        agent.submit("Вспомни запись и подготовь итог", "")
        withTimeout(5000) { entered.await() }
        assertFalse(row().getJSONArray("trajectoryTrace").getJSONObject(0).has("actual"))
        try {
            agent.watchdogCut()
            assertEquals("INTERRUPTED", row().getJSONArray("trajectoryTrace").getJSONObject(0).getString("actual"))
            assertEquals(0, row().getJSONArray("results").length())
            assertTrue(TaskTrajectory.summary(row()).contains("не измерено 1"))
        } finally { release.complete(Unit) }
    }
}
