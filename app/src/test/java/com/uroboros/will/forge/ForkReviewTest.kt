package com.uroboros.will.forge

import com.uroboros.will.forge.ForkReview.Mode
import com.uroboros.will.tasks.ChatTaskPlan
import com.uroboros.will.tasks.ForgeDialogue
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class ForkReviewTest {
    private val request = "Создай функцию, прибавь 36 в два шага"
    private val choices = ". Варианты: 18+18 или 12+24"
    private val history = ". Прежний выбор: 4+8 вместо 5+7, 6+12 вместо 9+9, 8+16 вместо 7+17, 9+18 вместо 16+11"
    private val normal = (1..9).toList()

    private fun sum(a: Int, b: Int) = checkNotNull(ForkReview.sum(a, b))
    private fun chat(text: String, dialogue: ForgeDialogue = ForgeDialogue()): ForgeDialogue.Reply {
        assertTrue(text, ChatTaskPlan.forgeBuildRequest(text))
        return checkNotNull(ChatTaskPlan.receiveForge(dialogue, text, true))
    }

    private fun ordered(pass: ChecklistGraph.Graph, expected: List<Int>) {
        assertEquals(expected, ChecklistGraph.design(pass)?.map { it.toInt() })
        assertTrue(pass.items.all { it.closed && !it.evidence.isNullOrBlank() })
        assertTrue(pass.items.first().depends.isEmpty())
        pass.items.zipWithNext { a, b -> assertEquals(listOf(a.id), b.depends) }
    }

    @Test fun orderAndRecheckOfActualProposal() {
        val both = checkNotNull(ForkRequest.review(request + choices))
        assertEquals(2, both.passes.size)
        ordered(both.passes.first(), listOf(3, 1, 2, 4, 5, 6, 7, 8, 9))
        assertEquals("Подходят 2 из 2", both.passes.first().byId["3"]?.evidence)
        ordered(both.passes.last(), normal)
        assertEquals("Подходят 1 из 1", both.passes.last().byId["3"]?.evidence)
        val learned = checkNotNull(ForkRequest.review(request + choices + history))
        ordered(learned.passes.first(), listOf(9) + (1..8))
        ordered(learned.passes.last(), normal)
        assertTrue(learned.message, learned.message.contains("Оба варианта"))
        assertEquals(1, learned.hint?.option)
        assertEquals(0, ForkRequest.review(request + ". Варианты: 12+24 или 18+18" + history)?.hint?.option)
        assertEquals(both.proposal?.code, learned.proposal?.code)
    }

    @Test fun constraintsCanKillBothBranchesAndProduceAnother() {
        val reply = chat("$request, сначала 17$choices$history")
        assertTrue(reply.message, "другое разложение" in reply.message)
        val task = checkNotNull(reply.task)
        assertFalse("вместо" in task)
        val id = ForgeAdmission.TASK_ORDER
        val root = listOf(File("."), File("..")).first { File(it, "CHECKLIST.md").isFile }
        val assets = mapOf("revision" to "a".repeat(40),
            "CHECKLIST.md" to File(root, "CHECKLIST.md").readText(),
            "$id.md" to File(root, "docs/orders/$id.md").readText(),
            "audit.map" to """"util/TextFold.kt":"L1",""")
        val admission = ForgeAdmission.read(id, null, task, assets::getValue)
        assertTrue(admission.localFirst)
        assertEquals(sum(17, 19).description, admission.localSteps)
        val spec = checkNotNull(admission.spec)
        val code = checkNotNull(FirstDraft.create(spec))
        assertEquals(sum(17, 19).code, code)
        assertEquals(1, spec.check(code, hidden = true)?.matched)
        assertNull(chat("$request, сначала -999").task)
        assertNotNull(chat("$request, сначала 40").task)
    }

    @Test fun matchingOutputAloneIsNotEnough() {
        val goal = ForkReview.Goal(Mode.CREATE, 36)
        val bad = listOf(checkNotNull(IntChain.segment("прибавить 36")), sum(12, 23))
        val result = ForkReview.decide(goal, bad)
        assertEquals("Подходят 0 из 2", result.passes.first().byId["3"]?.evidence)
        assertEquals(sum(18, 18).code, result.proposal?.code)
        assertFalse(ForkReview.verify(goal, bad.first(), bad.first().code))
        assertFalse(ForkReview.verify(goal, sum(18, 18), sum(12, 24).code))
        assertTrue(ForkReview.verify(goal, sum(18, 18), sum(18, 18).code))
    }

    @Test fun fourModesAndUnknownGoal() {
        val end = ", прибавить 36 за два шага$choices"
        assertNotNull(chat("Напиши функцию$end").task)
        val rebuild = chat("Восстанови поведение функции$end")
        assertNotNull(rebuild.task)
        assertTrue("неизвестен" in rebuild.message)
        val exact = chat("Восстанови исходник функции$end")
        assertNull(exact.task)
        assertTrue("копия" in exact.message)
        val question = chat("Восстанови функцию$end")
        assertNull(question.task)
        assertTrue(question.message.endsWith("?"))
        val read = chat("Разбери код: fun f(n: Int): Int = n * 2 + 1")
        assertNull(read.task)
        assertTrue(read.message, "1 → 3" in read.message)
        assertTrue("Не смог" in chat("Разбери код: fun f(n: Int): Int = other(n)").message)
        assertNull(chat("Разбери функцию$end").task)
    }

    @Test fun noSilentLossOfConstraintsOrReplacementOfFile() {
        val dialogue = ForgeDialogue()
        dialogue.askGoal("content://chosen")
        assertNull(chat(request, dialogue).task)
        assertFalse(dialogue.active)
        for (tail in listOf(", но не больше 10", ". Варианты: 18+18 или 12+24 или 9+27",
            ". Прежний выбор: 2+3 вместо 4+1", " и запусти", ". Варианты: 2+3 или 4+5 с проверкой"))
            assertNull(tail, chat(request + tail).task)
        for (text in listOf("Кузница, почему в два шага", "Он просил: $request", "Не надо. $request", "Удвой, затем прибавь 3",
            "Если $request", "Создай функцию, удвой число", "Разбери рассказ про два шага"))
            assertNull(text, ForkRequest.review(text))
        assertFalse(ChatTaskPlan.forgeBuildRequest("Можно ли прибавить 36 в два шага?"))
    }

    @Test fun preferenceIsScopedAndMayAbstain() {
        val target = listOf(sum(18, 18), sum(12, 24))
        val rows = (2..7).map { StepPreference.Choice(sum(it, it * 2), sum(it + 1, it * 2 - 1)) }
        assertNull(StepPreference.suggest(rows, target)?.option)
        assertNull(StepPreference.suggest(rows, target, 50))
        assertNull(StepPreference.suggest(rows + rows.first(), target))
        assertNull(StepPreference.suggest(rows, listOf(rows.first().kept, rows.first().declined)))
        assertNull(StepPreference.suggest(rows, listOf(target.first(), sum(12, 25))))
        assertNull(StepPreference.suggest(rows.take(2), target))
        val corrected = (2..10).map {
            StepPreference.Choice(sum(it, it * 2 + 7), sum(it + it % 4 + 1, it * 2 + 6 - it % 4))
        }
        assertEquals(1, StepPreference.suggest(corrected.reversed(), listOf(sum(21, 22), sum(12, 31)))?.option)
    }

    @Test fun impossibleConditionAndCoverage() {
        var proposals = 0
        var questions = 0
        for (total in 2..101) {
            val text = "Кузница, прибавь $total за два шага поровну"
            val reply = chat(text)
            val task = reply.task
            if (total % 2 == 0) {
                val chain = checkNotNull(IntChain.parse(checkNotNull(task).substringBefore('\n')))
                assertEquals(listOf(total / 2, total / 2), chain.steps.map { it.n })
                proposals++
            } else {
                assertNull(task)
                assertTrue("Нечётную" in reply.message)
                questions++
            }
        }
        assertEquals(50, proposals)
        assertEquals(50, questions)
        assertNull(chat("$request поровну, сначала 17").task)
    }

    @Test fun materialForHintIsMeasuredSeparatelyFromSuccess() {
        var eligible = 0
        var advised = 0
        for (x in 11..30) {
            val goal = ForkReview.Goal(Mode.CREATE, 3 * x)
            val inputs = listOf(sum(x, 2 * x), sum(2 * x, x))
            val examples = listOf(4, 6, 8, 9).zip(listOf(5, 9, 7, 16)).map { (a, b) ->
                StepPreference.Choice(sum(a, a * 2), sum(b, a * 3 - b))
            }
            for (labels in listOf(examples, emptyList())) {
                val result = ForkReview.decide(goal, inputs, labels)
                if (result.hint != null) eligible++
                if (result.hint?.option != null) {
                    assertEquals(0, result.hint.option)
                    advised++
                }
                assertNotNull(result.proposal)
            }
        }
        assertEquals(20, eligible)
        assertEquals(20, advised)
    }

    @Test fun changingSignMayReverseThePreferenceWithoutChangingTheArithmetic() {
        val history = listOf(4, 6, 8, 9).zip(listOf(5, 9, 7, 16)).map { (a, b) ->
            StepPreference.Choice(sum(a, a * 2), sum(b, a * 3 - b))
        }
        val switched = history.map { row ->
            fun flip(chain: IntChain) = sum(-chain.steps[0].n, -chain.steps[1].n)
            StepPreference.Choice(flip(row.declined), flip(row.kept))
        }
        val options = listOf(sum(-12, -24), sum(-18, -18))
        assertNull(StepPreference.suggest(history, options))
        assertNull(StepPreference.suggest(history + switched.take(2), options))
        val mixed = history + switched.take(3)
        assertEquals(1, StepPreference.suggest(mixed, options)?.option)
        assertEquals(0, StepPreference.suggest(mixed, listOf(sum(12, 24), sum(18, 18)))?.option)
        val decision = ForkReview.decide(ForkReview.Goal(Mode.CREATE, -36), options, history)
        assertEquals(options.first().code, decision.proposal?.code)
        assertTrue("того же знака" in decision.message)
    }
}
