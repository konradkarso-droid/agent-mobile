package com.uroboros.will.tasks

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TaskReviewTest {
    private val events = JSONArray()
    private fun add(task: String, tool: String = "memory", outcome: String = "missing",
                    model: String? = "A", hint: String? = null) =
        TaskReview.record(events, "${events.length()}", tool, outcome, task, model, hint)
    private fun choose(model: String? = "A", web: Boolean = false) =
        TaskReview.select(events, "next", model, web)

    @Test fun retriesAndDifferentLoadsAreNotIndependentObservations() {
        add("1")
        add("1")
        add("2", model = "B")
        add("3", model = null)
        add("4", outcome = "cut")
        add("next")
        assertNull(choose())
        add("5")
        assertEquals("memory", choose())
        assertNull(choose(null))
        assertNull(choose("B"))
        assertNull(choose("no-model"))
        add("5", outcome = "ok")
        assertNull(choose())
    }

    @Test fun oldEventsAndUnavailableToolsCannotSuggestActions() {
        repeat(2) { events.put(JSONObject().put("id","old$it").put("tool","write").put("outcome","missing")) }
        add("1", "web")
        add("2", "web")
        assertNull(choose())
        assertEquals("web", choose(web = true))
        add("1", "plan")
        add("2", "plan")
        assertEquals("plan", choose())
        add("3", "plan", "ok")
        assertNull(choose())
    }

    @Test fun suggestionNeedsNewEvidenceAndOnlyReportsItsOwnTool() {
        add("1")
        add("2")
        add("3", "plan", "ok", hint = "memory")
        assertNull(TaskReview.select(events, "3", "A", false))
        val row = JSONObject().put("events", events).put("id", "3")
        add("3", "write", "ok")
        assertTrue("нет сопоставимого" in TaskReview.feedback(row))
        add("3", outcome = "clarified")
        assertTrue("нет сопоставимого" in TaskReview.feedback(row))
        add("3", model = "B")
        assertTrue("нет сопоставимого" in TaskReview.feedback(row))
        add("3")
        assertTrue("шаг без результата" in TaskReview.feedback(row))
        add("4")
        assertNull(choose())
        add("5")
        assertEquals("memory", choose())
        assertEquals("", TaskReview.feedback(row.put("id", "4")))
    }
}
