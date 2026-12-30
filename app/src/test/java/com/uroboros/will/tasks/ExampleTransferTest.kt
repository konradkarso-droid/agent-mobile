package com.uroboros.will.tasks

import com.uroboros.memory.nav.SemanticFeatures
import com.uroboros.memory.nav.TestVerbs
import com.uroboros.will.forge.ApplicationModules
import com.uroboros.will.forge.ApplicationPlan
import com.uroboros.will.forge.Calculation
import com.uroboros.will.forge.ChecklistGraph
import com.uroboros.will.forge.ExampleFields
import com.uroboros.will.forge.ExampleReview
import com.uroboros.will.forge.ExpenseProject
import org.junit.Assert.*
import org.junit.Test

class ExampleTransferTest {
    private val stock = "Создай приложение для учёта материалов, приход и списание, запрет ухода в минус"
    private val buy = "Создай приложение для расчёта стоимости покупки по цене и количеству"
    private val trip = "Создай приложение для расчёта расстояния по скорости и времени"

    private fun ForgeDialogue.say(text: String): String {
        val reply = requireNotNull(ChatTaskPlan.receiveForge(this, text, ChatTaskPlan.forgeBuildRequest(text)))
        assertNull(reply.task)
        assertNull(reply.project)
        assertNull(reply.selected)
        return reply.message
    }

    private fun blocked(goal: String, sample: String): String {
        val plan = ApplicationPlan.design(goal, sample, ProjectWords())
        assertNull(sample, plan.example)
        assertNull(plan.modules.acceptance.example)
        assertNull(ExpenseProject.from(plan))
        assertTrue(ChecklistGraph.readyMachine(plan.graph).isEmpty())
        return ChecklistGraph.questions(plan.graph).single()
    }

    @Test fun isolatedPlannerWorksWithDigitsWithoutLoadingAgentDictionaries() {
        val sample = "было 8, завезли 3, списано 1, осталось 10"
        assertEquals(sample, ApplicationPlan.design(stock, sample).example)
        assertNull(ApplicationPlan.design(stock, sample.replace("8", "восемь")).example)
        assertNotNull(ExpenseProject.from(ApplicationPlan.design("Сделай приложение для учёта расходов на Android")))
    }

    @Test fun fourPreviouslyLostFormsAndTheirCounterexamples() {
        for (prefix in listOf("19 + 42 − 13 = ", "пришло 42, было 19, списано 13, осталось ",
            "было 19, завезли 42, списано 13, осталось ",
            "было девятнадцать, пришло сорок два, списали тринадцать, осталось ")) {
            val sample = "Например, " + prefix + "48"
            assertEquals(sample, ApplicationPlan.design(stock, sample, ProjectWords()).example)
            assertTrue(prefix, "19 + 42 − 13 = 48" in blocked(stock, prefix + "74"))
        }
        val chat = ForgeDialogue()
        chat.say(stock)
        assertTrue(" = 48" in chat.say("19+42-13=74"))
        assertTrue("Твой пример" in chat.say("Осталось сорок восемь"))
        assertFalse(chat.active)
    }

    @Test fun roleOrderDoesNotRewriteHistoryOrLoseCorrections() {
        assertTrue("раньше" in blocked(stock, "было 2, списали 9, пришло 12, осталось 5"))
        val chat = ForgeDialogue()
        chat.say(stock)
        assertTrue(" = 5" in chat.say("Остаток 1, поступило 12, было 2, списали 9"))
        val end = chat.say("Итог 5").substringAfter("Твой пример для проверки")
        assertTrue("списали 9" in end && "остаток 1" !in end)
        assertFalse(chat.active)
    }

    @Test fun dictionaryOnlyExtendsKnownCompletedEvents() {
        val labels = Calculation.STOCK.labels
        val dictionary = ProjectWords(TestVerbs.lemmas, null)
        assertNull(ExampleFields.field("привезла 20", labels, null))
        assertEquals(ExampleFields.Role.IN, ExampleFields.field("привезла 20", labels, dictionary)?.role)
        assertEquals(ExampleFields.Role.OUT, ExampleFields.field("списала 20", labels, dictionary)?.role)
        for (term in listOf("привезут", "привезти", "вывезли", "не привезла"))
            assertNull(term, ExampleFields.field("$term 20", labels, dictionary))
    }

    @Test fun semanticSimilarityCanOnlyProposeAQuestion() {
        val semantic = SemanticFeatures(TestVerbs.vectors, TestVerbs.lemmas)
        val sample = "было 2, вывезли 11, списали 7, осталось 6"
        val review = requireNotNull(ExampleReview.review("учет материалов", sample, ProjectWords(TestVerbs.lemmas, semantic)))
        assertTrue("приход или списание" in requireNotNull(review.question))
        assertNull(review.challenge)
        assertNull(review.answer("да"))
        assertNull(ApplicationPlan.design(stock, sample, ProjectWords()).example)
        assertNull(ApplicationPlan.design(stock, requireNotNull(review.answer("списание"))).example)
        val clarified = requireNotNull(review.answer("приход"))
        assertEquals(clarified, ApplicationPlan.design(stock, clarified).example)
    }

    @Test fun numberGrammarAndUnitsCannotDiscardAQualifier() {
        for (value in listOf("двадцать ноль", "пять пять", "две 5", "сорок - два", "семь или восемь",
            "двадцать одиннадцать", "0.5", "-3", "2 кг", "около трёх", "2 и 3"))
            blocked(buy, "цена 25, количество $value, стоимость 50")
        for (value in listOf("19++42-13=48", "19+42-13=48 или 47", "19-13+42=48",
            "19+42-13=48+1", "19+42-13=48 кг", "19+42-13=48, затем списать 1"))
            blocked(stock, value)
        blocked(trip, "скорость 6 м/с, время 2 ч, расстояние 12 км")
        blocked(trip, "скорость 6 км/ч, время 2 мин, расстояние 12 км")
        blocked(buy, "цена 4 руб, количество 5, путь 20 км")
    }

    @Test fun productChecksDivisionRemainderZeroAndOverflow() {
        for (goal in listOf(buy, trip)) {
            for ((x, y) in listOf(0 to 8, 24 to 0, 0 to 0, 999 to 12, 72 to 15)) {
                val example = "$x × $y = ${x * y}"
                assertEquals(example, ApplicationPlan.design(goal, example).example)
                assertTrue(example in blocked(goal, "$x * $y = ${x * y + 1}"))
            }
            assertTrue("100000000000000000000" in blocked(goal, "10000000000 * 10000000000 = 0"))
        }
    }

    @Test fun shortFollowupIsScopedToTheCurrentField() {
        val chat = ForgeDialogue()
        chat.say(trip)
        assertTrue("время" in chat.say("Например, скорость 47 км/ч, путь 141 км"))
        assertTrue("Твой пример" in chat.say("Три"))
        assertFalse(chat.active)
        chat.say(buy)
        assertTrue(" = 160" in chat.say("Количество 8 шт, цена 20 руб, стоимость 161 руб"))
        assertTrue("Твой пример" in chat.say("Стоимость 160 руб"))
        assertFalse(chat.active)
        chat.say(buy)
        chat.say("Например, цена 14, итог 56")
        chat.say("Отмена")
        assertFalse(chat.active)
        assertNull(ChatTaskPlan.receiveForge(chat, "4", false))
    }

    @Test fun verifiedArithmeticOnlyOpensThePlan() {
        val plan = ApplicationPlan.design("$buy с сохранением на Android без сети, например, цена 32, количество 6, итог 192")
        assertEquals(ApplicationModules.Data.COST, plan.modules.acceptance.value)
        assertNotNull(plan.example)
        assertNull(ExpenseProject.from(plan))
        assertTrue(plan.graph.items.none { it.closed || it.evidence != null })
        assertEquals(listOf("logic"), plan.graph.byId.getValue("store").depends)
        assertTrue("Отключить сеть" in plan.steps.getValue("check"))
        assertEquals(ApplicationModules.Data.DISTANCE, ApplicationPlan.design(trip).modules.acceptance.value)
        for (other in listOf("$buy со скидкой", "$trip с ускорением", "Создай приложение для заметок",
            "Создай приложение для учёта расходов", "Создай приложение для расчёта времени по скорости"))
            assertNull(other, ApplicationPlan.design(other).review)
    }

    @Test fun linkedRolesAreCheckedBeforeTheTotal() {
        for ((goal, inputs, answer) in listOf(
            Triple(buy, "взяли пятнадцать штук по тридцать четыре рубля", "получилось 510 рублей"),
            Triple(buy, "15 шт купили, 34 руб за штуку", "итог 510 руб"),
            Triple(trip, "ехали пятнадцать часов со скоростью 34 км/ч", "проехали 510 км"),
            Triple(trip, "15 ч ехали, 34 км/ч скорость", "путь 510 км")
        )) {
            val sample = "$inputs, $answer"
            val p = ApplicationPlan.design(goal, sample, ProjectWords())
            assertEquals(sample, sample, p.example)
            assertTrue("34 и 68" in p.describe())
            assertTrue("34 × 15 = 510" in blocked(goal, sample.replace("510", "511")))
            assertNull(ExpenseProject.from(p))
            assertTrue(p.graph.items.none { it.closed || it.evidence != null })
        }
    }

    @Test fun modifiersAreNotLostInLinkedExamples() {
        for (text in listOf("не взяли 3 шт по 9 руб", "3 кг по 9 руб", "3 шт по 9",
            "3 шт по 9 рублей за пару", "3 шт по 9 руб, цена 9 руб", "по 9 руб",
            "3 шт по 9 руб со скидкой", "взяли 3 шт по 9 руб или 6 руб", "3 шт по 9 руб по 1 руб"))
            blocked(buy, "$text, получилось 27 руб")
        for (text in listOf("3 мин со скоростью 9 км/ч", "3 ч со скоростью 9 м/с",
            "ехали 3 ч со скоростью 9", "не ехали 3 ч со скоростью 9 км/ч",
            "ехали 3 ч со скоростью до 9 км/ч", "ехали 3 ч со скоростью 9 км/ч с остановкой"))
            blocked(trip, "$text, проехали 27 км")
    }

    @Test fun correctionsAndNewExamplesReplaceOnlyTheirOwnData() {
        val chat = ForgeDialogue()
        chat.say(buy)
        assertTrue("34 × 15 = 510" in chat.say("Например, взяли 15 штук по 34 рубля, получилось 511 рублей"))
        assertTrue("Твой пример" in chat.say("Итог 510 руб"))
        assertFalse(chat.active)
        chat.say(trip)
        chat.say("Например, скорость 93, время 4, итог 0")
        val sample = "ехали 11 часов со скоростью 24 км/ч, проехали 264 км"
        val plan = chat.say(sample)
        assertTrue(plan, sample in plan)
        assertFalse("93" in plan)
        assertFalse(chat.active)
    }
}
