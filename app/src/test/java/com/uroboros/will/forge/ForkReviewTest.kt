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

    @Test fun equivalentProgramsReachTheSameDraftInBothOrders() {
        val short = "удвой число, затем прибавь 6"
        val long = "прибавь 1, затем умножь на 2, затем прибавь 4"
        val tie = "прибавь 3, затем удвой"
        for (lead in listOf("Создай функцию.", "Восстанови поведение функции,")) {
            for (alternative in listOf(long, tie)) {
                val plans = listOf("$short или $alternative", "$alternative или $short").map { pair ->
                    val text = "$lead Варианты: $pair"
                    val review = checkNotNull(ForkRequest.review(text))
                    ordered(review.passes.first(), listOf(3, 1, 2, 4, 5, 6, 7, 8, 9))
                    ordered(review.passes.last(), normal)
                    val reply = chat(text)
                    val spec = checkNotNull(TaskExamples.parse(checkNotNull(reply.task) { reply.message }))
                    val code = checkNotNull(FirstDraft.create(spec))
                    assertEquals(review.proposal!!.code, code)
                    assertEquals(1, spec.check(code, hidden = true)?.matched)
                    assertEquals(2, review.proposal.steps.size)
                    assertEquals(2 to 6, review.proposal.affineAfter())
                    code
                }
                assertEquals(plans.first(), plans.last())
                if (alternative == long) assertEquals(IntChain.parse(short)!!.code, plans.first())
            }
        }
    }

    @Test fun fullCoverageIncludesPlateausSingletonsAndWraparound() {
        fun chain(text: String) = checkNotNull(IntChain.parse(text))
        val bounded = "ограничь от 0 до 10"
        val a = chain("$bounded, затем удвой")
        val b = chain("ограничь от -5 до 15, затем $bounded, затем умножь на 2")
        assertNull(a.affineAfter())
        assertSame(IntChain.Comparison.Equal, a.compareResult(b))
        val shifted = chain("прибавь 1, затем $bounded")
        val moved = chain("ограничь от -1 до 9, затем прибавь 1")
        assertEquals(IntChain.Comparison.Different(Int.MAX_VALUE, 0, 10), shifted.compareResult(moved))
        val zero = chain("умножь на 0, затем прибавь 0")
        val spike = chain("ограничь от 4 до 5, затем вычти 4, затем ограничь от 0 до 1")
        val sooner = chain("ограничь от 3 до 4, затем вычти 3")
        assertEquals(IntChain.Comparison.Different(4, 0, 1), spike.compareResult(sooner))
        assertSame(IntChain.Comparison.Equal, zero.compareResult(chain("$bounded, затем умножь на 0")))
        val folded = chain("умножь на 999, затем умножь на 998, затем умножь на 997, затем умножь на 996")
        val reversed = chain("умножь на 996, затем умножь на 997, затем умножь на 998, затем умножь на 999")
        assertSame(IntChain.Comparison.Equal, folded.compareResult(reversed))
    }

    @Test fun onlyReachableValuesAfterMultiplicationMatter() {
        for (m in listOf(-999, -998, -512, -4, -2, 2, 4, 512, 998, 999)) {
            val start = "умножь на $m, затем "
            val simple = IntChain.parse(start + "ограничь от 0 до 1")!!
            val same = IntChain.parse(start + "ограничь от -5 до 10, затем ограничь от 0 до 1")!!
            assertSame(IntChain.Comparison.Equal, simple.compareResult(same))
            val evenOnly = IntChain.parse(start + "ограничь от 0 до 2")!!
            val step = IntChain.parse(start + "ограничь от 0 до 1, затем удвой")!!
            val result = evenOnly.compareResult(step)
            if (m % 2 == 0) assertSame(IntChain.Comparison.Equal, result)
            else {
                val x = (result as IntChain.Comparison.Different).input
                assertEquals(1, x * m)
                assertNotEquals(evenOnly.apply(x), step.apply(x))
            }
        }
    }

    @Test fun reversingMirroredChainsKeepsTheCounterexample() {
        for (m in 1..999) {
            val left = IntChain.parse("умножь на $m, затем ограничь от 0 до 1")!!
            val right = IntChain.parse("умножь на -$m, затем ограничь от -1 до 0, затем умножь на -1")!!
            val result = left.compareResult(right) as IntChain.Comparison.Different
            assertEquals(Int.MIN_VALUE, m * result.input)
            assertEquals(0, left.apply(result.input))
            assertEquals(1, right.apply(result.input))
            assertEquals(IntChain.Comparison.Different(result.input, 1, 0), right.compareResult(left))
        }
    }

    @Test fun compareDifferentScalesOnTheSameReachableInput() {
        fun scale(a: Int, b: Int, c: Int) =
            "умножь на $a, затем умножь на $b, затем умножь на $c, затем ограничь от 0 до 1"
        val first = scale(950, 950, 950)
        val left = IntChain.parse(first)!!
        var checked = 0
        for (n in 900..999) for (k in 900..999) {
            val p = 950 * 950 * 950 / (n * k)
            if (p > 999 || n * k * p == 950 * 950 * 950 || n * k * p % 2 != 0) continue
            val right = IntChain.parse(scale(n, k, p))!!
            val diff = left.compareResult(right) as IntChain.Comparison.Different
            assertEquals(left.apply(diff.input), diff.left)
            assertEquals(right.apply(diff.input), diff.right)
            assertNotEquals(diff.left, diff.right)
            assertEquals(IntChain.Comparison.Different(diff.input, diff.right, diff.left), right.compareResult(left))
            checked++
        }
        assertEquals(7615, checked)
        val reply = chat("Создай функцию. Варианты: $first или " + scale(901, 968, 983))
        assertNull(reply.task)
        assertTrue(reply.message, "первый даёт" in reply.message)
    }

    @Test fun normalizationNeverDropsRealOperationsOrAssumesAWideRangeIsConstant() {
        fun chain(text: String) = IntChain.parse(text)!!
        val head = "ограничь от 0 до 999, затем "
        val left = head + "умножь на 999, затем умножь на 998, затем умножь на 997"
        val right = head + "умножь на 997, затем умножь на 998, затем умножь на 999"
        assertSame(IntChain.Comparison.Equal, chain(left).compareResult(chain(right)))
        val reply = chat("Создай функцию. Варианты: $left или $right")
        val code = FirstDraft.create(TaskExamples.parse(reply.task!!)!!)
        assertEquals(chain(right).code, code)
        assertNull(chain("умножь на 998, затем ограничь от 0 до 10").fixedResult())
        val wrap = chain("прибавь 1, затем ограничь от -1 до 0")
        assertNull(wrap.fixedResult())
        assertNotEquals(wrap.apply(0), wrap.apply(Int.MAX_VALUE))
        assertEquals(11, chain("умножь на 997, затем ограничь от 0 до 10, затем ограничь от 11 до 12").fixedResult())
        assertEquals(-8, chain("ограничь от 1 до 3, затем умножь на -2, затем ограничь от -10 до -8").fixedResult())
        val a = chain("ограничь от 0 до 10, затем удвой")
        val b = chain("ограничь от -5 до 15, затем ограничь от 0 до 10, затем удвой")
        assertSame(IntChain.Comparison.Unknown, a.compareResult(b, budget = 1))
        assertSame(IntChain.Comparison.Equal, a.compareResult(b))
        assertTrue(runCatching { a.compareResult(b, budget = 44) }.isFailure)
    }

    @Test fun fixedOutputAndUnrecognizedConstraints() {
        val prefix = "Создай функцию. Варианты: "
        val late = "умножь на 998, затем ограничь от 0 до 1"
        val other = "умножь на 998, затем вычти 1, затем ограничь от 0 до 1"
        val a = IntChain.parse(late)!!
        val b = IntChain.parse(other)!!
        assertNotEquals(a.apply(1 shl 30), b.apply(1 shl 30))
        val witness = a.compareResult(b) as IntChain.Comparison.Different
        assertNotEquals(a.apply(witness.input), b.apply(witness.input))
        val opposite = "умножь на -998, затем ограничь от -1 до 0, затем умножь на -1"
        val c = IntChain.parse(opposite)!!
        assertNotEquals(a.apply(1 shl 30), c.apply(1 shl 30))
        val mirrored = a.compareResult(c) as IntChain.Comparison.Different
        assertNotEquals(a.apply(mirrored.input), c.apply(mirrored.input))
        val tail = ", затем ограничь от 0 до 10, затем ограничь от 11 до 12"
        val first = "умножь на 998$tail"
        val second = "умножь на 997$tail"
        assertSame(IntChain.Comparison.Equal, IntChain.parse(first)!!.compareResult(IntChain.parse(second)!!))
        val constant = chat("$prefix$first или $second")
        assertNotNull(constant.task)
        assertTrue(constant.message, "всегда дают 11" in constant.message)
        val unequal = chat(prefix + "прибавь 1, затем ограничь от 0 до 10 или ограничь от -1 до 9, затем прибавь 1")
        assertNull(unequal.task)
        assertTrue(unequal.message, "2147483647" in unequal.message)
        val pair = "удвой число и прибавь 6 или прибавь 3 и удвой"
        for (suffix in listOf(", но не больше 8", " или удвой", ". Прежний выбор: 4+8 вместо 5+7", ", затем отправь"))
            assertNull(suffix, chat(prefix + pair + suffix).task)
        for (lead in listOf("Разбери код", "Восстанови функцию", "Восстанови исходник функции"))
            assertNull(chat("$lead. Варианты: $pair").task)
        val dialogue = ForgeDialogue()
        dialogue.askGoal("content://chosen")
        assertNull(chat(prefix + pair, dialogue).task)
        assertFalse(dialogue.active)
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
        assertEquals(sum(18, 18).code, both.proposal?.code)
        assertEquals(sum(12, 24).code, learned.proposal?.code)
        assertEquals(sum(12, 24).description, learned.passes.first().byId["5"]?.evidence)
        assertEquals(sum(12, 24).description, learned.passes.last().byId["5"]?.evidence)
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
        assertEquals(sum(-18, -18).code, decision.proposal?.code)
        assertTrue("того же знака" in decision.message)
    }

    @Test fun selectedStepsReachTheActualTaskWithoutLearningFromTheProposal() {
        for (start in listOf(request, "Восстанови поведение функции, прибавь 36 в два шага")) {
            for (pair in listOf(choices, ". Варианты: 12+24 или 18+18")) {
                val dialogue = ForgeDialogue()
                val learned = chat(start + pair + history, dialogue)
                assertTrue(learned.message, "прежние примеры" in learned.message)
                val task = checkNotNull(learned.task)
                assertFalse("вместо" in task)
                val spec = checkNotNull(TaskExamples.parse(task))
                assertEquals(sum(12, 24).code, FirstDraft.create(spec))
                assertEquals(1, spec.check(sum(12, 24).code, hidden = true)?.matched)
                val plain = chat(start + pair, dialogue)
                assertTrue(plain.message, "по величине" in plain.message)
                val next = checkNotNull(TaskExamples.parse(checkNotNull(plain.task)))
                assertEquals(sum(18, 18).code, FirstDraft.create(next))
                val hard = chat(start + " поровну" + pair + history)
                assertEquals(sum(18, 18).code, FirstDraft.create(checkNotNull(TaskExamples.parse(checkNotNull(hard.task)))))
            }
        }
    }

    @Test fun stableChoiceWithTiesAndOverflows() {
        val edges = listOf(Int.MIN_VALUE, Int.MIN_VALUE + 1, -1, 0, 1, Int.MAX_VALUE - 1, Int.MAX_VALUE)
        for ((amount, a, b) in listOf(Triple(36, 12, 24), Triple(-36, -12, -24),
            Triple(0, -9, 9), Triple(999, 499, 500), Triple(-999, -499, -500))) {
            val goal = ForkReview.Goal(Mode.CREATE, amount)
            val pair = listOf(sum(a, b), sum(b, a))
            for (offered in listOf(pair, pair.reversed())) {
                val result = ForkReview.decide(goal, offered)
                val chosen = checkNotNull(result.proposal)
                assertEquals(sum(a, b).code, chosen.code)
                assertNull(result.hint)
                for (x in edges) assertEquals(x + amount, chosen.apply(x))
            }
        }
    }

    @Test fun historyCannotGrantPermissionOrChangeExplicitConditions() {
        val selected = checkNotNull(ForkRequest.review(request + choices + history, selected = true))
        assertNull(selected.hint)
        assertNull(selected.proposal)
        for (lead in listOf("Разбери функцию", "Восстанови функцию", "Восстанови функцию дословно")) {
            val reply = checkNotNull(ForkRequest.review(lead + ", прибавь 36 в два шага" + choices + history))
            assertNull(reply.hint)
            assertNull(reply.proposal)
        }
        assertNull(chat(request + ", только если сумма кратна пяти" + choices + history).task)
        val forced = checkNotNull(ForkRequest.review(request + ", сначала 18" + choices + history))
        assertNull(forced.hint)
        assertEquals(sum(18, 18).code, forced.proposal?.code)
        val repeated = checkNotNull(ForkRequest.review(request + choices + history + ", 4+8 вместо 5+7"))
        assertNull(repeated.hint)
        assertEquals(sum(18, 18).code, repeated.proposal?.code)
    }

    @Test fun changingUnstatedStyleLeavesTheDeclaredFunctionIntact() {
        // До первого расхождения меньший первый шаг и отказ от второго
        // шага 120 дают один и тот же выбор. Автор может менять предпочтение.
        val past = (280..286).map { total ->
            val first = if (total % 2 == 0) 40 else 130
            StepPreference.Choice(sum(first, total - first), sum(total - 120, 120))
        }
        fun alternatives(total: Int) = listOf(sum(total - 120, 120), sum(total - total / 3, total / 3))
        fun choice(total: Int, other: Boolean): StepPreference.Choice {
            val (small, large) = alternatives(total)
            return if (other) StepPreference.Choice(large, small) else StepPreference.Choice(small, large)
        }
        for (anchor in listOf(232, 235)) for (other in listOf(false, true)) {
            val rows = past + choice(anchor, other)
            for (total in 181..228) {
                val goal = ForkReview.Goal(Mode.BEHAVIOUR, total)
                val offered = alternatives(total)
                for (pair in listOf(offered, offered.reversed())) {
                    val result = ForkReview.decide(goal, pair, rows)
                    val plan = checkNotNull(result.proposal)
                    assertEquals(choice(total, other).kept.steps, plan.steps)
                    assertTrue(ForkReview.verify(goal, plan, plan.code))
                    val explicit = choice(total, !other).kept
                    val revised = ForkReview.decide(goal.copy(first = explicit.steps.first().n), pair, rows)
                    assertEquals(explicit.steps, revised.proposal?.steps)
                    assertNull(revised.hint)
                }
            }
        }
        val conflict = past + choice(232, false) + choice(235, true)
        val pair = alternatives(200)
        for (options in listOf(pair, pair.reversed())) {
            val decision = ForkReview.decide(ForkReview.Goal(Mode.CREATE, 200), options, conflict)
            assertNull(decision.hint?.option)
            assertEquals(sum(80, 120).steps, decision.proposal?.steps)
        }
    }
}
