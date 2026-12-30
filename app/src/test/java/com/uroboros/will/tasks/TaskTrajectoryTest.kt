package com.uroboros.will.tasks

import com.uroboros.will.ActionTrajectory
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TaskTrajectoryTest {
    private val confirmed = ActionTrajectory.Outcome.CONFIRMED
    private val missing = ActionTrajectory.Outcome.UNCONFIRMED
    private val interrupted = ActionTrajectory.Outcome.INTERRUPTED
    private fun row(id: String = "test", tools: List<String> = listOf("web", "web")) = JSONObject()
        .put("id", id).put("results", JSONArray()).put("state", "work")
        .put("plan", JSONArray(tools.map { JSONObject().put("tool", it).put("goal", "результат") }))
    private fun trace(row: JSONObject) = row.getJSONArray("trajectoryTrace")
    private fun points(row: JSONObject) = row.getJSONObject("trajectoryRoute").getJSONArray("points")
    private fun JSONObject.count() = getInt("confirmed") + getInt("fallback") + getInt("unconfirmed")

    @Test fun timingUsesOnlyCompletedComparableStepsAndNoRestartDoubleCount() {
        var current = row("A")
        fun handoff(id: String, ms: Long, model: String = "m") {
            TaskTrajectory.prepare(current, model)
            repeat(2) { index ->
                val key = TaskTrajectory.begin(current, index, "web", "COMFORT", true, model)
                TaskTrajectory.finish(current, key, confirmed, "COMFORT", model, ms)
                TaskTrajectory.finish(current, key, confirmed, "COMFORT", model, 999999)
                assertTrue(TaskTrajectory.alreadyFinished(current, index))
                current.getJSONArray("results").put("Ответ")
            }
            val next = row(id)
            TaskTrajectory.inherit(current, next)
            current = next
            TaskTrajectory.prepare(current, "m")
        }
        handoff("B", 3000)
        handoff("C", 100000)
        handoff("D", 10, "другая")
        assertNull(TaskTrajectory.remainingMs(current))
        handoff("E", 5000)
        assertEquals(10000L, TaskTrajectory.remainingMs(current))
        val changed = JSONObject(current.toString())
        TaskTrajectory.begin(changed, 0, "web", "COMFORT", true, "новая загрузка")
        assertNull(TaskTrajectory.remainingMs(changed))
        assertFalse(TaskTrajectory.alreadyFinished(current, 0))
        current.getJSONArray("results").put("Первый")
        assertEquals(5000L, TaskTrajectory.remainingMs(current))
        assertNull(TaskTrajectory.remainingMs(current.put("cooling", true)))
        assertNull(TaskTrajectory.remainingMs(current.put("cooling", false).put("state", "paused")))
        current.put("state", "work").getJSONArray("plan").getJSONObject(0).put("tool", "memory")
        assertNull(TaskTrajectory.remainingMs(current))
    }

    @Test fun routeBeforeFirstActionAndRefinedPredictionBeforeSecondRemainSeparate() {
        val row = row()
        TaskTrajectory.prepare(row, "model-a")
        assertEquals(2, points(row).length())
        val initial = points(row).toString()
        assertTrue(TaskTrajectory.summary(row).contains("наблюдений 0"))
        val first = TaskTrajectory.begin(row, 0, "web", "COMFORT", true, "model-a")
        val one = trace(row).getJSONObject(0)
        assertFalse(one.has("actual"))
        assertEquals(0, one.getJSONObject("forecast").count())
        TaskTrajectory.finish(row, first, confirmed, "COMFORT", "model-a")
        val second = TaskTrajectory.begin(row, 1, "web", "WARNING", true, "model-a")
        val two = trace(row).getJSONObject(1)
        assertEquals(0, two.getJSONObject("routeForecast").count())
        assertEquals(1, two.getJSONObject("forecast").getInt("confirmed"))
        assertEquals("WARNING", two.getString("zoneBefore"))
        TaskTrajectory.finish(row, second, missing, "COMFORT", "model-a")
        assertEquals(initial, points(row).toString())
        assertEquals(1, two.getJSONObject("forecast").count())
        assertTrue(TaskTrajectory.summary(row).contains("разошлось 1"))
    }

    @Test fun retryAndRestartKeepFirstFactAndNeverLearnAnInterruptedCall() {
        val row = row()
        TaskTrajectory.prepare(row, "model-a")
        val first = TaskTrajectory.begin(row, 0, "web", "COMFORT", true, "model-a")
        val saved = JSONObject(row.toString())
        TaskTrajectory.prepare(saved, "model-a")
        assertEquals(interrupted.name, trace(saved).getJSONObject(0).getString("actual"))
        TaskTrajectory.finish(saved, first, confirmed, "COMFORT", "model-a")
        assertEquals(interrupted.name, trace(saved).getJSONObject(0).getString("actual"))
        saved.put("attempts", 1)
        val second = TaskTrajectory.begin(saved, 0, "web", "COMFORT", true, "model-a")
        assertNotEquals(first, second)
        assertEquals(0, trace(saved).getJSONObject(1).getJSONObject("forecast").count())
        TaskTrajectory.finish(saved, second, missing, "COMFORT", "model-a")
        TaskTrajectory.finish(saved, second, confirmed, "COMFORT", "model-a")
        assertEquals(missing.name, trace(saved).getJSONObject(1).getString("actual"))
        assertTrue(TaskTrajectory.summary(saved).contains("не измерено 1"))
    }

    @Test fun plannedButUnreachedPointsDoNotTrainAndNewVersionKeepsOldTrace() {
        val row = row()
        TaskTrajectory.prepare(row, "model-a")
        val first = TaskTrajectory.begin(row, 0, "web", "COMFORT", true, "model-a")
        TaskTrajectory.finish(row, first, confirmed, "COMFORT", "model-a")
        row.getJSONArray("results").put("result")
        row.put("version", 1)
        TaskTrajectory.prepare(row, "model-a")
        assertEquals(1, points(row).length())
        assertEquals(1, points(row).getJSONObject(0).getInt("index"))
        assertEquals(1, points(row).getJSONObject(0).getJSONObject("forecast").count())
        assertEquals(1, trace(row).length())
        assertEquals(0, trace(row).getJSONObject(0).getJSONObject("routeForecast").count())
    }

    @Test fun inheritedExperienceIsLocalAndWindowBounded() {
        val prior = row()
        TaskTrajectory.prepare(prior, "model-a")
        repeat(40) { n ->
            prior.put("attempts", n)
            val id = TaskTrajectory.begin(prior, 0, "web", "COMFORT", true, "model-a")
            TaskTrajectory.finish(prior, id, confirmed, "COMFORT", "model-a")
        }
        assertEquals(32, trace(prior).length())
        val next = row("next", listOf("web", "memory"))
        TaskTrajectory.inherit(prior, next)
        TaskTrajectory.prepare(next, "model-a")
        assertEquals(32, points(next).getJSONObject(0).getJSONObject("forecast").count())
        assertEquals(0, points(next).getJSONObject(1).getJSONObject("forecast").count())
        assertEquals(0, points(row("unrelated").also { TaskTrajectory.prepare(it, "model-a") }).getJSONObject(0)
            .getJSONObject("forecast").count())
    }
    @Test fun modelChangeAndUnknownFingerprintDoNotPolluteHistory() {
        val row = row()
        TaskTrajectory.prepare(row, "model-a")
        val first = TaskTrajectory.begin(row, 0, "web", "COMFORT", true, "model-a")
        TaskTrajectory.finish(row, first, confirmed, "COMFORT", "model-a")
        row.put("attempts", 1)
        val changed = TaskTrajectory.begin(row, 0, "web", "COMFORT", true, "model-b")
        assertEquals(0, trace(row).getJSONObject(1).getJSONObject("forecast").count())
        TaskTrajectory.finish(row, changed, missing, "COMFORT", "model-a")
        assertEquals(missing.name, trace(row).getJSONObject(1).getString("actual"))
        row.put("attempts", 2)
        val unknown = TaskTrajectory.begin(row, 0, "web", "COMFORT", true, null)
        TaskTrajectory.finish(row, unknown, missing, "COMFORT", null)
        row.put("attempts", 3)
        TaskTrajectory.begin(row, 0, "web", "COMFORT", true, "model-a")
        val fourth = trace(row).getJSONObject(3)
        assertEquals(1, fourth.getJSONObject("forecast").getInt("confirmed"))
        assertEquals(0, fourth.getJSONObject("forecast").getInt("unconfirmed"))
        assertTrue(TaskTrajectory.summary(row).contains("Не учат из-за отпечатка: 2"))
        assertEquals("model-a", row.getJSONObject("trajectoryRoute").getString("modelId"))
    }

    @Test fun evictedPendingAndLateFinishAreVisibleAndNotFabricated() {
        val row = row()
        TaskTrajectory.prepare(row, "model-a")
        val first = TaskTrajectory.begin(row, 0, "web", "COMFORT", true, "model-a")
        repeat(32) { n ->
            row.put("attempts", n + 1)
            val id = TaskTrajectory.begin(row, 0, "web", "COMFORT", true, "model-a")
            TaskTrajectory.finish(row, id, confirmed, "COMFORT", "model-a")
        }
        assertEquals(32, trace(row).length())
        val before = trace(row).toString()
        TaskTrajectory.finish(row, first, missing, "COMFORT", "model-a")
        assertEquals(before, trace(row).toString())
        assertTrue(TaskTrajectory.summary(row).contains("вытеснено без факта 1 · факт без записи 1"))
        assertTrue(TaskTrajectory.compact(row).contains("вытеснено без факта 1 · факт без записи 1"))
        val next = row("next")
        TaskTrajectory.inherit(row, next)
        assertTrue(TaskTrajectory.summary(next).contains("вытеснено без факта 1 · факт без записи 1"))
    }

    @Test fun firstDeviationSurvivesLaterSuccessButNotAmendmentOrModelChange() {
        val previous = row("previous")
        TaskTrajectory.prepare(previous, "m")
        val prior = TaskTrajectory.begin(previous, 0, "web", "COMFORT", true, "m")
        TaskTrajectory.finish(previous, prior, confirmed, "COMFORT", "m")
        val task = row()
        TaskTrajectory.inherit(previous, task)
        TaskTrajectory.prepare(task, "m")
        val first = TaskTrajectory.begin(task, 0, "web", "COMFORT", true, "m")
        TaskTrajectory.finish(task, first, missing, "COMFORT", "m")
        val second = TaskTrajectory.begin(task, 1, "web", "COMFORT", true, "m")
        TaskTrajectory.finish(task, second, confirmed, "COMFORT", "m")
        val restored = JSONObject(task.toString())
        assertTrue(TaskTrajectory.summary(restored).contains("Первое расхождение в окне · шаг 1"))
        assertTrue(TaskTrajectory.compact(restored).contains("Первое расхождение"))
        trace(restored).getJSONObject(1).put("modelIdAfter", "other")
        assertFalse(TaskTrajectory.summary(restored).contains("Первое расхождение"))
        task.put("version", 1)
        assertFalse(TaskTrajectory.summary(task).contains("Первое расхождение"))
        assertFalse(TaskTrajectory.compact(task).contains("Последняя точка"))
    }

    @Test fun deliveryNeedsAllStepsAndDoesNotMeanReadOrExported() {
        val task = row().put("state", "done")
        assertTrue(TaskTrajectory.summary(task).contains("не все результаты"))
        task.put("results", JSONArray(listOf("один", "два")))
        assertTrue(TaskTrajectory.summary(task).contains("ответ сохранён"))
        task.put("format", "txt")
        assertTrue(TaskTrajectory.summary(task).contains("сохранение владельцем не проверено"))
        task.put("bot", 7).put("state", "sending")
        assertTrue(TaskTrajectory.compact(task).contains("подтверждения Telegram нет"))
        task.put("state", "done")
        assertTrue(TaskTrajectory.compact(task).contains("прочтение неизвестно"))
    }
}
