package com.uroboros.will.tasks

import com.uroboros.will.forge.ApplicationPlan
import com.uroboros.will.forge.ChecklistGraph
import org.junit.Assert.*
import org.junit.Test

class ApplicationPlanTest {
    private val request = "Сделай мне приложение для учёта расходов, с диаграммами и возможностью работать без интернета"

    private fun ForgeDialogue.say(line: String) = ChatTaskPlan.receiveForge(this, line, ChatTaskPlan.forgeBuildRequest(line))

    @Test fun expensePlanHasNoAuthorityOrTestEvidence() {
        val chat = ForgeDialogue { error("Для проекта не нужны фрагменты") }
        chat.askGoal("content://old")
        val reply = requireNotNull(chat.say(request))
        assertNull(reply.task)
        assertNull(reply.selected)
        assertFalse(chat.active)
        for (part in listOf("диаграмму", "после перезапуска", "Отключить сеть", "200", "APK не создан"))
            assertTrue(part, reply.message.contains(part))
        val graph = ApplicationPlan.design(request).graph
        assertTrue(graph.items.all { !it.closed && it.evidence == null })
        assertNull(ChecklistGraph.close(graph, "check", "план"))
        val order = requireNotNull(ChecklistGraph.design(graph))
        assertEquals("check", order.last())
        assertTrue(order.indexOf("logic") < order.indexOf("result"))
        assertTrue("store" in graph.byId.getValue("check").depends)
    }

    @Test fun phoneLanguagesArePreferencesOnly() {
        val mixed = "Пожалуйста, разработай приложение на Котлине и Питоне для телефона без сети"
        val plan = ApplicationPlan.design(mixed)
        assertEquals(ApplicationPlan.Target.ANDROID, plan.target)
        assertEquals(listOf("Kotlin", "Python"), plan.languages)
        assertTrue(plan.offline)
        val reply = requireNotNull(ForgeDialogue().say(mixed))
        assertNull(reply.task)
        assertTrue(reply.message.contains("обмен данными"))
        val python = requireNotNull(ForgeDialogue().say("Мне нужно приложение на Python для Android"))
        assertTrue(python.message.contains("нужна среда"))
        assertFalse(python.message.contains("предлагаю Kotlin"))
        assertFalse(python.message.contains("Отключить сеть"))
        assertTrue(requireNotNull(ForgeDialogue().say("Хочу APK для заметок")).message.contains("предлагаю Kotlin"))
    }

    @Test fun explicitDesktopAndUnknownLanguagesDoNotTurnIntoKotlin() {
        for (name in listOf("Rust", "C++", "Zig")) {
            val reply = requireNotNull(ForgeDialogue().say("Напиши программу на $name для компьютера"))
            assertNull(reply.task)
            assertTrue(reply.message.contains("компьютер"))
            assertTrue(reply.message.contains(name, ignoreCase = true))
            assertFalse(reply.message.contains("Kotlin"))
        }
        val both = ApplicationPlan.design("Хочу приложение для телефона и компьютера на Python без Kotlin")
        assertEquals(ApplicationPlan.Target.BOTH, both.target)
        assertEquals(listOf("Python"), both.languages)
    }

    @Test fun ownerCanSupplyPurposeAndExample() {
        val chat = ForgeDialogue()
        requireNotNull(chat.say("Сделай приложение для Android на Python"))
        assertTrue(chat.active)
        val next = requireNotNull(chat.say("Для заметок без интернета"))
        assertTrue(next.message.contains("перезапуска"))
        val final = requireNotNull(chat.say("Например, записал слово и увидел его после перезапуска"))
        assertTrue(final.message.contains("Твой пример"))
        assertTrue(final.message.contains("Python"))
        assertTrue(final.message.contains("Отключить сеть"))
        assertNull(final.task)
        assertFalse(chat.active)
    }

    @Test fun cancellationAndUnrelatedTurnsDropProject() {
        val chat = ForgeDialogue()
        for (other in listOf("Как дела?", "Например, https://example.org", "Привет", "а".repeat(1601))) {
            requireNotNull(chat.say("Создай приложение для заметок"))
            assertNull(chat.say(other))
            assertFalse(chat.active)
        }
        requireNotNull(chat.say("Создай приложение для заметок"))
        assertNull(requireNotNull(chat.say("Отмена")).task)
        assertFalse(chat.active)
        requireNotNull(chat.say("Создай приложение для заметок"))
        chat.clear()
        assertNull(chat.say("Например, две записи"))
    }

    @Test fun leavesDiscussionAndFunctionOrdersAlone() {
        for (line in listOf("Не делай приложение", "Я не хочу приложение", "Хочу приложение?",
            "Напиши приложение к договору", "«Создай приложение»", "Напиши рассказ про приложение",
            "Если захочу приложение", "Сделай приложение https://example.org", "Хочу приложение " + "х".repeat(1600),
            "Сделай программу тренировок", "Сделай программу, которая удваивает число",
            "Напиши программу на Kotlin, которая удваивает число", "Напиши функцию для приложения на Kotlin")) assertFalse(line, ChatTaskPlan.applicationRequest(line))
        val chat = ForgeDialogue()
        requireNotNull(chat.say("Создай приложение для заметок"))
        val function = requireNotNull(chat.say("Сделай программу, которая удваивает число"))
        assertFalse(function.message.contains("проект"))
    }

    @Test fun optionalResearchDoesNotChangeOfflineAcceptanceOrStartSearch() {
        val line = "Сделай приложение для телефона без интернета и поищи примеры при проектировании"
        val plan = ApplicationPlan.design(line)
        assertTrue(plan.offline)
        assertTrue(plan.researchRequested)
        val reply = requireNotNull(ForgeDialogue().say(line))
        assertTrue(reply.message.contains("Поиск не запускал"))
        assertTrue(reply.message.contains("Отключить сеть"))
        assertNull(reply.task)
        assertFalse(ApplicationPlan.design("Хочу приложение с поиском по заметкам").researchRequested)
        assertFalse(ApplicationPlan.design("Создай приложение и не ищи примеры").researchRequested)
    }

    @Test fun exclusionsDoNotInventFeatures() {
        val plan = ApplicationPlan.design("Хочу приложение для расходов без диаграмм и без сохранения")
        assertFalse(plan.offline)
        assertFalse(plan.describe().contains("перезапуска"))
        assertFalse(plan.steps.getValue("result").contains("диаграмм"))
    }

    @Test fun longerBriefAndPoliteQuestionOnlyStartPlanning() {
        val goal = "Сделай мне приложение для учёта расходов"
        val brief = goal + ". " + "Покажи список по датам и категориям с итогом за месяц. ".repeat(32)
        assertEquals(goal, ChatTaskPlan.projectDiscussion("$goal?"))
        assertEquals(brief.trim(), ChatTaskPlan.projectDiscussion(brief))
        assertNull(ChatTaskPlan.projectDiscussion(brief + "Не делай."))
        assertNull(ChatTaskPlan.projectDiscussion(brief + "https://example.org"))
        assertNull(ChatTaskPlan.projectDiscussion("Хочу приложение?"))
        assertNull(ChatTaskPlan.projectDiscussion("Он сказал «$goal?»"))
        assertFalse(ChatTaskPlan.forgeBuildRequest(brief))
    }
}
