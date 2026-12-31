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

    @Test fun failedAttemptAndCompletedIssueAreDifferentEvents() {
        val chat = ForgeDialogue()
        chat.plan(goal)
        val question = chat.plan("Например, было 9, попытались списать 11, пришло 8, осталось 6")
        assertTrue(question, "9 − 0 (отказ списать 11) + 8 = 17" in question)
        assertFalse("Твой пример" in question)
        val corrected = chat.plan("Осталось 17")
        assertTrue(corrected, "попытались списать 11, пришло 8, Осталось 17" in corrected)
        assertFalse(chat.active)
        val reversed = "Было 9, пришло 8, попытались списать 11, осталось 6"
        assertEquals(reversed, ApplicationPlan.design(goal, reversed).example)
        for (total in listOf(6, 17)) {
            val p = ApplicationPlan.design(goal, "Было 9, списали 11, пришло 8, осталось $total")
            assertNull(p.example)
            assertTrue(ChecklistGraph.readyMachine(p.graph).isEmpty())
            assertTrue("раньше" in p.describe())
        }
        val open = goal.replace("запрет ухода в минус", "")
        assertNull(ApplicationPlan.design(open, "Было 9, попытались списать 11, пришло 8, осталось 17").example)
    }

    @Test fun repeatedOperationNeedsAnExplicitTransition() {
        val chat = ForgeDialogue()
        chat.plan(goal)
        val sample = "Например, выдали 9, затем пришло 8, затем списали 3, осталось 5"
        assertTrue("до списания" in chat.plan(sample))
        val answer = chat.plan("9")
        assertTrue(answer, "Твой пример" in answer && "выдали 9, затем пришло 8, затем списали 3" in answer)
        assertFalse(chat.active)
        for (line in listOf(
            "Было 9, пришло 3, пришло 3, выдали 2, осталось 13",
            "Было 9, выдали 2, выдали 2, пришло 3, осталось 8",
            "Было 9, пришло 3, затем было 3, списали 2, осталось 10",
            "Было 9, на склад со склада поступило 3, списали 2, осталось 10",
            "Было 9, со склада пришло 3, списали 2, осталось 10",
            "Было 9, на склад выдали 2, поступило 3, осталось 10",
            "Было 9, не выдали 2, поступило 3, осталось 10",
            "Было 9 кг, поступило 8 кг, затем выдали 1 шт, осталось 16 кг",
            "Было 9, отказ в списании 9, поступило 3, осталось 12"
        )) assertNull(line, ApplicationPlan.design(goal, line).example)
    }

    @Test fun boundaryChecksIncludeEveryIntermediateState() {
        for (b in 0..5) for (a in 0..5) for (i in 0..5) for (z in 0..5) {
            val items = MutableList(b) { Unit }
            if (a <= items.size) repeat(a) { items.removeAt(items.lastIndex) }
            repeat(i) { items.add(Unit) }
            if (z <= items.size) repeat(z) { items.removeAt(items.lastIndex) }
            val prefix = "Было $b, попытка списать $a, на склад поступило $i, потом попытка списать $z, итог "
            assertEquals(prefix + items.size, ApplicationPlan.design(goal, prefix + items.size).example)
            assertNull(ApplicationPlan.design(goal, prefix + (items.size + 1)).example)
        }
        val lots = "затем пришло 999999999999999999, ".repeat(10)
        val p = ApplicationPlan.design(goal, "Было 0, пришло 1, ${lots}выдали 1, итог 0")
        assertNull(p.example)
        assertTrue("слишком велик" in p.describe())
    }

    @Test fun movingALabelWithinOneFieldPreservesEventOrder() {
        val chat = ForgeDialogue()
        chat.plan(goal)
        val reversed = "9 шт было, 8 шт получили, 11 шт выдали, остаток 6 шт"
        assertTrue(" = 17" in chat.plan("Например, в наличии 9 шт, попытались списать 11 шт, 8 шт получили, итог 6 шт"))
        assertTrue(reversed in chat.plan(reversed))
        assertFalse(chat.active)
        val words = "сначала было девять штук, восемь штук привезли, одиннадцать штук списали, итог шесть штук"
        assertEquals(words, ApplicationPlan.design(goal, words, ProjectWords()).example)
        for (text in listOf(
            "8 шт получили, в наличии 9 шт, списали 11 шт, итог 6 шт",
            "8 шт получили, сначала было 9 шт, списали 11 шт, итог 6 шт",
            "9 шт было, 8 шт не получили, 11 шт выдали, итог 6 шт",
            "9 шт было, со склада 8 шт получили, 11 шт выдали, итог 6 шт",
            "9 шт было, 11 шт выдали, 8 шт получили, итог 6 шт",
            "9 шт было, 11 шт выдали, 8 шт получили, итог 17 шт",
            "9 шт было, 8 кг получили, 11 шт выдали, итог 6 шт",
            "9 шт было, 8 получили, 11 шт выдали, итог 6 шт"
        )) assertNull(text, ApplicationPlan.design(goal, text).example)
    }

    @Test fun onlyCheckedDesktopExampleCarriesOrderedSteps() {
        val chat = ForgeDialogue()
        assertNull(chat.say(goal)!!.stockExample)
        assertNull(chat.say("Например, было 9 шт, попытались списать 11 шт, пришло 8 шт, осталось 6 шт")!!.stockExample)
        val reply = chat.say("Осталось 17")!!
        val sample = requireNotNull(reply.stockExample)
        assertEquals(9L, sample.initial)
        assertEquals("шт", sample.unit)
        assertEquals(listOf(11L, 8L), sample.steps.map { it.amount })
        assertEquals(listOf(false, true), sample.steps.map { it.incoming })
        assertEquals(listOf(true, false), sample.steps.map { it.refused })
        assertEquals(listOf(9L, 17L), sample.steps.map { it.balance })
        assertNull(reply.task)
        assertNull(reply.project)
        assertFalse(chat.active)
        for (request in listOf(goal.replace("на компьютере", "на телефоне"),
                goal.replace("без сети", "с графиком"), goal + " на Python", goal + " с диаграммой",
                goal.substringBefore(", сохранение"), goal.replace("запрет ухода в минус,", ""))) {
            assertNull(request, ApplicationPlan.design(request, right).stockExample)
        }
        assertNull(ApplicationPlan.design(goal, wrong).stockExample)
        assertNull(ApplicationPlan.design(goal, missing).stockExample)
    }
}
