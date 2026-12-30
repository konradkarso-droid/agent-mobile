package com.uroboros.will.tasks

import com.uroboros.will.forge.ApplicationModules
import com.uroboros.will.forge.ApplicationPlan
import com.uroboros.will.forge.ChecklistGraph
import com.uroboros.will.forge.ExpenseProject
import org.junit.Assert.*
import org.junit.Test

class StockReviewTest {
    private val goal = "Создай приложение для учёта материалов на компьютере без сети, " +
        "приход и списание, остаток, запрет ухода в минус, сохранение после перезапуска"
    private val missing = "Например, пришло 12 единиц, списано 5, остаток 17"
    private val wrong = "Например, было 0, пришло 12, списано 5, осталось 17"
    private val right = wrong.replace("17", "7")
    private fun ForgeDialogue.say(text: String) =
        ChatTaskPlan.receiveForge(this, text, ChatTaskPlan.forgeBuildRequest(text))
    private fun ForgeDialogue.plan(text: String) = requireNotNull(say(text)).also {
        assertNull(it.project)
        assertNull(it.selected)
        assertNull(it.task)
    }.message

    @Test fun noApprovalOrMachineCheckWhileTheExampleIsDisputed() {
        for (sample in listOf(null, missing, wrong, "Например, остаток 7")) {
            val p = ApplicationPlan.design(goal, sample)
            assertNull(p.modules.acceptance.example)
            assertNull(p.example)
            assertNull(p.proposed)
            assertEquals(1, ChecklistGraph.questions(p.graph).size)
            assertTrue(ChecklistGraph.readyMachine(p.graph).isEmpty())
            assertFalse("Твой пример" in p.describe())
            val run = ApplicationModules.Run(p.modules)
            run.verify(p.steps.keys.associateWith { "v1" }) { error("Рано проверять") }
            assertTrue(run.state.items.none { it.closed })
        }
    }

    @Test fun missingOpeningIsNotAssumedToBeZero() {
        for (answer in listOf("10", "Было 10", "В начале 10.")) {
            val chat = ForgeDialogue()
            chat.plan(goal)
            val question = chat.plan(missing)
            assertTrue("Сколько было" in question)
            assertEquals(1, question.count { it == '?' })
            assertTrue(chat.active)
            val result = chat.plan(answer)
            assertTrue(result, "Твой пример" in result && "10" in result && "остаток 17" in result)
            assertFalse(chat.active)
        }
    }

    @Test fun conflictCanBeReplacedInOneTurnEvenWithAnInlineExample() {
        for (inline in listOf(false, true)) {
            val chat = ForgeDialogue()
            val conflict = if (inline) chat.plan("$goal, $wrong") else {
                chat.plan(goal)
                chat.plan(missing)
                chat.plan("0")
            }
            assertTrue(conflict, "0 + 12 − 5 = 7" in conflict)
            assertTrue(chat.active)
            assertEquals(1, conflict.count { it == '?' })
            val plan = chat.plan(right)
            assertTrue("Твой пример" in plan && "17" !in plan)
            assertFalse(chat.active)
        }
    }

    @Test fun correctionAndIndependentBoundaryProbeDoNotBecomeTestEvidence() {
        val chat = ForgeDialogue()
        chat.plan("$goal, $wrong")
        val plan = chat.plan("Осталось 7")
        assertTrue(plan, "При остатке 7 запросить списание 8" in plan)
        assertFalse("17" in plan)
        assertFalse(chat.active)
        val zero = ApplicationPlan.design(goal, "Было 0, пришло 4, списано 4, осталось 0")
        assertTrue("При остатке 1 запросить списание 2" in zero.steps.getValue("check"))
        assertTrue(zero.graph.items.none { it.closed || it.evidence != null })
    }

    @Test fun stockIsNotAnExpenseArchiveAndStorageDependsOnTheDecision() {
        val request = goal.replace("учёта материалов", "учёта расходов материалов")
            .replace("на компьютере", "на Android")
        val plan = ApplicationPlan.design(request, right)
        assertNull(ExpenseProject.from(plan))
        assertEquals(ApplicationModules.Data.BALANCE, plan.modules.acceptance.value)
        assertEquals(listOf("logic"), plan.graph.byId.getValue("store").depends)
        assertEquals(listOf("input"), plan.graph.byId.getValue("logic").depends)
        assertTrue(plan.graph.items.none { it.closed })
        assertTrue("отказать до записи" in plan.steps.getValue("logic"))
        assertTrue("перезапуска" in plan.steps.getValue("store"))
        assertTrue("Отключить сеть" in plan.steps.getValue("check"))
        assertEquals(right, plan.modules.acceptance.example)
        assertFalse("store" in ApplicationPlan.design(request.substringBefore(", сохранение"), right).steps)
        assertNotNull(ExpenseProject.from(ApplicationPlan.design("Сделай приложение для учёта расходов на Android")))
        assertNull(ApplicationPlan.design("Сделай приложение для заметок", wrong).review)
    }

    @Test fun refusedOperationCannotChangeTheBalance() {
        val denied = "Было 0, поступило 17, попытались списать 18, осталось 17"
        for (rule in listOf("запрет ухода в минус", "не допускай ухода в минус", "запрещать уход в минус")) {
            val task = goal.replace("запрет ухода в минус", rule)
            fun accepted(text: String) = ApplicationPlan.design(task, text).example
            assertEquals(denied, accepted(denied))
            assertNull(accepted(denied.replace("осталось 17", "осталось 0")))
            assertNull(accepted(denied.replace("попытались списать", "списано")))
            assertNull(accepted("Было 3, пришло 1, отказ в списании 4, осталось 4"))
            assertNotNull(accepted("Было 3, пришло 1, списано 4, осталось 0"))
        }
        val open = ApplicationPlan.design(goal.replace("запрет ухода в минус", ""), denied)
        assertNull(open.example)
        assertFalse("отказать до записи" in open.steps.getValue("logic"))
    }

    @Test fun malformedOrAmbiguousQuantitiesAreNeverCertified() {
        for (value in listOf("-12", "−12", "12,5", "12.5", "12 кг", "12 винтов", "12 или 18",
            "12, пришло 0", "12.12.2026", "9999999999999999999", "не было 12")) {
            val sample = "Было 0 шт, пришло $value, списано 5, осталось 7"
            assertNull(value, ApplicationPlan.design(goal, sample).example)
        }
        assertNull(ApplicationPlan.design(goal, "Было 1, списано 1, пришло 5, остаток 5").example)
        assertNull(ApplicationPlan.design(goal, "Было 1, пришло 1, пришло 1, осталось 1").example)
    }

    @Test fun cancellationAndUnrelatedSpeechDiscardTheQuestion() {
        val chat = ForgeDialogue()
        for (other in listOf("Отмена", "Да", "Привет", "Как дела?", "https://example.org")) {
            chat.plan(goal)
            chat.plan(missing)
            assertNull(chat.say(other)?.project)
            assertFalse(chat.active)
            assertNull(chat.say("10"))
        }
        chat.plan(goal)
        chat.plan(missing)
        assertFalse("остаток" in chat.plan("Создай приложение для заметок на компьютере"))
        assertNull(chat.say("10"))
    }
}
