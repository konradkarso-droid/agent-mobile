package com.uroboros.will.forge

import com.uroboros.will.forge.ApplicationModules.Data
import com.uroboros.will.forge.ApplicationModules.Part
import com.uroboros.will.tasks.ChatTaskPlan
import com.uroboros.will.tasks.ForgeDialogue
import org.junit.Assert.*
import org.junit.Test

class ApplicationModulesTest {
    private val request = "Сделай приложение для телефона на Python и Kotlin для учёта расходов с диаграммой без интернета"
    private val plan = ApplicationPlan.design(request).modules
    private val ids = listOf("input", "store", "logic", "chart", "result", "check")
    private val versions = ids.associateWith { "v1" }

    @Test fun dialogueShowsProposedContractsWithoutRunningAnything() {
        val reply = requireNotNull(ChatTaskPlan.receiveForge(ForgeDialogue(), request, ChatTaskPlan.forgeBuildRequest(request)))
        assertNull(reply.task)
        assertTrue(reply.message.contains("Подсчёт · Python · суммы расходов → итог"))
        assertTrue(reply.message.contains("Вывод · Kotlin · итог и диаграмма → экран"))
        assertTrue(reply.message.contains("стыке языков"))
        assertEquals(ids, plan.order.map { it.id })
        assertTrue(plan.acceptance.offline)
        assertTrue(plan.graph.items.none { it.closed })
    }

    @Test fun dataAndAcceptanceMustMeetEvenWithPermutedParts() {
        val order = plan.order
        fun connected(parts: List<Part>) = ApplicationModules.connect(parts, plan.acceptance)
        assertNotNull(connected(order.reversed()))
        assertNull(connected(order + order.first()))
        assertNull(connected(order.filter { it.id != "input" }))
        assertNull(connected(order.map { if (it.id == "logic") it.copy(output = Data.RECORDS) else it }))
        assertNull(connected(order.map {
            if (it.id == "store") it.copy(inputs = mapOf("store" to Data.AMOUNTS)) else it
        }))
        assertNull(connected(order + order[2].copy(id = "unused")))
        // Ветка и ссылка исчезли вместе. Остальные связи корректны, но заказ не выполнен.
        assertNull(connected(order.filter { it.id != "chart" }.map {
            if (it.id == "result") it.copy(inputs = it.inputs - "chart") else it
        }))
    }

    @Test fun earlierEvidenceIsReusedOnlyOnIndependentBranches() {
        val run = ApplicationModules.Run(plan)
        fun checks(revisions: Map<String, String>): List<String> {
            val called = mutableListOf<String>()
            run.verify(revisions) { called += it.id; "проверка ${it.id} ${revisions[it.id]}" }
            return called
        }
        assertEquals(ids, checks(versions))
        assertTrue(checks(versions).isEmpty())
        val update = versions + ("chart" to "v2")
        assertEquals(listOf("chart", "result", "check"), checks(update))
        assertEquals("проверка logic v1", run.state.byId.getValue("logic").evidence)
        assertEquals(ids.drop(1), checks(update + ("store" to "v2")))
        assertTrue(run.state.items.all { it.closed })
    }

    @Test fun everyCombinationOfEditsAgreesWithIndependentDependencyList() {
        val impacted = listOf(ids, ids.drop(1), listOf("logic", "result", "check"),
            listOf("chart", "result", "check"), listOf("result", "check"), listOf("check"))
        for (mask in 0 until (1 shl ids.size)) {
            val run = ApplicationModules.Run(plan)
            run.verify(versions) { "до" }
            val edits = ids.indices.filter { (mask and (1 shl it)) != 0 }
            val calls = mutableListOf<String>()
            run.verify(versions + edits.associate { ids[it] to "v2" }) { calls += it.id; "после" }
            val expected = edits.flatMap { impacted[it] }.toSet()
            assertEquals("правки $edits", ids.filter { it in expected }, calls)
        }
    }

    @Test fun failureOrMissingPartBlocksDependentsAndCanBeRetried() {
        val run = ApplicationModules.Run(plan)
        run.verify(versions) { "до" }
        run.verify(versions - "logic") { fail(it.id); null }
        for (id in listOf("logic", "result", "check")) assertNull(run.state.byId.getValue(id).evidence)
        run.verify(versions) { assertEquals("logic", it.id); " " }
        assertTrue(run.state.byId.getValue("chart").closed)
        assertFalse(run.state.byId.getValue("check").closed)
        run.verify(versions) { "повтор" }
        assertTrue(run.state.byId.getValue("check").closed)
        assertThrows(IllegalStateException::class.java) {
            run.verify(versions + ("input" to "v3")) { error("остановка") }
        }
        assertTrue(run.state.items.none { it.closed })
    }

    @Test fun noExampleMeansNoAcceptanceEvenWithAllLocalChecks() {
        val notes = ApplicationPlan.design("Хочу приложение для заметок на Android").modules
        assertTrue(notes.order.none { it.id == "chart" })
        val run = ApplicationModules.Run(notes)
        run.verify(notes.order.associate { it.id to "v1" }) { assertNotEquals("check", it.id); "готово" }
        assertFalse(run.state.byId.getValue("check").closed)
        val simple = ApplicationPlan.design("Хочу приложение без сохранения на Python", "Ввожу 2, вижу 4").modules
        assertEquals("Ввожу 2, вижу 4", simple.acceptance.example)
        assertTrue(simple.order.none { it.id == "store" || it.language == "Kotlin" })
    }
}
