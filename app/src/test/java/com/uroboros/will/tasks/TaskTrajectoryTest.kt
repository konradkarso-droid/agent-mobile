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

    @Test fun routeBeforeFirstActionAndRefinedPredictionBeforeSecondRemainSeparate() {
        val row = row()
        TaskTrajectory.prepare(row)
        assertEquals(2, points(row).length())
        val initial = points(row).toString()
        assertTrue(TaskTrajectory.summary(row).contains("наблюдений 0"))
        val first = TaskTrajectory.begin(row, 0, "web", "COMFORT", true)
        val one = trace(row).getJSONObject(0)
        assertFalse(one.has("actual"))
        assertEquals(0, one.getJSONObject("forecast").count())
        TaskTrajectory.finish(row, first, confirmed, "COMFORT")
        val second = TaskTrajectory.begin(row, 1, "web", "WARNING", true)
        val two = trace(row).getJSONObject(1)
        assertEquals(0, two.getJSONObject("routeForecast").count())
        assertEquals(1, two.getJSONObject("forecast").getInt("confirmed"))
        assertEquals("WARNING", two.getString("zoneBefore"))
        TaskTrajectory.finish(row, second, missing, "COMFORT")
        assertEquals(initial, points(row).toString())
        assertEquals(1, two.getJSONObject("forecast").count())
        assertTrue(TaskTrajectory.summary(row).contains("разошлось 1"))
    }

    @Test fun retryAndRestartKeepFirstFactAndNeverLearnAnInterruptedCall() {
        val row = row()
        TaskTrajectory.prepare(row)
        val first = TaskTrajectory.begin(row, 0, "web", "COMFORT", true)
        val saved = JSONObject(row.toString())
        TaskTrajectory.prepare(saved)
        assertEquals(interrupted.name, trace(saved).getJSONObject(0).getString("actual"))
        TaskTrajectory.finish(saved, first, confirmed, "COMFORT")
        assertEquals(interrupted.name, trace(saved).getJSONObject(0).getString("actual"))
        saved.put("attempts", 1)
        val second = TaskTrajectory.begin(saved, 0, "web", "COMFORT", true)
        assertNotEquals(first, second)
        assertEquals(0, trace(saved).getJSONObject(1).getJSONObject("forecast").count())
        TaskTrajectory.finish(saved, second, missing, "COMFORT")
        TaskTrajectory.finish(saved, second, confirmed, "COMFORT")
        assertEquals(missing.name, trace(saved).getJSONObject(1).getString("actual"))
        assertTrue(TaskTrajectory.summary(saved).contains("не измерено 1"))
    }

    @Test fun plannedButUnreachedPointsDoNotTrainAndNewVersionKeepsOldTrace() {
        val row = row()
        TaskTrajectory.prepare(row)
        val first = TaskTrajectory.begin(row, 0, "web", "COMFORT", true)
        TaskTrajectory.finish(row, first, confirmed, "COMFORT")
        row.getJSONArray("results").put("result")
        row.put("version", 1)
        TaskTrajectory.prepare(row)
        assertEquals(1, points(row).length())
        assertEquals(1, points(row).getJSONObject(0).getInt("index"))
        assertEquals(1, points(row).getJSONObject(0).getJSONObject("forecast").count())
        assertEquals(1, trace(row).length())
        assertEquals(0, trace(row).getJSONObject(0).getJSONObject("routeForecast").count())
    }

    @Test fun inheritedExperienceIsLocalAndWindowBounded() {
        val prior = row()
        TaskTrajectory.prepare(prior)
        repeat(40) { n ->
            prior.put("attempts", n)
            val id = TaskTrajectory.begin(prior, 0, "web", "COMFORT", true)
            TaskTrajectory.finish(prior, id, confirmed, "COMFORT")
        }
        assertEquals(32, trace(prior).length())
        val next = row("next", listOf("web", "memory"))
        TaskTrajectory.inherit(prior, next)
        TaskTrajectory.prepare(next)
        assertEquals(32, points(next).getJSONObject(0).getJSONObject("forecast").count())
        assertEquals(0, points(next).getJSONObject(1).getJSONObject("forecast").count())
        assertEquals(0, points(row("unrelated").also(TaskTrajectory::prepare)).getJSONObject(0)
            .getJSONObject("forecast").count())
    }
}
