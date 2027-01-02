package com.uroboros.will.forge

import com.uroboros.will.tasks.ChatTaskPlan
import com.uroboros.will.tasks.ForgeDialogue
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class BoundaryProbeTest {
    private val request = "Напиши функцию по примерам: 2 → 50, 4 → 64, 12 → 120"
    private val trained = SequenceReview.Library().also { checkNotNull(it.snapshot { true }) }

    @After fun reset() = SequenceReview.install(SequenceReview.Library())

    @Test fun oneAnswerIsStillEnoughAndAdditionalAnswersCannotRewriteTheExamples() {
        SequenceReview.install(trained)
        val chat = ForgeDialogue()
        fun receive(text: String) = checkNotNull(ChatTaskPlan.receiveForge(chat, text, ChatTaskPlan.forgeBuildRequest(text)))
        val offer = receive(request)
        assertTrue(offer.message, "числа -7" in offer.message && "10000, -10000" in offer.message)
        assertFalse("70036" in offer.message)
        val single = checkNotNull(receive("-13").task)
        val singleSpec = checkNotNull(TaskExamples.parse(single))
        assertEquals(1, singleSpec.controlCount)
        receive(request)
        for (invalid in listOf("10000 → 70036", "-7 → -13, -7 → 99", "-7 → -13, 4 → 64",
            "-7 → -13, 10001 → 70043", "-7 → -13, 10000 → 9999999999")) {
            assertNull(receive(invalid).task)
            assertTrue(chat.active)
        }
        val triple = checkNotNull(receive("-10000 → -69964, -7 → -13, 10000 → 70036").task)
        val closed = checkNotNull(TaskExamples.parse(triple))
        assertEquals(3, closed.controlCount)
        assertEquals(singleSpec.prompt, closed.prompt)
        assertFalse(chat.active)
        receive(request)
        val two = checkNotNull(receive("−7 → −13, 10000 → 500").task)
        assertEquals(2, TaskExamples.parse(two)?.controlCount)
        receive(request)
        assertNull(receive("Отмена").task)
        assertFalse(chat.active)
        assertNull(chat.receive("-7 → -13, 10000 → 500", false))
    }

    @Test fun directionsComeFromTheSurveyAndRespectAvailableInputsAndBudget() {
        val history = checkNotNull(trained.snapshot { true })
        val restored = SequenceReview.Library(history)
        assertEquals(history, restored.snapshot { true })
        assertEquals(BoundaryProbe.Rule.ACROSS, restored.controlRule())
        SequenceReview.install(restored)
        fun make(inputs: List<Int>, a: Int = 7) = inputs.map { IntExamples.Case(it, a * it + 36) }
        fun search(rows: List<IntExamples.Case>) = checkNotNull(ExampleSearch.from(
            IntExamples.Spec("Напиши функцию по примерам", "", rows, emptyList())))
        val rows = make(listOf(2, 4, 12))
        val found = search(rows)
        val points = listOf(10000, -10000)
        assertEquals(points, BoundaryProbe.extra(found, rows, -7))
        assertEquals(points, BoundaryProbe.extra(found, rows.reversed(), -7))
        val neg = make(listOf(-25, -22, -15), -11)
        assertEquals(points.reversed(), BoundaryProbe.extra(search(neg), neg, -7))
        val occupied = make(listOf(-7, 4, 12))
        assertEquals(-6, BoundaryProbe.first(occupied))
        assertTrue(BoundaryProbe.extra(search(occupied), occupied, -7).isEmpty())
        fun remaining(n: Int) = found.copy(extraCost = found.extraCost + 43 - found.spent - n)
        assertTrue(BoundaryProbe.extra(remaining(2), rows, -7).isEmpty())
        assertEquals(points.take(1), BoundaryProbe.extra(remaining(3), rows, -7))
        assertEquals(points, BoundaryProbe.extra(remaining(6), rows, -7))
        assertTrue(BoundaryProbe.extra(found.copy(construction = null), rows, -7).isEmpty())
        val ten = make((10..28 step 2).toList())
        assertEquals(1, BoundaryProbe.extra(search(ten), ten, -7).size)
        val eleven = ten + IntExamples.Case(30, 246)
        assertTrue(BoundaryProbe.extra(search(eleven), eleven, -7).isEmpty())
        val huge = make(listOf(2, 4, 2100000), 999)
        assertNotNull(search(huge).construction)
        assertTrue(BoundaryProbe.extra(search(huge), huge, -7).isEmpty())
        val narrowed = make(listOf(2, 4, 500000), 999)
        assertEquals(listOf(1000000, -1000000), BoundaryProbe.extra(search(narrowed), narrowed, -7))
        SequenceReview.install(SequenceReview.Library())
        assertTrue(BoundaryProbe.extra(found, rows, -7).isEmpty())
    }
}
