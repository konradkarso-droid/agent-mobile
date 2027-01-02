package com.uroboros.will.forge

import com.uroboros.will.CompileResult
import com.uroboros.will.tasks.ForgeDialogue
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipInputStream

class FragmentSearchTest {
    @get:Rule val folder = TemporaryFolder()
    private val revision = "a".repeat(40)
    private val root = listOf(File("."), File("..")).first { File(it, "CHECKLIST.md").isFile }
    private val first = "Напиши функцию, которая удваивает число и прибавляет 3"
    private val second = "Напиши функцию, которая умножает число на 4 и вычитает 1"
    private val pairs = "1 → 19, 3 → 35"
    private val goal = "Напиши функцию по примерам"
    private val task = "$goal\nПримеры: $pairs\nКонтроль: -7 → -45"
    private val expected = """fun transform(n: Int): Int = finish(prepare(n))

private fun prepare(n: Int): Int = ((n * 2) + 3)

private fun finish(n: Int): Int = ((n * 4) - 1)"""
    private val ok = CompileResult.Success("")
    private val wiring = ForgeWiring({ ok }, { _, _ -> error("вызов модели") })

    private fun asset(name: String) = when (name) {
        "revision" -> revision
        "CHECKLIST.md" -> File(root, name).readText()
        "audit.map" -> """"util/TextFold.kt":"L1","""
        else -> File(root, "docs/orders/$name").readText()
    }

    private fun input(text: String, parts: List<ForgeFragment> = emptyList(), code: String? = null) =
        ForgeAdmission.read(if (code == null) ForgeAdmission.TASK_ORDER else ForgeAdmission.REPAIR_ORDER,
            code, text, null, ::asset, parts)

    private suspend fun seed(goal: String) {
        val ready = ForgeDialogue().receive(goal, true)!!
        val r = wiring.runArchived(folder.root, input(ready.task!!), { true }) {}
        assertNull(r.stop)
    }

    private fun load() = FragmentBook().apply { refresh(folder.root, revision) { true } }.entries

    private fun parts(vararg goals: String) = goals.mapIndexed { i, text ->
        IntFragment(i.toString(), revision, IntChain.parse(text)!!)
    }

    // a(x) = 2x+3, b(x) = 4x-1. Только a(b(a(x))) даёт 16x+25.
    private val three = "$goal\nПримеры: 0 → 25, 3 → 73\nКонтроль: -7 → -87"

    @Test fun inferredRuleNeedsControlAndCanReturnAsAnArchivedFragment() = runBlocking {
        verifyInference("3 → 57", "соседним входам")
    }

    @Test fun synthesizedMethodNeedsControlAndCanReturnAsAnArchivedFragment() = runBlocking {
        verifyInference("4 → 64", "(y₂ − y₁) / (x₂ − x₁)")
    }

    @Test fun aHiddenBoundaryStopsDeliveryWithoutChangingTheDraft() = runBlocking {
        val trained = SequenceReview.Library().also { checkNotNull(it.snapshot { true }) }
        SequenceReview.install(trained)
        try {
            val chat = ForgeDialogue()
            val offer = checkNotNull(chat.receive("$goal: 2 → 50, 4 → 64, 12 → 120", true))
            assertTrue("10000, -10000" in offer.message)
            val task = checkNotNull(chat.receive("-7 → -13, 10000 → 70036, -10000 → -69964", false)?.task)
            val stop = wiring.runArchived(folder.root, input(task.replace("70036", "500")), { true }) {}
            assertEquals(ForgeRun.Stop.SAMPLES, stop.stop)
            assertTrue(load().isEmpty())
            val good = wiring.runArchived(folder.root, input(task), { true }) {}
            assertNull(good.stop)
            assertEquals(3, good.controlMatches)
            assertEquals(stop.draft, good.draft)
            assertEquals(good.draft, load().single().program.code)
        } finally {
            SequenceReview.install(SequenceReview.Library())
        }
    }

    private suspend fun verifyInference(middle: String, note: String) {
        val trained = SequenceReview.Library().also { checkNotNull(it.snapshot { true }) }
        SequenceReview.install(trained)
        try {
            val chat = ForgeDialogue()
            val offer = checkNotNull(chat.receive("$goal: 2 → 50, $middle, 12 → 120", true))
            assertNull(offer.task)
            assertTrue(offer.message, note in offer.message && "числа -7" in offer.message)
            val confirmed = checkNotNull(chat.receive("-13", false)?.task)
            val order = input(confirmed)
            assertTrue(order.localFirst)
            val result = wiring.runArchived(folder.root, order, { true }) {}
            assertNull(result.stop)
            assertEquals(1, result.controlMatches)
            val bad = wiring.runArchived(folder.root, input(confirmed.replace("-7 → -13", "-7 → -12")), { true }) {}
            assertEquals(ForgeRun.Stop.SAMPLES, bad.stop)
            assertEquals(result.draft, bad.draft)
            SequenceReview.install(SequenceReview.Library())
            val fragment = load().single() as IntFragment
            assertEquals(43, fragment.chain.apply(1))
            assertEquals(result.draft, fragment.program.code)
        } finally {
            SequenceReview.install(SequenceReview.Library())
        }
    }

    @Test fun failedPairsBecomePrefixesForAThreeStageDraftAndFileRepair() = runBlocking {
        seed(first)
        seed(second)
        val library = load()
        val chat = ForgeDialogue { library }
        val ask = chat.receive("$goal: 0 → 25, 3 → 73", true)!!
        assertTrue(ask.message, "трёх проверенных фрагментов" in ask.message)
        assertEquals(three, chat.receive("-87", false)!!.task)
        val request = input(three, library)
        val search = request.search!!
        assertEquals(4, search.resumedPairs)
        assertEquals(15, search.spent)
        assertEquals(3, request.stages!!.count)
        val run = wiring.runArchived(folder.root, request, { true }) {}
        assertNull(run.stop)
        assertEquals(1, run.attempts)
        assertEquals(1, run.controlMatches)
        assertTrue("finish(stage2(prepare(n)))" in run.draft)
        assertTrue(run.samples.any { "продолжено 4" in it })
        val original = "// test\nfun score(n: Int): Int = n\n"
        val fixed = wiring.runArchived(folder.root, input(three, library, original), { true }) {}
        assertNull(fixed.stop)
        assertTrue(fixed.draft.startsWith("// test\nfun score(n: Int): Int = "))
        assertEquals(2, fixed.attempts)
        val entries = ForgeArchive.history(folder.root).filter { File(it.dir, "run.json").readText().contains("\"fragments\"") }
        assertEquals(2, entries.size)
        assertTrue(entries.all { it.canExport() && it.exportZip().isNotEmpty() })
        val failed = wiring.runArchived(folder.root, input(three.replace("-87", "-86"), library), { true }) {}
        assertEquals(run.draft, failed.draft)
        assertEquals(run.attempts, failed.attempts)
        assertEquals(ForgeRun.Stop.SAMPLES, failed.stop)
        assertEquals(0, failed.controlMatches)
        assertTrue(ForgeArchive.history(folder.root).any { JSONObject(File(it.dir, "report.json").readText()).optInt("controlMatches", -1) == 0 && !it.canExport() })
    }

    @Test fun beforeRunningOutOfProbesCheckWhetherTheLastPartCanProduceTheAnswers() = runBlocking {
        seed(first)
        seed(second)
        val library = load()
        val rows = "1 → 41, 3 → 73"
        val chat = ForgeDialogue { library }
        val ask = chat.receive("$goal: $rows", true)!!
        assertTrue(ask.message, "окончания троек" in ask.message)
        val confirmed = chat.receive("-87", false)!!.task!!
        val request = input(confirmed, library)
        val search = request.search!!
        assertEquals(21, search.spent)
        assertEquals(ForgeCore.Review(8, 28, 2, 4, 22), search.composition!!.review)
        assertTrue("сберёг 22" in search.reviewNote())
        assertEquals(4, search.resumedPairs)
        assertNull(input(three, library).search!!.composition!!.review)
        val built = wiring.runArchived(folder.root, request, { true }) {}
        assertNull(built.stop)
        assertEquals(1, built.controlMatches)
        val original = "fun score(n: Int): Int = n"
        val repaired = wiring.runArchived(folder.root, input(confirmed, library, original), { true }) {}
        assertNull(repaired.stop)
        assertEquals(2, repaired.attempts)
        val wrong = wiring.runArchived(folder.root, input(confirmed.replace("-87", "-86"), library), { true }) {}
        assertEquals(built.draft, wrong.draft)
        assertEquals(ForgeRun.Stop.SAMPLES, wrong.stop)
        val records = ForgeArchive.history(folder.root).filter { File(it.dir, "run.json").readText().contains("\"fragments\"") }
        assertEquals(2, records.count { it.canExport() && it.exportZip().isNotEmpty() })
        assertEquals(1, records.count { !it.canExport() })
    }

    @Test fun edgeQuestionKeepsTheNextAnswerForIndependentControl() = runBlocking {
        val chat = ForgeDialogue()
        val ask = chat.receive("$goal: -1 → 0, 19 → 100", true)!!
        assertTrue(ask.message, "сдвиги у границ" in ask.message && "-10" in ask.message)
        val control = chat.receive("0", false)!!
        assertTrue(control.message, "-7" in control.message)
        val confirmed = chat.receive("0", false)!!.task!!
        val request = input(confirmed)
        assertEquals(39, request.search!!.spent)
        val built = wiring.runArchived(folder.root, request, { true }) {}
        assertNull(built.stop)
        val wrong = wiring.runArchived(folder.root, input(confirmed.replace("-7 → 0", "-7 → 7")), { true }) {}
        assertEquals(built.draft, wrong.draft)
        assertEquals(ForgeRun.Stop.SAMPLES, wrong.stop)
        assertTrue(ForgeArchive.history(folder.root).single { it.canExport() }.exportZip().isNotEmpty())
    }

    @Test fun twoForecastsAreEnoughToAskButNeverToExport() = runBlocking {
        val chat = ForgeDialogue()
        val ask = chat.receive("$goal: 0 → 0, -23 → 0", true)!!
        assertNull(ask.task)
        assertTrue(ask.message, "для числа 11?" in ask.message)
        val control = chat.receive("20", false)!!
        assertNull(control.task)
        assertTrue(control.message, "для числа -7?" in control.message)
        val confirmed = chat.receive("0", false)!!.task!!
        val built = wiring.runArchived(folder.root, input(confirmed), { true }) {}
        assertNull(built.stop)
        assertEquals(1, built.controlMatches)
        val wrong = confirmed.replace("-7 → 0", "-7 → 7")
        val refused = wiring.runArchived(folder.root, input(wrong), { true }) {}
        assertEquals(built.draft, refused.draft)
        assertEquals(ForgeRun.Stop.SAMPLES, refused.stop)
        val records = ForgeArchive.history(folder.root)
        assertTrue(records.single { it.canExport() }.exportZip().isNotEmpty())
        assertEquals(1, records.count { !it.canExport() })
    }

    @Test fun indexOfCheckedPairsLeavesRoomForTheOnlyMatchingTriple() = runBlocking {
        seed(first)
        seed(second)
        val library = load()
        val open = "1 → 51, 3 → 83"
        val task = "$goal\nПримеры: $open\nКонтроль: -7 → -77"
        val request = input(task, library)
        val result = request.search!!
        assertEquals(ForgeCore.Decision.UNIQUE, result.decision)
        assertEquals(18, result.spent)
        assertEquals(1, result.resumedPairs)
        assertEquals(ForgeCore.Review(8, 28, 2, 7, 22), result.composition!!.review)
        val built = wiring.runArchived(folder.root, request, { true }) {}
        assertNull(built.stop)
        assertEquals(1, built.controlMatches)
        val wrong = wiring.runArchived(folder.root, input(task.replace("-77", "-78"), library), { true }) {}
        assertEquals(built.draft, wrong.draft)
        assertEquals(ForgeRun.Stop.SAMPLES, wrong.stop)
        val copy = input(task, library, "fun score(n: Int): Int = n")
        val repaired = wiring.runArchived(folder.root, copy, { true }) {}
        assertNull(repaired.stop)
        assertEquals(2, repaired.attempts)
        assertTrue(ForgeArchive.history(folder.root).count { it.canExport() } >= 4)
    }

    @Test fun emptyForwardIndexReleasesTheBudgetButCannotEliminateARealHit() {
        val library = parts(first, second, "Умножь число на 6 и прибавь 5")
        fun search(text: String, first: Int? = null) =
            ExampleSearch.from(TaskExamples.parse("$goal\nПримеры: $text"), first = first, fragments = library)!!
        val result = search("1 → 51, 3 → 83")
        assertEquals(8, result.meeting.forward)
        assertEquals(0, result.meeting.backward)
        assertEquals(176, result.meeting.trial.selection.rejected)
        assertEquals(25, result.spent)
        assertEquals(ForgeCore.Review(27, 22, 3, 26), result.composition!!.review)
        assertEquals(ForgeCore.Decision.UNIQUE, result.decision)
        assertEquals(result.program!!.code, search("1 → 51, 3 → 83", 1).program!!.code)
        assertEquals(ForgeCore.Decision.EXHAUSTED, search("1 → 51, 3 → 84").decision)
        val simple = search("1 → 5, 3 → 9")
        assertEquals(ForgeCore.Decision.AMBIGUOUS, simple.decision)
        assertEquals(22, simple.meeting.backward)
        assertNull(simple.composition)
        assertNotNull(simple.question)
    }

    @Test fun clampedEndingsCanRefuteAllTriplesEvenWithOnlyFourChecksLeft() {
        val library = listOf(2 to 3, 4 to -1).mapIndexed { i, (a, b) ->
            IntFragment(i.toString(), revision, IntChain.compose(a, b, true))
        }
        // Внутренний ответ точно задаёт значение до ограничения.
        val spec = TaskExamples.parse("$goal\nПримеры: 1 → 51, 3 → 83")!!
        val inside = ExampleSearch.from(spec, fragments = library)!!
        assertEquals(ForgeCore.Decision.UNIQUE, inside.decision)
        assertEquals(18, inside.spent)
        // На краю возможны многие прообразы. Нельзя принять первое совпадение.
        val edge = TaskExamples.parse("$goal\nПримеры: 1 → 0, 3 → 83")!!
        val restored = ExampleSearch.from(edge, fragments = library)!!
        assertEquals(ForgeCore.Decision.EXHAUSTED, restored.decision)
        assertNull(restored.program)
        // При входе 1 обе первые операции дают положительные числа,
        // после второй они не меньше 9. Ни одно окончание не вернёт 0.
        val result = FragmentSearch.extend(ExampleSearch.from(edge)!!, library, edge, null)
        assertEquals(ForgeCore.Decision.EXHAUSTED, result.decision)
        assertEquals(0, result.composition!!.candidates)
        assertEquals(39, result.spent)
        assertEquals(0, result.resumedPairs)
        assertEquals(ForgeCore.Review(8, 6, 2, 8), result.composition!!.review)
        assertNull(result.program)
        assertNull(result.stages)
        assertNull(result.question)
        assertEquals(0, ExampleSearch.from(TaskExamples.parse(task), fragments = library)!!.resumedPairs)
        assertEquals(0, ExampleSearch.from(TaskExamples.parse(three))!!.resumedPairs)
    }

    @Test fun boundaryExclusionsNeverDiscardWrappedOrMatchingValues() {
        val inputs = listOf(Int.MIN_VALUE, Int.MIN_VALUE + 1, -101, -5, -1, 0, 1, 5, 101, Int.MAX_VALUE)
        for (m in listOf(-999, -11, -1, 0, 1, 6, 255)) for (b in listOf(-29, 0, 95, 111)) {
            val part = IntChain.compose(m, b, true)
            assertTrue(part.excludedAtBoundary(4).isEmpty())
            for (edge in listOf(0, 100)) {
                val denied = part.excludedAtBoundary(edge)
                val nearby = listOf(denied.first, denied.last).flatMap { x -> listOf(x - 1, x, x + 1) }
                for (x in inputs + nearby.map { it.toInt() }) {
                    val raw = x.toLong() * m + b
                    val fits = raw in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()
                    assertEquals(m != 0 && fits && part.apply(x) != edge, x.toLong() in denied)
                }
            }
        }
        val nested = IntChain.parse("Умножь число на 2 и ограничь результат от 0 до 10 и ограничь результат от 0 до 5")!!
        assertTrue(nested.excludedAtBoundary(0).isEmpty())
    }

    @Test fun finalClampCanRecoverOneTripleButPartialIndexCannotPickIt() {
        fun find(parts: List<Triple<Int, Int, Boolean>>, outputs: List<Int>): ExampleSearch.Result {
            val library = parts.mapIndexed { i, (a, b, clip) ->
                IntFragment(i.toString(), revision, IntChain.compose(a, b, clip))
            }
            val xs = listOf(0, 1 shl 28, -78, Int.MAX_VALUE)
            val rows = xs.zip(outputs).map { (x, y) -> IntExamples.Case(x, y) }
            val spec = IntExamples.Spec(goal, "", rows, emptyList())
            return ExampleSearch.from(spec, first = 0, fragments = library)!!
        }
        val bounded = listOf(Triple(-1, -29, true), Triple(255, 30, true), Triple(-11, 95, true))
        val solved = find(bounded, listOf(0, 0, 95, 95))
        assertEquals(35, solved.spent)
        val plan = requireNotNull(solved.stages)
        val control = IntExamples.Spec(goal, "", emptyList(), listOf(IntExamples.Case(-80, 95)))
        assertEquals(1, plan.check(plan.code, control, true)?.matched)
        val mixed = listOf(Triple(5, -7, true), Triple(1, -72, true), Triple(6, 54, false))
        val full = find(mixed, listOf(0, 28, 0, 0))
        assertEquals(43, full.spent)
        assertEquals(ForgeCore.Decision.UNIQUE, full.decision)
        val partial = find(mixed, listOf(0, 100, 0, 1))
        assertEquals(ForgeCore.Decision.BUDGET, partial.decision)
        assertTrue(partial.composition!!.review!!.tooMany)
        assertNull(partial.program)
        assertNull(partial.question)
    }

    @Test fun reverseKeyPreservesWrappedProductsAndNegativeFactors() {
        val library = listOf(-7 to 11, 9 to -17, 12 to 4).mapIndexed { i, (a, b) ->
            IntFragment(i.toString(), revision, IntChain.compose(a, b, false))
        }
        val open = listOf(IntExamples.Case(Int.MAX_VALUE, -2147482832), IntExamples.Case(-1, 816))
        val spec = IntExamples.Spec(goal, "", open, emptyList())
        val search = ExampleSearch.from(spec, fragments = library)!!
        assertEquals(ForgeCore.Decision.UNIQUE, search.decision)
        assertEquals(25, search.spent)
        val plan = search.stages!!
        assertEquals(2, plan.check(plan.code, spec, false)?.matched)
        val other = ExampleSearch.from(spec, fragments = library, first = 1)!!
        assertEquals(plan.code, other.stages!!.code)
    }

    @Test fun completeBoundaryRejectionNeedsNoFurtherIndexOrSecondBudget() {
        val library = listOf(13 to -2, -3 to 37, 5 to 6).mapIndexed { i, (a, b) ->
            IntFragment(i.toString(), revision, IntChain.compose(a, b, i == 0))
        }
        val spec = TaskExamples.parse("$goal\nПримеры: -6 → 0, 8 → 0")!!
        val result = ExampleSearch.from(spec, fragments = library)!!
        assertEquals(ForgeCore.Review(176, 13, 8, 176), result.meeting.trial.review)
        assertEquals(8, result.meeting.trial.selection.nodes)
        assertEquals(0, result.meeting.forward + result.meeting.backward)
        assertEquals(ForgeCore.Decision.UNIQUE, result.decision)
        assertEquals(3, result.stages!!.count)
        assertTrue(result.spent <= 43)
    }

    @Test fun savedEndingsPayForAQuestionAfterCheckingAllCandidates() {
        val library = listOf(2 to 3, 4 to -1).mapIndexed { i, (a, b) ->
            IntFragment(i.toString(), revision, IntChain.compose(a, b, true))
        }
        val spec = TaskExamples.parse("$goal\nПримеры: -6 → 3, 8 → 100")!!
        val prior = FragmentSearch.extend(ExampleSearch.from(spec)!!, library, spec, null)
        assertEquals(ForgeCore.Decision.BUDGET, prior.decision)
        assertNull(prior.program)
        val now = ExampleSearch.from(spec, fragments = library)!!
        assertEquals(ForgeCore.Decision.AMBIGUOUS, now.decision)
        assertEquals("0", now.question)
        assertNull(now.program)
        assertEquals(2, now.meeting.backward)
        assertTrue(now.spent <= 43)
    }

    @Test fun savedQuestionLeadsToEitherDraftAndStillRequiresIndependentControl() = runBlocking {
        seed("Напиши функцию, которая удваивает число, прибавляет 3 и ограничивает результат от 0 до 100")
        seed("Напиши функцию, которая умножает число на 4, вычитает 1 и ограничивает результат от 0 до 100")
        val library = load()
        assertEquals(2, library.size)
        val drafts = mutableSetOf<String>()
        // Два порядка различаются на нуле, но совпадают на контрольном входе −7.
        for ((answer, value) in listOf("25" to 41, "3" to 25)) {
            val chat = ForgeDialogue { library }
            val question = chat.receive("$goal: -6 → 3, 8 → 100", true)!!
            assertTrue(question.message, "для числа 0?" in question.message)
            val check = chat.receive(answer, false)!!
            assertTrue(check.message, "для числа -7?" in check.message)
            val confirmed = chat.receive("3", false)!!.task!!
            val request = input(confirmed, library)
            val result = wiring.runArchived(folder.root, request, { true }) {}
            assertNull(result.stop)
            assertEquals(1, result.controlMatches)
            val plan = request.search!!.stages!!
            val extra = IntExamples.Spec(goal, "", emptyList(), listOf(IntExamples.Case(1, value)))
            assertEquals(1, plan.check(plan.code, extra, true)!!.matched)
            drafts.add(result.draft)
            val wrong = confirmed.replace("-7 → 3", "-7 → 4")
            val refused = wiring.runArchived(folder.root, input(wrong, library), { true }) {}
            assertEquals(result.draft, refused.draft)
            assertEquals(ForgeRun.Stop.SAMPLES, refused.stop)
        }
        assertEquals(2, drafts.size)
        assertEquals(4, ForgeArchive.history(folder.root).count { it.canExport() })
    }

    @Test fun paidForecastStaysExactOnItsWholeReportedInterval() {
        val random = kotlin.random.Random(82)
        val limits = listOf(Int.MIN_VALUE, Int.MIN_VALUE + 1, -101, -1, 0, 1, 101, Int.MAX_VALUE)
        repeat(3000) { i ->
            val x = if (i % 3 == 0) random.nextInt() else limits.random(random)
            val line = IntRegions.Line(x)
            val path = mutableListOf<IntChain.Step>()
            repeat(12) {
                val n = if (random.nextBoolean()) limits.random(random) else random.nextInt(-999, 1000)
                val step = when (random.nextInt(4)) {
                    0 -> IntChain.Step(IntChain.Op.ADD, n)
                    1 -> IntChain.Step(IntChain.Op.SUBTRACT, n)
                    2 -> IntChain.Step(IntChain.Op.MULTIPLY, n)
                    else -> IntChain.Step(IntChain.Op.CLAMP, minOf(n, 100), maxOf(n, 100))
                }
                line.apply(step)
                path += step
                val range = line.range
                assertTrue(x in range)
                for (p in listOf(range.first, range.last, x, range.random(random))) {
                    val actual = path.fold(p) { value, op -> op.apply(value) }
                    assertEquals(actual.toLong(), line.value + line.slope * (p.toLong() - x))
                }
            }
        }
    }

    @Test fun plateauOnlyPaysForItsOwnPathAndDoesNotCrossWrap() {
        val regions = IntRegions(emptyList())
        val a = IntFragment("a", revision, IntChain.compose(13, -2, true))
        val b = IntFragment("b", revision, IntChain.compose(13, -1, true))
        val same = IntFragment("x", revision, IntChain.compose(1, 0, false))
        val path = listOf(same, same, a)
        assertEquals(100, regions.predict(path, 101))
        assertEquals(100, regions.known(path, 50))
        assertNull(regions.known(listOf(same, same, b), 50))
        assertNull(regions.known(path, 1))
        assertNull(regions.known(path, Int.MAX_VALUE / 13 + 1))
        assertEquals(0, IntChain.compose(0, -7, true).constantOutput())
        assertNull(a.chain.constantOutput())
        assertEquals(2147483648L, IntChain.compose(-1, 0, false).magnitude(2147483648L))
        assertEquals(8L, IntChain.parse("Умножь число на 2 и ограничь результат от -10 до -8")!!.magnitude(0))
    }

    @Test fun boundaryQuestionSurvivesDialogueControlAndArchive() = runBlocking {
        seed("Напиши функцию, которая умножает число на 13, вычитает 2 и ограничивает результат от 0 до 100")
        seed("Напиши функцию, которая умножает число на -3 и прибавляет 37")
        seed("Напиши функцию, которая умножает число на 5 и прибавляет 6")
        val library = load()
        assertEquals(3, library.size)
        val drafts = mutableSetOf<String>()
        for (answer in listOf("0", "100")) {
            val chat = ForgeDialogue { library }
            val question = chat.receive("$goal: 1 → 50, 3 → 0", true)!!
            assertNull(question.task)
            assertTrue(question.message, "для числа 11012738?" in question.message)
            val check = chat.receive(answer, false)!!
            assertTrue(check.message, "для числа -7?" in check.message)
            val confirmed = chat.receive("100", false)!!.task!!
            val request = input(confirmed, library)
            assertTrue(request.search!!.spent <= 43)
            val result = wiring.runArchived(folder.root, request, { true }) {}
            assertNull(result.stop)
            assertEquals(1, result.controlMatches)
            drafts += result.draft
            val wrong = confirmed.replace("-7 → 100", "-7 → 99")
            val refused = wiring.runArchived(folder.root, input(wrong, library), { true }) {}
            assertEquals(result.draft, refused.draft)
            assertEquals(ForgeRun.Stop.SAMPLES, refused.stop)
        }
        assertEquals(2, drafts.size)
        assertEquals(5, ForgeArchive.history(folder.root).count { it.canExport() })
    }

    @Test fun screenedRefutationsLeaveAQuestionAndBothAnswersSurviveArchive() = runBlocking {
        seed("Напиши функцию, которая умножает число на 6 и ограничивает результат от 0 до 100")
        seed("Напиши функцию, которая умножает число на 997, прибавляет 94 и ограничивает результат от 0 до 100")
        seed("Напиши функцию, которая умножает число на -7 и вычитает 42")
        val library = load()
        assertEquals(3, library.size)
        val drafts = mutableSetOf<String>()
        for (answer in listOf("100", "94")) {
            val chat = ForgeDialogue { library }
            val question = chat.receive("$goal: -45 → 100, 99 → 94", true)!!
            assertNull(question.task)
            assertTrue(question.message, "для числа -307713?" in question.message)
            val check = chat.receive(answer, false)!!
            assertNull(check.task)
            assertTrue(check.message, "для числа -7?" in check.message)
            val confirmed = chat.receive("100", false)!!.task!!
            val request = input(confirmed, library)
            assertEquals(42, request.search!!.spent)
            val result = wiring.runArchived(folder.root, request, { true }) {}
            assertNull(result.stop)
            assertEquals(1, result.controlMatches)
            drafts += result.draft
            val wrong = confirmed.replace("-7 → 100", "-7 → 99")
            val refused = wiring.runArchived(folder.root, input(wrong, library), { true }) {}
            assertEquals(result.draft, refused.draft)
            assertEquals(ForgeRun.Stop.SAMPLES, refused.stop)
        }
        assertEquals(2, drafts.size)
        assertEquals(5, ForgeArchive.history(folder.root).count { it.canExport() })
    }

    @Test fun alreadyCheckedRowsCanPayForAQuestionButNotForAChoice() {
        val library = listOf(82, 54, 75).mapIndexed { i, b ->
            IntFragment(i.toString(), revision, IntChain.compose(-11, b, i != 1))
        }
        val spec = TaskExamples.parse("$goal\nПримеры: 0 → 82, -23 → 82")!!
        for (first in 0..1) {
            val result = ExampleSearch.from(spec, first = first, fragments = library)!!
            assertEquals(ForgeCore.Decision.AMBIGUOUS, result.decision)
            assertEquals("17747803", result.question)
            assertTrue(result.spent <= 43)
            assertNull(result.program)
            assertNull(result.stages)
        }
    }

    @Test fun siblingsKeepTheirOwnIntervalAndRespectWrap() {
        val regions = IntRegions(emptyList())
        val same = IntFragment("x", revision, IntChain.compose(1, 0, false))
        val clamp = IntFragment("a", revision, IntChain.compose(13, -2, true))
        val prefix = IntRegions.Line(101).then(same).then(same)
        val path = listOf(same, same, clamp)
        regions.record(path, prefix.then(clamp))
        val other = listOf(same, same, same)
        regions.record(other, prefix.then(same))
        assertEquals(101, prefix.value)
        assertEquals(1L, prefix.slope)
        assertEquals(100, regions.known(path, 50))
        assertNull(regions.known(other, 50))
        assertNull(regions.known(path, 1))
        assertNull(regions.known(path, Int.MAX_VALUE / 13 + 1))
    }

    @Test fun interiorAnswerStillMattersWhenZeroAndFirstRowAreOnTheBoundary() {
        val library = listOf(-19 to 33, -32 to -16, -999 to 91).mapIndexed { i, (a, b) ->
            IntFragment(i.toString(), revision, IntChain.compose(a, b, i < 2))
        }
        val chat = ForgeDialogue { library }
        val ask = chat.receive("$goal: 57 → 0, -7 → 33", true)!!
        assertNull(ask.task)
        assertTrue(ask.message, "для числа 0?" in ask.message)
        val confirm = chat.receive("0", false)!!
        assertNull(confirm.task)
        assertTrue(confirm.message, "для числа -6?" in confirm.message)
        val spec = TaskExamples.parse(chat.receive("33", false)!!.task!!)!!
        val result = ExampleSearch.from(spec, fragments = library)!!
        assertEquals(ForgeCore.Decision.UNIQUE, result.decision)
        assertEquals(38, result.spent)
        val plan = result.stages!!
        assertEquals(3, plan.check(plan.code, spec, false)!!.matched)
        assertEquals(1, plan.check(plan.code, spec, true)!!.matched)
    }

    @Test fun tighterBoundCannotChangeReceiptsPaidFromTheReserve() {
        val library = listOf(-4 to 1, 2 to 13).mapIndexed { i, (a, b) ->
            IntFragment(i.toString(), revision, IntChain.compose(a, b, true))
        }
        val spec = TaskExamples.parse("$goal\nПримеры: -3 → 67, 11 → 100")!!
        val result = ExampleSearch.from(spec, first = 1, fragments = library)!!
        assertEquals(ForgeCore.Decision.UNIQUE, result.decision)
        assertEquals(13, result.comparisons)
        assertEquals(25, result.spent)
    }

    @Test fun oneRemainingPredictionIsNotEnoughWithoutReusingAnExactRefutation() {
        val library = listOf(0 to -7, -2 to 1, -11 to 6).mapIndexed { i, (a, b) ->
            IntFragment(i.toString(), revision, IntChain.compose(a, b, i < 2))
        }
        val spec = TaskExamples.parse("$goal\nПримеры: 11 → 0, -11 → 100")!!
        for (first in 0..1) {
            val split = ExampleSearch.from(spec, first = first, fragments = library)!!
            assertEquals(ForgeCore.Decision.AMBIGUOUS, split.decision)
            assertEquals("0", split.question)
            assertNull(split.program)
            assertTrue(split.spent <= 43)
        }
        val other = listOf(13 to -2, -3 to 37, 5 to 6).mapIndexed { i, (a, b) ->
            IntFragment(i.toString(), revision, IntChain.compose(a, b, i == 0))
        }
        val empty = TaskExamples.parse("$goal\nПримеры: -2147483648 → 100, 0 → 1")!!
        val stopped = ExampleSearch.from(empty, first = 0, fragments = other)!!
        assertEquals(ForgeCore.Decision.EXHAUSTED, stopped.decision)
        assertNull(stopped.program)
        assertTrue(stopped.spent <= 43)
    }

    @Test fun partialTripleSearchCannotPickTheOnlySolutionSeenSoFar() {
        // Без доказательства на окончании сохраняется обычная остановка
        // при исчерпании бюджета, даже если встретился один удачный путь.
        val profile = ForgeCore.Profile.MOBILE
        val pairs = ForgeCore.distinguish(listOf(2, 2), profile, 13,
            possible = { it.size < 2 }, inputs = emptySequence<Int>(),
            predict = { _, x -> x }, required = { null }, stopOnUnknown = true)
        val prefixes = listOf(listOf(0, 0), listOf(0, 1), listOf(1, 0), listOf(1, 1))
        val partial = ForgeCore.extendPairs(pairs, prefixes, 2, profile, 13, emptySet(), null,
            { it == listOf(0, 1, 0) }, emptySequence(), { _, x -> x }, { null })
        assertEquals(1, partial.candidates)
        assertEquals(13, partial.selection.nodes)
        assertEquals(ForgeCore.Decision.BUDGET, partial.selection.decision)
        assertTrue(partial.selection.picks.isEmpty())
    }

    @Test fun sameAffinePrefixesCanShareOneContinuation() {
        val library = parts("Удвой число и прибавь 1", "Умножь число на 7 и прибавь 6")
        val spec = TaskExamples.parse("$goal\nПримеры: 0 → 27, 3 → 111")!!
        val result = ExampleSearch.from(spec, fragments = library)!!
        assertEquals(ForgeCore.Decision.UNIQUE, result.decision)
        assertEquals(3, result.resumedPairs)
        assertEquals(13, result.spent)
        assertNotNull(result.program)
    }

    @Test fun repeatsOfASingleCharacterSubstitutionCannotChangeAnAlreadyRejectedPair() = runBlocking {
        seed(spaces)
        seed(normalize)
        seed("Напиши функцию, которая заменяет точки на дефисы")
        val library = load()
        val task = "$goal\nПримеры: «.ДОМ.» → «дом», «СИНЕ.ЗЕЛЁНЫЙ» → «сине зелёный»\nКонтроль: «-К.И-» → «к и»"
        val request = input(task, library)
        val search = request.search!!
        // Прежний поиск пропускал повтор одной замены. Новый также
        // исключает продолжения с уже проверенным промежуточным значением.
        val ordinary = ExampleSearch.from(TaskExamples.parse(task), repair = true, fragments = library)!!
        assertEquals(7, ordinary.resumedPairs)
        assertEquals(37, ordinary.spent)
        assertEquals(ordinary.program!!.code, search.program!!.code)
        val review = search.composition!!.review!!
        assertTrue(review.observed)
        assertEquals(17, review.required)
        assertEquals(3, search.resumedPairs)
        assertEquals(ordinary.spent - review.excluded + review.cost, search.spent)
        assertTrue(search.spent < ordinary.spent)
        assertEquals(ForgeCore.Decision.UNIQUE, search.decision)
        val run = wiring.runArchived(folder.root, request, { true }) {}
        assertNull(run.stop)
        assertEquals(1, run.controlMatches)
        assertEquals(1, run.attempts)
        assertTrue(run.draft.contains("finish(stage2(prepare(text)))"))
    }

    @Test fun disagreementBetweenTriplesNeedsAnOpenAnswer() {
        val library = listOf("Замени точки на дефисы", spaces, normalize).mapIndexed { i, text ->
            TextFragment(i.toString(), revision, FirstDraft.preset(text)!!.text!!)
        }
        val spec = TaskExamples.parse("$goal\nПримеры: «Д.О.М» → «д о м», «Ё.Ж» → «ё ж»\nКонтроль: «-К.И-» → «к и»")!!
        val result = ExampleSearch.from(spec, fragments = library)!!
        assertEquals(ForgeCore.Decision.AMBIGUOUS, result.decision)
        assertEquals("« -Ёж-ёж- »", result.question)
        assertNull(result.program)
        assertNull(result.stages)
    }

    @Test fun cachedIntermediateValuesAreComputedOncePerOpenInput() {
        val calls = mutableListOf<String>()
        val step = ExampleSearch.Program("text", "String", "добавить знак", textOperation = {
            calls.add(it)
            it + "!"
        }) { """$it + "!"""" }
        val spec = TaskExamples.parse("$goal\nПримеры: «А» → «А!!!», «Б» → «Б!!!»\nКонтроль: «В» → «В!!!»")!!
        val result = ExampleSearch.from(spec, fragments = listOf(TextFragment("1", revision, step)))!!
        assertEquals(ForgeCore.Decision.UNIQUE, result.decision)
        assertEquals(listOf("А", "А!", "А!!", "Б", "Б!", "Б!!"), calls)
    }

    @Test fun orderedTriplesRetainVerifiedPrefixesAndAgreeOnOtherInputs() {
        var trials = 0
        var triples = 0
        for (m in 1..16) {
            val library = parts("Умножь число на 2 и прибавь $m", "Умножь число на 4 и вычти 1")
            for (a in library) for (b in library) for (c in library) {
                fun row(x: Int) = IntExamples.Case(x, c.chain.apply(b.chain.apply(a.chain.apply(x))))
                val spec = IntExamples.Spec(goal, "", listOf(0, 1, 3).map(::row),
                    listOf(-7, 9, Int.MIN_VALUE, Int.MAX_VALUE).map(::row))
                val result = ExampleSearch.from(spec, fragments = library)!!
                assertTrue(result.spent <= ForgeCore.Profile.MOBILE.budget)
                assertEquals(ForgeCore.Decision.UNIQUE, result.decision)
                val code = result.program!!.code
                assertEquals(spec.controlCount, spec.check(code, true)?.matched)
                if (result.resumedPairs > 0) triples++
                trials++
            }
        }
        println("Triple search trials=$trials replanned=$triples")
        assertEquals(128, trials)
        assertEquals(128, triples)
    }

    @Test fun archivedChainsSolveANewTaskWithoutCallingTheModel() = runBlocking {
        assertTrue(runCatching { input(task) }.isFailure)
        seed(first)
        seed(second)
        val library = load()
        assertEquals(2, library.size)
        val chat = ForgeDialogue { library }
        assertTrue("фрагментов" in chat.receive("$goal: $pairs", true)!!.message)
        val ready = chat.receive("-45", false)!!
        assertEquals(task, ready.task)
        val approved = input(ready.task!!, library)
        assertTrue(approved.localFirst)
        val compiler = ForgeWiring({ code ->
            assertEquals(expected, code)
            val dir = ForgeArchive.history(folder.root).single { File(it.dir, "forecast-1.json").isFile }.dir
            assertFalse(File(dir, "result-1.json").exists())
            assertEquals("FRAGMENTS", JSONObject(File(dir, "forecast-1.json").readText()).getString("basis"))
            ok
        }, { _, _ -> error("модель") })
        val result = compiler.runArchived(folder.root, approved, { true }) {}
        assertNull(result.stop)
        assertEquals(1, result.attempts)
        assertEquals(1, result.attemptLimit)
        assertEquals(1, result.controlMatches)
        assertTrue("совпало" in result.mirror!!)
        val entry = ForgeArchive.history(folder.root).single { File(it.dir, "forecast-1.json").isFile }
        assertTrue(entry.canExport())
        ZipInputStream(entry.exportZip().inputStream()).use { zip ->
            assertEquals("report.json", zip.nextEntry.name)
            val receipt = zip.readBytes().decodeToString()
            assertTrue(JSONObject(receipt).getBoolean("fragmentComposition"))
            assertFalse(library.any { it.run in receipt })
            assertEquals("final.kt", zip.nextEntry.name)
            assertEquals(expected, zip.readBytes().decodeToString())
        }
        assertEquals(2, load().size)
        val source = ForgeArchive.open(folder.root, ForgeAdmission.TASK_ORDER, library[0].run)
        File(source.dir, "final.kt").appendText(" ")
        assertEquals(1, load().size)
        assertFalse(entry.canExport())
        assertTrue(runCatching { entry.exportZip() }.isFailure)
        assertTrue(runCatching { ForgeArchive.begin(folder.root, approved) }.isFailure)
    }

    @Test fun repairDoesNotTeachTheBookFromPrivateFiles() = runBlocking {
        seed(first)
        seed(second)
        val library = load()
        val original = "// file\nfun score(x: Int): Int = x\n"
        val result = wiring.runArchived(folder.root, input(task, library, original), { true }) {}
        assertNull(result.stop)
        assertEquals(2, result.attempts)
        assertEquals(original.replace("= x", "= ((((x * 2) + 3) * 4) - 1)"), result.draft)
        val file = ForgeArchive.history(folder.root).single { it.isFileRepair }
        assertTrue(file.canExport())
        assertTrue(file.exportZip().isNotEmpty())
        assertEquals(library.map { it.run }, load().map { it.run })
    }

    @Test fun disagreementAsksOnlyWhenBudgetRemains() {
        val pool = parts("Умножь число на 6 и прибавь 1",
            "Ограничь число от 0 до 100 и удвой результат", "Удвой число и прибавь 0")
        fun search(rows: String) = ExampleSearch.from(TaskExamples.parse("$goal\nПримеры: $rows"), fragments = pool)!!
        val split = search("0 → 2, 3 → 38")
        assertEquals(ForgeCore.Decision.AMBIGUOUS, split.decision)
        assertEquals("-10", split.question)
        assertNull(split.program)
        assertNotNull(search("0 → 2, 3 → 38, -10 → 0").program)
        // Если не тратить пробы на пустую встречу, хватает и на вопрос.
        val next = search("1 → 14, 3 → 38")
        assertEquals(ForgeCore.Decision.AMBIGUOUS, next.decision)
        assertEquals("-10", next.question)
        assertNull(next.program)
        assertNotNull(search("1 → 14, 3 → 38, -10 → 0").program)
        // Без этого запаса ни одного прогноза оплатить нельзя.
        val spec = TaskExamples.parse("$goal\nПримеры: 1 → 14, 3 → 38")!!
        val base = ExampleSearch.from(spec)!!
        assertEquals(30, base.spent)
        val cut = FragmentSearch.extend(base, pool, spec, null)
        assertEquals(ForgeCore.Decision.BUDGET, cut.decision)
        assertEquals(ForgeCore.Profile.MOBILE.budget, cut.spent)
        assertNull(cut.program)
        assertNull(cut.question)
        assertNull(search("1 → 5, 3 → 9").composition)
        assertNull(search("1 → 5, 3 → 9, -10 → -17").composition)
    }

    @Test fun hiddenAnswerOnlyScoresTheProposalAndFailedCompositionCannotBeExported() = runBlocking {
        seed(first)
        seed(second)
        val library = load()
        val wrong = input(task.replace("-45", "-44"), library)
        val report = wiring.runArchived(folder.root, wrong, { true }) {}
        assertEquals(expected, report.draft)
        assertEquals(ForgeRun.Stop.SAMPLES, report.stop)
        assertEquals(0, report.controlMatches)
        assertTrue("промах" in report.mirror!!)
        val failed = ForgeWiring({ CompileResult.CompileFailure("", "e: X.kt:1:3 syntax error", 1) },
            { _, _ -> error("модель") }).runArchived(folder.root, input(task, library), { true }) {}
        assertEquals(1, failed.attempts)
        assertNotNull(failed.stop)
        for (entry in ForgeArchive.history(folder.root).filter { File(it.dir, "forecast-1.json").exists() }) {
            assertFalse(entry.canExport())
            assertTrue(runCatching { entry.exportZip() }.isFailure)
        }
        assertEquals(2, load().size)
    }

    @Test fun scopeAndEvidenceBoundThePool() = runBlocking {
        seed(first)
        seed(first)
        assertEquals(1, load().size)
        val cold = FragmentBook()
        cold.refresh(folder.root, revision) { false }
        assertTrue(cold.entries.isEmpty())
        cold.refresh(folder.root, "b".repeat(40)) { true }
        assertTrue(cold.entries.isEmpty())
        seed(second)
        seed("Удвой число и прибавь 9")
        seed("Удвой число и вычти 1")
        assertEquals(3, load().size)
        for (entry in ForgeArchive.history(folder.root)) {
            val file = File(entry.dir, "report.json")
            file.writeText(JSONObject(file.readText()).put("controlMatches", 0).toString())
        }
        assertTrue(load().isEmpty())
    }

    @Test fun archivedRulesByExampleAlsoQualifyButModelAndFailedControlDoNot() = runBlocking {
        val goal = "Напиши функцию по примерам\nПримеры: 1 → 5, 3 → 9, -10 → -17\nКонтроль: -7 → -11"
        val mismatch = wiring.runArchived(folder.root, input(goal.replace("-11", "-12")), { true }) {}
        assertEquals(ForgeRun.Stop.SAMPLES, mismatch.stop)
        val model = ForgeWiring({ ok }, { _, _ -> "fun transform(n: Int): Int = ((n * 2) + 3)" })
        val other = model.runArchived(folder.root, input(goal.replace("по примерам", "для счёта")), { true }) {}
        assertNull(other.stop)
        assertTrue(load().isEmpty())
        val result = wiring.runArchived(folder.root, input(goal), { true }) {}
        assertNull(result.stop)
        assertEquals(result.draft, load().single().program.code)
    }

    @Test fun equivalentOrdersNeedNoQuestionButClampsCannotUseThatShortcut() {
        val both = parts("Удвой число и прибавь 1", "Умножь число на 7 и прибавь 6")
        val spec = TaskExamples.parse("$goal\nПримеры: 1 → 27, 3 → 55")!!
        for (pool in listOf(both, both.reversed())) {
            val result = ExampleSearch.from(spec, fragments = pool)!!
            assertEquals(ForgeCore.Decision.UNIQUE, result.decision)
            assertNull(result.question)
            assertEquals(14 to 13, pool.first().chain.affineAfter(pool.last().chain))
        }
        val clamp = IntChain.parse("Удвой число и ограничь результат от 0 до 100")!!
        assertNull(clamp.affineAfter(both.first().chain))
        assertNull(both.last().chain.affineAfter(clamp))
    }

    @Test fun orderedPairsKeepTheSharedBudgetAndMatchOnOtherInputs() {
        var native = 0
        var solved = 0
        var trials = 0
        for (m in 1..16) {
            val params = listOf(2 to m, (m + 3) to -1, 7 to m + 5)
            val library = params.mapIndexed { i, (k, b) ->
                IntFragment("$i", revision, IntChain.parse("Умножь число на $k и прибавь $b")!!)
            }
            for ((k, b) in params) for ((t, s) in params) {
                fun row(x: Int) = IntExamples.Case(x, (x * k + b) * t + s)
                val spec = IntExamples.Spec(goal, "", listOf(-2, 1, 3).map(::row),
                    listOf(-7, 0, 9, Int.MIN_VALUE, Int.MAX_VALUE).map(::row))
                trials++
                if (ExampleSearch.from(spec)!!.program != null) native++
                val result = ExampleSearch.from(spec, fragments = library)!!
                assertTrue(result.spent <= ForgeCore.Profile.MOBILE.budget)
                val program = result.program ?: continue
                assertEquals(spec.controlCount, spec.check(program.code, true)?.matched)
                val original = FileRepair.read("fun repair(value: Int): Int = value", spec)!!
                val fixed = original.apply(program, spec)!!
                assertEquals(spec.controlCount, spec.check(fixed, true)?.matched)
                solved++
            }
        }
        assertEquals(144, trials)
        assertEquals(1, native)
        assertEquals(144, solved)
    }

    private val spaces = "Напиши функцию, которая заменяет дефисы на пробелы"
    private val normalize = "Напиши функцию, которая убирает пробелы по краям и переводит текст в нижний регистр"
    private val shown = "«-ДОМ-» → «дом», «СИНЕ-ЗЕЛЁНЫЙ» → «сине зелёный»"
    private val answer = "«лён и_мёд,а.б»"

    @Test fun independentReplacementsShareOneResultOnlyDuringCreation() = runBlocking {
        seed("Напиши функцию, которая заменяет точки на дефисы")
        seed("Напиши функцию, которая заменяет запятые на подчёркивания")
        val library = load()
        val rows = "«А.Б,В» → «А-Б_В», «Ё,Ж.» → «Ё_Ж-»"
        val chat = ForgeDialogue { library }
        val question = chat.receive("$goal: $rows", true)!!
        assertTrue(question.message, "равнозначные цепочки" in question.message)
        val task = chat.receive("« -ЛЁН-и_мёд_А-Б- »", false)!!.task!!
        val spec = TaskExamples.parse(task)!!
        for (pool in listOf(library, library.reversed())) {
            val result = ExampleSearch.from(spec, fragments = pool)!!
            assertEquals(ForgeCore.Decision.UNIQUE, result.decision)
            assertEquals(1, result.equivalentOrders)
            assertEquals(1, spec.check(result.program!!.code, hidden = true)?.matched)
            assertTrue(result.spent <= ForgeCore.Profile.MOBILE.budget)
            val repair = ExampleSearch.from(spec, repair = true, fragments = pool)!!
            assertNull(repair.program)
            assertEquals(0, repair.equivalentOrders)
        }
        val r = wiring.runArchived(folder.root, input(task, library), { true }) {}
        assertNull(r.stop)
        assertEquals(1, r.controlMatches)
        val saved = ForgeArchive.history(folder.root).single { File(it.dir, "run.json").readText().contains("\"fragments\"") }
        assertTrue(saved.canExport() && saved.exportZip().isNotEmpty())
        val bad = wiring.runArchived(folder.root, input(task.replace("мёд_А-Б", "мёд_А.Б"), library), { true }) {}
        assertEquals(r.draft, bad.draft)
        assertEquals(ForgeRun.Stop.SAMPLES, bad.stop)
    }

    @Test fun allOrderedPairsOfDifferentSeparatorRules() {
        val names = listOf("точки", "дефисы", "запятые", "подчёркивания", "пробелы")
        val letters = ".-,_ "
        val rules = names.indices.flatMap { i -> names.indices.filter { it != i }.map { j -> i to j } }
        val library = rules.associateWith { (i, j) ->
            TextFragment("$i-$j", revision, FirstDraft.preset("Замени " + names[i] + " на " + names[j])!!.text!!)
        }
        var unique = 0
        var questions = 0
        for (a in rules) for (b in rules) {
            if (a == b) continue
            val parts = listOf(library.getValue(a), library.getValue(b))
            fun row(x: String): String {
                val y = x.replace(letters[a.first], letters[a.second]).replace(letters[b.first], letters[b.second])
                return "«$x» → «$y»"
            }
            val open = "$goal\nПримеры: " + row(letters) + ", " + row("Ё" + letters.reversed())
            val control = "\nКонтроль: " + row("🐾а- б.Ю,_")
            fun solve(prompt: String): ExampleSearch.Result {
                val spec = TaskExamples.parse(prompt + control)!!
                val result = ExampleSearch.from(spec, fragments = parts)!!
                assertTrue(result.spent <= ForgeCore.Profile.MOBILE.budget)
                result.program?.let { assertEquals(1, spec.check(it.code, hidden = true)?.matched) }
                return result
            }
            val result = solve(open)
            if (result.program != null) unique++ else {
                assertEquals(ForgeCore.Decision.AMBIGUOUS, result.decision)
                assertEquals("« Ёж и ёж »", result.question)
                assertNotNull(solve(open + ", " + row(" Ёж и ёж ")).program)
                questions++
            }
        }
        assertEquals(376, unique)
        assertEquals(4, questions)
    }

    @Test fun trimMovesOnlyWhenTheSameCharactersAreRemoved() = runBlocking {
        seed("Напиши функцию, которая заменяет точки на дефисы")
        seed("Напиши функцию, которая убирает пробелы по краям")
        val library = load()
        val open = "« А.Б » → «А-Б», « Ё.Ж » → «Ё-Ж»"
        val chat = ForgeDialogue { library }
        val ask = chat.receive("$goal: $open", true)!!
        assertTrue(ask.message, "равнозначные цепочки" in ask.message)
        val task = chat.receive("«-ЛЁН-и_мёд,А-Б-»", false)!!.task!!
        val spec = TaskExamples.parse(task)!!
        assertNull(ExampleSearch.from(spec, repair = true, fragments = library)!!.program)
        val run = wiring.runArchived(folder.root, input(task, library), { true }) {}
        assertNull(run.stop)
        assertEquals(1, run.controlMatches)
        val saved = ForgeArchive.history(folder.root).single { File(it.dir, "run.json").readText().contains("\"fragments\"") }
        assertTrue(saved.canExport() && saved.exportZip().isNotEmpty())
    }

    @Test fun outputAtTheEdgeCanSeparateOrdersEvenIfTheUsualProbesMissIt() {
        val trim = "Убери пробелы по краям"
        for ((name, symbol) in listOf("точки" to '.', "дефисы" to '-', "запятые" to ',', "подчёркивания" to '_')) {
            val library = listOf("Замени $name на пробелы", trim).mapIndexed { i, text ->
                TextFragment(i.toString(), revision, FirstDraft.preset(text)!!.text!!)
            }
            val open = "$goal\nПримеры: « А${symbol}Б » → «А Б», « В${symbol}Г » → «В Г»"
            val question = "«${symbol}А$symbol»"
            for (pool in listOf(library, library.reversed())) {
                fun find(text: String) = ExampleSearch.from(TaskExamples.parse(text), fragments = pool)!!
                val before = find(open)
                assertEquals(ForgeCore.Decision.AMBIGUOUS, before.decision)
                assertNull(before.program)
                assertEquals(question, before.question)
                val solved = listOf(" А ", "А").map { answer ->
                    val result = find("$open, $question → «$answer»")
                    assertTrue(result.spent <= ForgeCore.Profile.MOBILE.budget)
                    val op = StringExamples.parse(result.program!!.code)!!
                    assertEquals(answer, op("${symbol}А$symbol"))
                    op("${symbol}В$symbol")
                }
                assertEquals(listOf(" В ", "В"), solved)
            }
        }
    }

    @Test fun aQuestionAboutCaseReachesBothDraftsAndTheArchive() = runBlocking {
        seed(normalize)
        seed("Замени точки на запятые")
        val pool = load()
        assertEquals(2, pool.size)
        val probe = "А.Σ"
        val open = "$goal: «А.Б» → «а,б», «Е.Ё» → «е,ё»"
        fun answer(x: String, first: Boolean) = if (first) x.trim().lowercase().replace('.', ',')
            else x.replace('.', ',').trim().lowercase()
        val sensitive = answer(probe, true) != answer(probe, false)
        for (lowerFirst in listOf(true, false)) {
            val chat = ForgeDialogue { pool }
            val question = chat.receive(open, true)!!
            assertNull(question.task)
            if (!sensitive) {
                assertFalse(probe in question.message)
                continue
            }
            assertTrue(question.message, probe in question.message)
            val control = chat.receive("«${answer(probe, lowerFirst)}»", false)!!
            assertTrue(control.message, "отдельной" in control.message)
            val held = " -ЛЁН-и_мёд,А.Б- "
            val ready = chat.receive("«${answer(held, lowerFirst)}»", false)!!
            val approved = input(ready.task!!, pool)
            val report = wiring.runArchived(folder.root, approved, { true }) {}
            assertNull(report.stop)
            assertEquals(1, report.controlMatches)
            assertTrue(ForgeArchive.history(folder.root).first().canExport())
        }
    }

    @Test fun trimHistorySurvivesLaterChangesToTheSameSymbol() {
        fun form(suffix: String) = StringExamples.textForm("fun f(x: String): String = x$suffix")
        val toSpace = ".replace('.', ' ')"
        val toDash = ".replace(' ', '-')"
        val trim = ".trim()"
        val early = form(trim + toSpace + toDash)!!
        val late = form(toSpace + trim + toDash)!!
        assertEquals(early.mapping, late.mapping)
        assertNotEquals(early, late)
        assertEquals(listOf(emptySet<Char>()), early.trims)
        assertEquals(listOf(setOf('.')), late.trims)
        assertEquals(form(trim), form(trim + trim))
        assertEquals(form(trim + ".replace('.', '-')"), form(".replace('.', '-')" + trim))
        assertNotEquals(form(toSpace + trim), form(trim + toSpace))
        for (blocked in listOf(".uppercase()", ".lowercase()", ".replace(\".-\", \"__\")"))
            assertNull(form(trim + blocked))
    }

    @Test fun replacementTablesPreserveCascadesAndRejectUnknownOperations() {
        fun table(suffix: String) = StringExamples.textForm("fun f(x: String): String = x$suffix")
            ?.takeIf { it.trims.isEmpty() }?.mapping
        val a = ".replace('.', '-')"
        val b = ".replace('-', '_')"
        assertEquals(mapOf('.' to '_', '-' to '_'), table(a + b))
        assertNotEquals(table(a + b), table(b + a))
        assertEquals(table(a), table(a + a))
        for (suffix in listOf(".trim()", ".lowercase()", ".uppercase()", ".replace(\".-\", \"__\")", ".unknown()"))
            assertNull(suffix, table(a + suffix))
        val library = listOf("Замени точки на дефисы", "Замени дефисы на подчёркивания").mapIndexed { i, text ->
            TextFragment(i.toString(), revision, FirstDraft.preset(text)!!.text!!)
        }
        val spec = TaskExamples.parse("$goal\nПримеры: «А-Б» → «А_Б», «В-Г» → «В_Г»")
        val ambiguous = ExampleSearch.from(spec, fragments = library)!!
        assertNull(ambiguous.program)
        assertEquals(ForgeCore.Decision.AMBIGUOUS, ambiguous.decision)
    }

    @Test fun stringAssemblyUsesOnlyItsOwnTypeAndKeepsTheOriginalFile() = runBlocking {
        seed(spaces)
        seed(first)
        seed(second)
        seed(normalize)
        val library = load()
        assertEquals(2, library.count { it is TextFragment })
        assertEquals(2, library.count { it is IntFragment })
        assertTrue(input(task, library).participants.all { it is IntFragment })
        val chat = ForgeDialogue { library }
        val question = chat.receive("$goal: $shown", true)!!
        assertTrue(question.message, " -ЛЁН-и_мёд,А.Б- " in question.message)
        val request = chat.receive(answer, false)!!.task!!
        assertTrue(runCatching { input(request) }.isFailure)
        val approved = input(request, library)
        assertTrue(approved.participants.all { it is TextFragment })
        assertTrue(approved.search!!.spent <= 43)
        val r = wiring.runArchived(folder.root, approved, { true }) {}
        assertNull(r.stop)
        assertEquals(1, r.controlMatches)
        assertEquals(1, r.attempts)
        assertTrue("finish(prepare(text))" in r.draft)
        assertTrue("private fun prepare(text: String): String = text.replace('-', ' ')" in r.draft)
        assertTrue("private fun finish(text: String): String = text.trim().lowercase()" in r.draft)
        val before = "// Из файла\r\nfun fix(s: String): String = s.trim()\r\n"
        val fixed = wiring.runArchived(folder.root, input(request, library, before), { true }) {}
        assertNull(fixed.stop)
        assertEquals(2, fixed.attempts)
        assertEquals(before.replace("s.trim()", "s.replace('-', ' ').trim().lowercase()"), fixed.draft)
        val results = ForgeArchive.history(folder.root).filter { File(it.dir, "run.json").readText().contains("\"fragments\"") }
        assertEquals(2, results.size)
        assertTrue(results.all { it.canExport() && it.exportZip().isNotEmpty() })
        assertEquals(library.map { it.run }, load().map { it.run })
        val failed = wiring.runArchived(folder.root, input(request.replace(answer, "«нет»"), library), { true }) {}
        assertEquals(r.draft, failed.draft)
        assertEquals(ForgeRun.Stop.SAMPLES, failed.stop)
        assertFalse(ForgeArchive.history(folder.root).filter { File(it.dir, "forecast-1.json").isFile }.all { it.canExport() })
    }

    @Test fun punctuationComesOnlyFromKnownOperationsAndDoesNotMaskQualifiers() {
        val symbols = mapOf("пробелы" to ' ', "дефисы" to '-', "подчеркивания" to '_', "точки" to '.', "запятые" to ',')
        for ((name, from) in symbols) for ((other, to) in symbols) {
            val text = "Замени $name на $other"
            val preset = FirstDraft.preset(text)
            if (from == to) {
                assertNull(preset)
                continue
            }
            val spec = TaskExamples.parse("$text\nПримеры: ${preset!!.shown}\nКонтроль: ${preset.held}") as StringExamples.Spec
            val program = FirstDraft.textProgram(spec)!!
            assertEquals(FirstDraft.create(spec), program.code)
            assertEquals(1, spec.check(program.code, true)?.matched)
            val sample = " ,Тест-_., "
            assertEquals(sample.replace(from, to), StringExamples.parse(program.code)!!(sample))
        }
        for (text in listOf("$spaces только в начале", "Не замени дефисы на точки", "Замени буквы на точки",
            "Замени дефисы на пробелы и удали файл", "Замени дефисы на «x»", "Замени точки на пробелы дважды")) {
            assertNull(text, FirstDraft.preset(text))
        }
    }

    @Test fun stringOrderIsResolvedByDifferentAnswersAndClosedRulesStayClosed() = runBlocking {
        seed(spaces)
        seed(normalize)
        val pool = load()
        val chat = ForgeDialogue { pool }
        val q = chat.receive("$goal: «А-Б» → «а б», «В-Г» → «в г»", true)!!
        assertTrue(q.message, " -Ёж-ёж- " in q.message)
        assertTrue("отдельной" in chat.receive("«ёж ёж»", false)!!.message)
        val request = chat.receive(answer, false)!!.task!!
        val result = input(request, pool).search!!
        assertTrue(result.program!!.code.contains(".replace('-', ' ').trim()"))
        val simple = TaskExamples.parse("$goal\nПримеры: «1» → «1», «2» → «2»")
        assertNull(ExampleSearch.from(simple, fragments = pool)!!.composition)
        seed(first)
        val mixed = FragmentBook.snapshot(load())
        assertTrue(runCatching { FragmentBook.restore(folder.root, revision, mixed) }.isFailure)
    }

    private val longGoal = "Напиши функцию, которая удваивает число, ограничивает результат от 0 до 10, " +
        "прибавляет 3, умножает на 4, вычитает 1 и удваивает результат"

    @Test fun dialogueSplitsAfterClampAndArchiveRechecksBothHelpers() = runBlocking {
        val request = ForgeDialogue().receive(longGoal, true)!!.task!!
        assertTrue("3 → 70" in request && "-7 → 22" in request)
        val approved = input(request)
        assertTrue(approved.localFirst && approved.participants.isEmpty())
        assertTrue("от 0 до 10. 2) прибавить 3" in approved.localSteps!!)
        val r = wiring.runArchived(folder.root, approved, { true }) {}
        assertNull(r.stop)
        assertEquals(1, r.attemptLimit)
        assertEquals(1, r.attempts)
        assertEquals(4, r.exampleMatches)
        assertEquals(1, r.controlMatches)
        assertTrue(r.samples.any { "промежуточные значения" in it })
        assertTrue("private fun prepare(n: Int): Int = (n * 2).coerceIn(0, 10)" in r.draft)
        val entry = ForgeArchive.history(folder.root).single()
        assertTrue(entry.canExport())
        assertTrue(load().isEmpty())
        ZipInputStream(entry.exportZip().inputStream()).use { zip ->
            assertEquals("report.json", zip.nextEntry.name)
            assertEquals(2, JSONObject(zip.readBytes().decodeToString()).getInt("stages"))
            assertEquals("final.kt", zip.nextEntry.name)
            assertEquals(r.draft, zip.readBytes().decodeToString())
        }
        val forged = r.draft.replace("finish(prepare(n))", "prepare(finish(n))")
        File(entry.dir, "draft-1.kt").writeText(forged)
        File(entry.dir, "final.kt").writeText(forged)
        val report = File(entry.dir, "report.json")
        report.writeText(JSONObject(report.readText()).put("finalHash", ForgeIntake.checklistRef(forged)).toString())
        assertFalse(entry.canExport())
        assertTrue(runCatching { entry.exportZip() }.isFailure)
    }

    @Test fun hiddenAnswerDoesNotChangeTheSplitAndCoolingStopsBeforeCompilation() = runBlocking {
        val task = ForgeDialogue().receive(longGoal, true)!!.task!!
        val original = input(task)
        val wrong = input(task.replace("-7 → 22", "-7 → 23"))
        val r = wiring.runArchived(folder.root, wrong, { true }) {}
        assertEquals(original.stages!!.code, r.draft)
        assertEquals(ForgeRun.Stop.SAMPLES, r.stop)
        assertEquals(0, r.controlMatches)
        assertFalse(ForgeArchive.history(folder.root).single().canExport())
        assertTrue(runCatching { input(task.replace("3 → 70", "3 → 71")) }.isFailure)
        assertTrue(runCatching { input(task.substringBefore("\nКонтроль")) }.isFailure)
        var gates = 0
        val stopped = wiring.runArchived(folder.root, original, { ++gates == 1 }) {}
        assertEquals(ForgeRun.Stop.COOLING, stopped.stop)
        assertEquals(0, stopped.attempts)
    }

    @Test fun aConstantFinalAnswerCannotHideABrokenFirstStage() {
        val spec = TaskExamples.parse("Умножь на ноль\nПримеры: 1 → 0, 2 → 0\nКонтроль: 3 → 0")!!
        val bad = ExampleSearch.Program("n", "Int", "удвоить", intOperation = { it * 2 }) { "($it + 1)" }
        val zero = IntChain.compose(0, 0, false).program()
        assertEquals(2, spec.check("fun f(n: Int): Int = (n + 1) * 0", false)?.matched)
        val stages = StagePlan(bad, zero)
        assertFalse(stages.matchesOpen(spec))
        assertNull(stages.check(stages.code, spec, true))
    }

    @Test fun onlyRecognizedChainsWithinTheMobileBudgetSplit() {
        fun goal(n: Int) = "Напиши функцию, которая " + List(n) { "прибавляет 2" }.joinToString(", ")
        for (n in 2..IntChain.limit + 1) {
            assertEquals(n in 2..4, IntChain.parse(goal(n)) != null)
            assertEquals(n in 5..IntChain.limit, IntChain.split(goal(n)) != null)
            if (n !in 5..IntChain.limit) continue
            val spec = TaskExamples.parse(ForgeDialogue().receive(goal(n), true)!!.task!!)!!
            val plan = StagePlan.from(spec, null)!!
            assertEquals((n + 3) / 4, plan.count)
            assertTrue(plan.matchesOpen(spec))
            assertEquals(3 + 2 * n, (spec as IntExamples.Spec).examples.first().expected)
            assertEquals(1, plan.check(plan.code, spec, true)?.matched)
            assertNull(plan.check(plan.code + "\nfun extra() = 0", spec, false))
        }
        for (suffix in listOf(", если число положительное", ", удваивает исходное число", ", удаляет файл"))
            assertNull(IntChain.split(goal(5) + suffix))
        val chat = ForgeDialogue()
        chat.askGoal("file")
        assertNull(chat.receive(longGoal, true)!!.task)
    }

    private fun repairRequest(): String {
        val chat = ForgeDialogue()
        chat.askGoal("selected.kt", stagedFile = true)
        val ready = chat.receive(longGoal, false)!!
        assertEquals("selected.kt", ready.selected)
        return ready.task!!
    }

    @Test fun stageRepairKeepsTheOtherHelperAndLineEndingsAndReplaysBeforeExport() = runBlocking {
        val request = repairRequest()
        val correct = input(request).stages!!.code.replace("\n", "\r\n") + "\r\n"
        val original = correct.replace("n * 2", "n * 3")
        val approved = input(request, code = original)
        assertEquals("prepare", approved.stageRepair!!.changes.single().helper)
        assertEquals(1, approved.stageRepair!!.changes.single().example)
        val sent = mutableListOf<String>()
        val compiler = ForgeWiring({ code -> sent.add(code); ok }, { _, _ -> error("модель") })
        val result = compiler.runArchived(folder.root, approved, { true }) {}
        assertNull(result.stop)
        assertEquals(listOf(original, correct), sent)
        assertEquals(4, result.exampleMatches)
        assertEquals(1, result.controlMatches)
        assertTrue(result.samples.any { "prepare" in it && "№1" in it })
        assertTrue(load().isEmpty())
        val entry = ForgeArchive.history(folder.root).single()
        assertTrue(entry.canExport())
        ZipInputStream(entry.exportZip().inputStream()).use { zip ->
            assertEquals("report.json", zip.nextEntry.name)
            val receipt = JSONObject(zip.readBytes().decodeToString())
            assertEquals("CORE", receipt.getString("finalOrigin"))
            assertTrue(receipt.getBoolean("stageRepair"))
            assertEquals("final.kt", zip.nextEntry.name)
            assertEquals(correct, zip.readBytes().decodeToString())
            assertEquals("changes.txt", zip.nextEntry.name)
            val diff = zip.readBytes().decodeToString()
            assertTrue("prepare" in diff && "finish" !in diff)
        }
        val forged = correct.replace("n + 3", "n + 4")
        assertNotEquals(correct, forged)
        File(entry.dir, "draft-2.kt").writeText(forged)
        File(entry.dir, "final.kt").writeText(forged)
        val row = File(entry.dir, "report.json")
        row.writeText(JSONObject(row.readText()).put("finalHash", ForgeIntake.checklistRef(forged)).toString())
        assertFalse(entry.canExport())
        assertTrue(runCatching { entry.exportZip() }.isFailure)
    }

    @Test fun secondStageChangesOnlyOnOpenEvidenceAndHiddenFailureBlocksExport() = runBlocking {
        val request = repairRequest()
        val correct = input(request).stages!!.code
        val original = correct.replace("n + 3", "n + 4")
        val wrong = input(request.replace("-7 → 22", "-7 → 23"), code = original)
        assertEquals("finish", wrong.stageRepair!!.changes.single().helper)
        val failed = wiring.runArchived(folder.root, wrong, { true }) {}
        assertEquals(ForgeRun.Stop.SAMPLES, failed.stop)
        assertEquals(2, failed.attempts)
        assertEquals(correct, failed.draft)
        assertEquals(0, failed.controlMatches)
        assertFalse(ForgeArchive.history(folder.root).single().canExport())
        val success = wiring.runArchived(folder.root, input(request, code = original), { true }) {}
        assertEquals(failed.draft, success.draft)
        assertNull(success.stop)
        assertEquals(1, ForgeArchive.history(folder.root).count { it.canExport() })
    }

    @Test fun refusesUnprovenSecondChangesUnsupportedBodiesAndEquivalentAlternatives() {
        val request = repairRequest()
        val correct = input(request).stages!!.code
        for (invalid in listOf(
            correct.replace("n * 2", "n * 3").replace("n + 3", "n + 3 + 0"),
            correct.replace("n * 2", "n + n").replace("n + 3", "n + 4"),
            correct.replace("n * 2", "n * 3").replace("fun finish", "fun fake"),
            correct.replace("n * 2", "n + n"),
            correct.replace("n * 2", "n * 2) + error(1"),
            correct.replace("n * 2", "n / 0"),
            correct.replace("finish(prepare(n))", "prepare(finish(n))"),
            correct.replace("fun prepare", "fun fake"),
            correct + "\nfun extra() = 0",
            correct.replaceFirst("\n", "\r\n")
        )) assertTrue(invalid, runCatching { input(request, code = invalid) }.isFailure)
    }

    @Test fun catchesMaskedErrorAndDoesNotRewriteHealthyFile() = runBlocking {
        val goal = "Напиши функцию, которая удваивает число, прибавляет 3, умножает на 0, вычитает 1 и удваивает"
        val request = ForgeDialogue().receive(goal, true)!!.task!!
        val correct = input(request).stages!!.code
        val faulty = correct.replace("n * 2", "n * 3")
        val fixed = wiring.runArchived(folder.root, input(request, code = faulty), { true }) {}
        assertEquals(correct, fixed.draft)
        assertNull(fixed.stop)
        assertEquals(2, fixed.attempts)
        val clean = wiring.runArchived(folder.root, input(request, code = correct), { true }) {}
        assertNull(clean.stop)
        assertEquals(1, clean.attempts)
        assertEquals(1, ForgeArchive.history(folder.root).count { it.canExport() })
    }

    @Test fun coolingOrCompilerFailureCannotReleaseAnUntestedChange() = runBlocking {
        val request = repairRequest()
        val original = input(request).stages!!.code.replace("n * 2", "n * 3")
        val approved = input(request, code = original)
        var calls = 0
        val compiler = ForgeWiring({ calls++; ok }, { _, _ -> error("модель") })
        val cold = compiler.runArchived(folder.root, approved, { calls == 0 }) {}
        assertEquals(ForgeRun.Stop.COOLING, cold.stop)
        assertEquals(original, cold.draft)
        assertEquals(1, calls)
        for (failure in 1..2) {
            var n = 0
            val broken = ForgeWiring({ if (++n == failure)
                CompileResult.CompileFailure("", "e: X.kt:3:3 syntax error", 1) else ok }, { _, _ -> error("модель") })
            val result = broken.runArchived(folder.root, approved, { true }) {}
            assertNotNull(result.stop)
            assertEquals(failure, result.attempts)
        }
        assertFalse(ForgeArchive.history(folder.root).any { it.canExport() })
    }

    @Test fun stagedTextRepairRequiresTheOriginalLibraryAndKeepsTheFirstFunction() = runBlocking {
        seed(spaces)
        seed(normalize)
        val library = load()
        val chat = ForgeDialogue { library }
        chat.askGoal("sample.kt", stagedFile = true)
        chat.receive("$goal: $shown", true)
        val request = chat.receive(answer, false)!!.task!!
        val correct = input(request, library).stages!!.code
        val original = correct.replace("trim().lowercase()", "trim().uppercase()")
        assertTrue(runCatching { input(request, code = original) }.isFailure)
        val approved = input(request, library, original)
        assertEquals("finish", approved.stageRepair!!.changes.single().helper)
        val result = wiring.runArchived(folder.root, approved, { true }) {}
        assertNull(result.stop)
        assertEquals(correct, result.draft)
        assertEquals(1, result.controlMatches)
        val entry = ForgeArchive.history(folder.root).single { it.isFileRepair }
        assertTrue(entry.canExport() && entry.exportZip().isNotEmpty())
        val source = ForgeArchive.open(folder.root, ForgeAdmission.TASK_ORDER, library[0].run)
        File(source.dir, "final.kt").appendText(" ")
        assertFalse(entry.canExport())
    }

    private val unclear = "$longGoal\nПримеры: 3 → 70, 0 → 22.\nКонтроль: -7 → 22"

    private fun questionFor(request: String, original: String, library: List<ForgeFragment> = emptyList()): StagePlan.Question {
        val refusal = runCatching { input(request, library, original) }.exceptionOrNull()
        assertTrue(refusal.toString(), refusal is StagePlan.Question)
        return refusal as StagePlan.Question
    }

    @Test fun stageQuestionUsesTheFinalAnswerAndReturnsToTheSameFile() = runBlocking {
        val plan = input(unclear).stages!!
        val original = plan.code.replace("0, 10", "0, 8")
        val question = questionFor(unclear, original)
        assertEquals("101", question.input)
        assertEquals("86", question.original)
        assertEquals("102", question.proposed)
        assertEquals(4, question.spent)
        val chat = ForgeDialogue()
        val message = chat.askStage(unclear, "chosen.kt", question)
        assertNull(message.task)
        assertTrue("101" in message.message && "102" !in message.message && "86" !in message.message)
        assertTrue(ForgeArchive.history(folder.root).isEmpty())
        val reply = chat.receive("Получится 102.", false)!!
        assertFalse(chat.active)
        assertEquals("chosen.kt", reply.selected)
        assertEquals(unclear.replace("0 → 22.", "0 → 22, 101 → 102"), reply.task)
        val approved = input(reply.task!!, code = original)
        val current = approved.stageRepair!!.plan
        assertTrue(reply.question!!.matches(original, current))
        assertFalse(reply.question!!.matches(original + "\n", current))
        assertFalse(reply.question!!.matches(original, input(unclear.replace("от 0 до 10", "от 0 до 9")).stages as StagePlan))
        assertFalse(reply.question!!.matches(original, null))
        assertEquals(3, approved.stageRepair!!.changes.single().example)
        val result = wiring.runArchived(folder.root, approved, { true }) {}
        assertNull(result.stop)
        assertEquals(plan.code, result.draft)
        assertEquals(3, result.exampleMatches)
        assertEquals(1, result.controlMatches)
        assertTrue(ForgeArchive.history(folder.root).single().exportZip().isNotEmpty())
    }

    @Test fun onlyAnAnswerSupportingThePlanCanContinueAndOnlyOnce() {
        val original = input(unclear).stages!!.code.replace("0, 10", "0, 8")
        val q = questionFor(unclear, original)
        val chat = ForgeDialogue()
        for (answer in listOf("86", "99", "отмена", "да", "Что нового?", "101 → 102, 9 → 100")) {
            chat.askStage(unclear, "file", q)
            val reply = chat.receive(answer, false)
            assertNull(reply?.task)
            if (answer == "86") assertTrue("исходная" in reply!!.message)
            if (answer == "99") assertTrue("Ни один" in reply!!.message)
            assertFalse(chat.active)
            assertNull(chat.receive("102", false))
        }
        chat.askStage(unclear, "old.kt", q)
        chat.clear()
        assertNull(chat.receive("102", false))
    }

    @Test fun noQuestionForEquivalentProgramsMaskedDifferencesOrExhaustedSearch() {
        val spec = TaskExamples.parse(unclear)!!
        val plan = input(unclear).stages as StagePlan
        val changed = plan.code.replace("0, 10", "0, 8")
        for (budget in 0..3) {
            val refusal = runCatching { plan.repair(changed, spec, budget) }.exceptionOrNull()
            assertTrue(refusal is IllegalArgumentException && refusal !is StagePlan.Question)
        }
        val identical = plan.code.replace("n * 2", "n + n")
        val maskedGoal = "Напиши функцию, которая удваивает число, прибавляет 3, умножает на 0, вычитает 1 и удваивает"
        val masked = "$maskedGoal\nПримеры: 0 → -2, 1 → -2\nКонтроль: 3 → -2"
        val code = input(masked).stages!!.code.replace("n * 2", "n.coerceIn(0, 1) * 2")
        val full = unclear + (11..19).joinToString("") { ", $it → 102" }
        for ((request, file) in listOf(unclear to identical, masked to code, full to changed)) {
            val refusal = runCatching { input(request, code = file) }.exceptionOrNull()
            assertTrue(refusal is IllegalArgumentException && refusal !is StagePlan.Question)
        }
    }

    @Test fun controlsAreNeverProbedOrUsedToChooseTheRepair() = runBlocking {
        val request = unclear.replace("-7 → 22", "101 → 102")
        val plan = input(request).stages!!
        val original = plan.code.replace("0, 10", "0, 8")
        for (answer in listOf("102", "86")) {
            val task = request.replace("101 → 102", "101 → $answer")
            val q = questionFor(task, original)
            assertEquals("10", q.input)
            assertEquals("102", q.proposed)
            val chat = ForgeDialogue()
            chat.askStage(task, "file", q)
            val revised = chat.receive("102", false)!!.task!!
            assertTrue(revised.endsWith("Контроль: 101 → $answer"))
            val result = wiring.runArchived(folder.root, input(revised, code = original), { true }) {}
            assertEquals(plan.code, result.draft)
            assertEquals(if (answer == "102") null else ForgeRun.Stop.SAMPLES, result.stop)
        }
        assertEquals(1, ForgeArchive.history(folder.root).count { it.canExport() })
    }

    @Test fun stagedTextQuestionKeepsSpacesAndUsesTheRemainingBudget() = runBlocking {
        seed(spaces)
        seed(normalize)
        val library = load()
        val task = "$goal\nПримеры: $shown\nКонтроль: « -ЛЁН-и_мёд,А.Б- » → $answer"
        val before = input(task, library)
        val good = before.stages!!.code
        val old = good.replace("text.trim()", "text.replace('ж', 'х').trim()")
        val q = questionFor(task, old, library)
        assertTrue(q.spent + before.search!!.spent <= ForgeCore.Profile.MOBILE.budget)
        assertEquals("« -Ёж-ёж- »", q.input)
        assertEquals("«ёж ёж»", q.proposed)
        val chat = ForgeDialogue { library }
        assertTrue(q.input in chat.askStage(task, "filter.kt", q).message)
        val reply = chat.receive("«ёж ёж»", false)!!
        val approved = input(reply.task!!, library, old)
        assertEquals("finish", approved.stageRepair!!.changes.single().helper)
        val result = wiring.runArchived(folder.root, approved, { true }) {}
        assertNull(result.stop)
        assertEquals(good, result.draft)
        assertEquals(1, result.controlMatches)
        assertTrue(ForgeArchive.history(folder.root).single { it.isFileRepair }.canExport())
    }

    @Test fun sharedRefutationCanGuideSeparateNewExamples() = runBlocking {
        val goal = "Напиши функцию, которая удваивает число, ограничивает результат от 0 до 10, " +
            "прибавляет 3, ограничивает результат от 4 до 20 и удваивает результат."
        val first = "$goal Примеры: 5 → 26, 0 → 8. Контроль: 3 → 18"
        val old = input(first).stages!!.code.replace("0, 10", "0, 8").replace("4, 20", "5, 12")
        val request = input(first, code = old)
        val boards = request.stageRepair!!.boards!!
        assertEquals(1, boards.firstFailed)
        assertEquals(1, boards.secondFailed)
        assertNull(wiring.runArchived(folder.root, request, { true }) {}.stop)
        val history = ForgeArchive.ProbeHistory()
        history.refresh(folder.root) { true }
        val text = "$goal Примеры: -2 → 8, 8 → 26. Контроль: 2 → 14"
        val next = ForgeAdmission.read(ForgeAdmission.REPAIR_ORDER, old, text, null, ::asset, emptyList(), history.order)
        val fresh = next.stageRepair!!.boards!!
        assertTrue(fresh.preferred)
        assertEquals(1, fresh.firstFailed)
        assertEquals(2, fresh.secondFailed)
    }

    @Test fun transferUsesNewExamplesInTheSameDocumentOnly() = runBlocking {
        val goal = "Напиши функцию, которая удваивает число, ограничивает результат от 0 до 10, " +
            "прибавляет 3, ограничивает результат от 4 до 20 и удваивает результат."
        val first = "$goal Примеры: 0 → 8, 5 → 26. Контроль: 3 → 18"
        val next = "$goal Примеры: 8 → 26, -2 → 8. Контроль: 2 → 14"
        val correct = input(first).stages!!.code
        val document = "content://local/folder/selected.kt"
        fun old(limit: Int) = correct.replace("0, 10", "0, $limit").replace("4, 20", "5, 20")
        val history = ForgeArchive.ProbeHistory()
        fun read(task: String, limit: Int, uri: String = document) = ForgeAdmission.read(
            ForgeAdmission.REPAIR_ORDER, old(limit), task, null, ::asset, emptyList(), history.order.forDocument(uri))
        val prior = read(first, 8)
        val before = read(next, 7).stageRepair!!
        assertFalse(before.boards!!.preferred)
        assertNull(wiring.runArchived(folder.root, prior, { true }) {}.stop)
        history.refresh(folder.root) { true }
        val again = read(next, 8).stageRepair!!
        assertEquals(ProbeOrder.Advice.EXACT, again.advice)
        val request = read(next, 7)
        val transfer = request.stageRepair!!
        assertNotEquals(again.pairScope, transfer.pairScope)
        assertEquals(ProbeOrder.Advice.SHAPE, transfer.advice)
        assertTrue("По сходству операций" in transfer.diagnosis())
        assertEquals(2, transfer.boards!!.firstFailed)
        assertEquals(1, transfer.boards!!.secondFailed)
        assertTrue(transfer.boards!!.evaluations < before.boards!!.evaluations)
        assertEquals(before.fixed, transfer.fixed)
        assertFalse(read(next, 7, "content://local/other/selected.kt").stageRepair!!.boards!!.preferred)
        assertFalse(read(next, 11).stageRepair!!.boards!!.preferred)
        assertNull(input(next, code = old(7)).stageRepair!!.pairShape)
        val wrong = read(next.replace("2 → 14", "2 → 15"), 7)
        assertTrue(wrong.stageRepair!!.boards!!.preferred)
        assertEquals(ForgeRun.Stop.SAMPLES, wiring.runArchived(folder.root, wrong, { true }) {}.stop)
        history.refresh(folder.root) { true }
        assertEquals(ProbeOrder.Advice.SHAPE, read(next, 7).stageRepair!!.advice)
        val report = wiring.runArchived(folder.root, request, { true }) {}
        assertNull(report.stop)
        assertEquals(correct, report.draft)
        assertEquals(1, report.controlMatches)
        assertEquals(2, ForgeArchive.history(folder.root).count { it.canExport() })
        val probes = folder.root.walk().filter { it.name == "report.json" }
            .mapNotNull { JSONObject(it.readText()).optJSONObject("pairProbe") }.toList()
        assertEquals(2, probes.size)
        assertTrue(probes.all { it.getString("shape") == transfer.pairShape && !it.toString().contains(document) })
    }

    @Test fun shapeCannotOutvoteExactRefusalOrMixDifferentChanges() {
        val order = ProbeOrder(pairs = mapOf("old" to false, "same" to true),
            shapes = mapOf("shared" to setOf(true), "mixed" to setOf(true, false)))
        assertEquals(ProbeOrder.Advice.REFUTED, order.advice("old", "shared"))
        assertEquals(ProbeOrder.Advice.EXACT, order.advice("same", "mixed"))
        assertEquals(ProbeOrder.Advice.CONFLICT, order.advice("new", "mixed"))
        fun shape(old: String, new: String, scope: String = "same") =
            CodePrototype.pairShape(scope, listOf(old), listOf(new))
        val a = shape("n * 8", "n * 10")
        assertEquals(a, shape("n * 7", "n * 11"))
        assertNotEquals(a, shape("n * 7", "n * 11", "other"))
        assertNotEquals(a, shape("n * -8", "n * 10"))
        assertNotEquals(a, shape("n + 8", "n + 10"))
        assertNotEquals(a, shape("n * 0", "n * 10"))
        assertNotEquals(shape("replace('a','b')", "replace('b','b')"),
            shape("replace('a','b')", "replace('a','b')"))
    }

    @Test fun compareShapeWithExactLookupAcrossChangedBounds() = runBlocking {
        // Меняем сразу исходник, требование и порядок входов. Это одна
        // семья задач. Полный цикл компиляции в число шагов не входит.
        val doc = "content://local/limits.kt"
        fun request(cap: Int, reverse: Boolean): String {
            val cases = listOf("-2 → 8", "9 → ${(cap + 3) * 2}")
            val examples = (if (reverse) cases.reversed() else cases).joinToString(", ")
            return "Напиши функцию, которая удваивает число, ограничивает результат от 0 до $cap, " +
                "прибавляет 3, ограничивает результат от 4 до 20 и удваивает результат. " +
                "Примеры: $examples. Контроль: 2 → 14"
        }
        fun candidate(cap: Int, wrong: Int, reverse: Boolean, order: ProbeOrder): ForgeAdmission.Input {
            val text = request(cap, reverse)
            val original = input(text).stages!!.code.replace("0, $cap", "0, $wrong").replace("4, 20", "5, 20")
            return ForgeAdmission.read(ForgeAdmission.REPAIR_ORDER, original, text, null, ::asset,
                emptyList(), order.forDocument(doc))
        }
        val empty = ProbeOrder()
        val prior = candidate(10, 8, false, empty)
        assertNull(wiring.runArchived(folder.root, prior, { true }) {}.stop)
        val history = ForgeArchive.ProbeHistory()
        history.refresh(folder.root) { true }
        val exact = ProbeOrder(pairs = mapOf(prior.stageRepair!!.pairScope!! to true))
        var previous = 0
        var transferred = 0
        var count = 0
        for (cap in 11..16) for (wrong in 6..9) for (reverse in listOf(false, true)) {
            val cold = candidate(cap, wrong, reverse, exact).stageRepair!!
            val request = candidate(cap, wrong, reverse, history.order)
            val warm = request.stageRepair!!
            assertFalse(cold.boards!!.preferred)
            assertEquals(ProbeOrder.Advice.SHAPE, warm.advice)
            assertTrue(warm.boards!!.preferred)
            assertEquals(cold.fixed, warm.fixed)
            assertEquals(1, warm.check(warm.fixed, request.spec!!, true)!!.matched)
            previous += cold.boards!!.evaluations
            transferred += warm.boards!!.evaluations
            count++
        }
        println("Changed bounds trials=$count exact=$previous shape=$transferred")
        assertTrue(transferred < previous)
    }

    @Test fun pairedHistoryOnlyChoosesFreshWitnessesAfterSuccessfulControl() = runBlocking {
        val goal = "Напиши функцию, которая удваивает число, ограничивает результат от 0 до 10, " +
            "прибавляет 3, ограничивает результат от 4 до 20 и удваивает результат."
        val request = "$goal Примеры: 0 → 8, 5 → 26. Контроль: 3 → 18"
        val correct = input(request).stages!!.code
        val old = correct.replace("0, 10", "0, 8").replace("4, 20", "5, 20")
        val history = ForgeArchive.ProbeHistory()
        fun read(text: String, source: String = old) = ForgeAdmission.read(
            ForgeAdmission.REPAIR_ORDER, source, text, null, ::asset, emptyList(), history.order)
        val first = read(request)
        val patch = first.stageRepair!!
        assertEquals(listOf(2, 1), patch.changes.map { it.example })
        assertTrue(patch.boards!!.bothRefuted)
        assertFalse(patch.boards!!.preferred)
        val bad = read(request.replace("3 → 18", "3 → 19"))
        assertEquals(ForgeRun.Stop.SAMPLES, wiring.runArchived(folder.root, bad, { true }) {}.stop)
        history.refresh(folder.root) { true }
        assertFalse(history.order.bothRefuted(patch.pairScope))
        assertNull(wiring.runArchived(folder.root, first, { true }) {}.stop)
        history.refresh(folder.root) { false }
        assertFalse(history.order.bothRefuted(patch.pairScope))
        history.refresh(folder.root) { true }
        assertTrue(history.order.bothRefuted(patch.pairScope))
        val next = "$goal Примеры: 8 → 26, -2 → 8. Контроль: 2 → 14"
        val cold = input(next, code = old).stageRepair!!
        val warm = read(next)
        val replay = warm.stageRepair!!
        assertTrue(replay.boards!!.preferred)
        assertTrue(replay.boards!!.evaluations < cold.boards!!.evaluations)
        assertEquals(2, replay.boards!!.firstFailed)
        assertEquals(1, replay.boards!!.secondFailed)
        assertEquals(cold.fixed, replay.fixed)
        assertFalse(read(next, old.replace("0, 8", "0, 7")).stageRepair!!.boards!!.preferred)
        val result = wiring.runArchived(folder.root, warm, { true }) {}
        assertNull(result.stop)
        assertEquals(correct, result.draft)
        assertEquals(1, result.controlMatches)
        assertEquals(2, ForgeArchive.history(folder.root).count { it.canExport() })
        val probes = folder.root.walk().filter { it.name == "report.json" }
            .mapNotNull { JSONObject(it.readText()).optJSONObject("pairProbe") }.toList()
        assertEquals(2, probes.size)
        assertTrue(probes.all { it.keys().asSequence().toSet() == setOf("run", "scope", "bothRefuted") })
    }

    @Test fun twoIndependentErrorsOneCopyAndReplayBothChanges() = runBlocking {
        val request = repairRequest()
        val correct = input(request).stages!!.code.replace("\n", "\r\n") + "\r\n"
        val original = correct.replace("n * 2", "n * 3").replace("n + 3", "n + 4")
        val approved = input(request, code = original)
        val patch = approved.stageRepair!!
        assertEquals(listOf("prepare", "finish"), patch.changes.map { it.helper })
        assertNull(patch.compensated)
        assertNotNull(patch.boards)
        assertTrue("Доски А и Б" in patch.diagnosis())
        val calls = mutableListOf<String>()
        val compiler = ForgeWiring({ calls += it; ok }, { _, _ -> error("модель") })
        val result = compiler.runArchived(folder.root, approved, { true }) {}
        assertNull(result.stop)
        assertEquals(listOf(original, correct), calls)
        assertEquals(4, result.exampleMatches)
        assertEquals(1, result.controlMatches)
        val entry = ForgeArchive.history(folder.root).single()
        assertTrue(entry.canExport())
        ZipInputStream(entry.exportZip().inputStream()).use { zip ->
            assertEquals("report.json", zip.nextEntry.name)
            assertTrue(JSONObject(zip.readBytes().decodeToString()).getBoolean("jointRepair"))
            assertEquals("final.kt", zip.nextEntry.name)
            assertEquals(correct, zip.readBytes().decodeToString())
            assertEquals("changes.txt", zip.nextEntry.name)
            val diff = zip.readBytes().decodeToString()
            assertTrue("prepare" in diff && "finish" in diff)
        }
        val meta = File(entry.dir, "run.json")
        val saved = meta.readText()
        meta.writeText(JSONObject(saved).put("jointRepair", false).toString())
        assertFalse(entry.canExport())
        meta.writeText(saved)
        val partial = original.replace("n * 3", "n * 2")
        File(entry.dir, "draft-2.kt").writeText(partial)
        File(entry.dir, "final.kt").writeText(partial)
        val row = File(entry.dir, "report.json")
        row.writeText(JSONObject(row.readText()).put("finalHash", ForgeIntake.checklistRef(partial)).toString())
        assertFalse(entry.canExport())
        assertTrue(runCatching { entry.exportZip() }.isFailure)
    }

    @Test fun explicitStepsExposeCancellationEvenWhenEveryOutputMatches() = runBlocking {
        val request = repairRequest()
        val correct = input(request).stages!!.code
        val old = correct.replace("(n * 2).coerceIn(0, 10)", "((n * 2).coerceIn(0, 10) + 1)")
            .replace("n + 3", "n + 2")
        val approved = input(request, code = old)
        assertEquals(1, approved.stageRepair!!.compensated)
        val result = wiring.runArchived(folder.root, approved, { true }) {}
        assertNull(result.stop)
        assertTrue(result.samples.any { "компенсируют" in it })
        assertEquals(correct, result.draft)
        assertEquals(2, result.attempts)
        assertTrue(ForgeArchive.history(folder.root).single().canExport())
    }

    @Test fun differentWitnessesAndHiddenMismatchBlockJointExport() = runBlocking {
        val request = repairRequest()
        val correct = input(request).stages!!.code
        val old = correct.replace("0, 10", "0, 8").replace("n + 3", "n + 4")
        val wrong = input(request.replace("-7 → 22", "-7 → 23"), code = old)
        assertEquals(listOf(4, 1), wrong.stageRepair!!.changes.map { it.example })
        assertEquals(input(request, code = old).stageRepair!!.boards, wrong.stageRepair!!.boards)
        assertEquals(input(request, code = old).stageRepair!!.fixed, wrong.stageRepair!!.fixed)
        val failed = wiring.runArchived(folder.root, wrong, { true }) {}
        assertEquals(ForgeRun.Stop.SAMPLES, failed.stop)
        assertEquals(0, failed.controlMatches)
        assertFalse(ForgeArchive.history(folder.root).single().canExport())
    }

    @Test fun oneMissingWitnessUsesThePartiallyRepairedChainAndReturnsToTheSameFile() = runBlocking {
        val request = "$longGoal. Примеры: 3 → 70, 0 → 22. Контроль: 101 → 102"
        val plan = input(request).stages as StagePlan
        val old = plan.code.replace("0, 10", "0, 8").replace("n + 3", "n + 4")
        val chat = ForgeDialogue()
        val q = questionFor(request, old)
        assertEquals("prepare", q.unresolved)
        assertEquals("10", q.input)
        // 94 даёт нетронутый исходник. Сравнить нужно с ответом после исправления finish.
        assertEquals("86", q.original)
        assertEquals("102", q.proposed)
        assertNull(q.hit)
        assertFalse(q.reordered)
        val spec = TaskExamples.parse(request)!!
        val short = assertThrows(IllegalArgumentException::class.java) {
            plan.repair(old, spec, q.spent - 1)
        }
        assertFalse(short is StagePlan.Question)
        val exact = assertThrows(StagePlan.Question::class.java) { plan.repair(old, spec, q.spent) }
        assertEquals(q.input, exact.input)
        for (answer in listOf("86", "94", "отмена")) {
            val message = chat.askStage(request, "file.kt", q).message
            assertTrue("prepare" in message && "86" !in message && "102" !in message)
            val reply = chat.receive(answer, false)
            assertNull(reply?.task)
            if (answer == "86") assertTrue("без правки" in reply!!.message)
            assertFalse(chat.active)
        }
        assertTrue(ForgeArchive.history(folder.root).isEmpty())
        fun approve(source: String, task: String?) = ForgeAdmission.read(
            ForgeAdmission.REPAIR_ORDER, source, task, null, ::asset, question = q)
        chat.askStage(request, "file.kt", q)
        val reply = chat.receive("102", false)!!
        assertSame(q, reply.question)
        assertEquals("file.kt", reply.selected)
        assertThrows(IllegalArgumentException::class.java) { approve(old + "\n", reply.task) }
        val again = assertThrows(IllegalArgumentException::class.java) { approve(old, request) }
        assertFalse(again is StagePlan.Question)
        val approved = approve(old, reply.task)
        assertEquals(listOf(3, 1), approved.stageRepair!!.changes.map { it.example })
        val result = wiring.runArchived(folder.root, approved, { true }) {}
        assertNull(result.stop)
        assertEquals(plan.code, result.draft)
        assertEquals(2, result.attempts)
        assertEquals(3, result.exampleMatches)
        assertTrue(ForgeArchive.history(folder.root).single().canExport())

        val wrong = request.replace("101 → 102", "101 → 86")
        val fresh = questionFor(wrong, old)
        assertEquals(q.input, fresh.input)
        chat.askStage(wrong, "file.kt", fresh)
        val answered = chat.receive("102", false)!!
        val check = ForgeAdmission.read(ForgeAdmission.REPAIR_ORDER, old, answered.task,
            null, ::asset, question = answered.question)
        assertEquals(ForgeRun.Stop.SAMPLES, wiring.runArchived(folder.root, check, { true }) {}.stop)
        assertEquals(1, ForgeArchive.history(folder.root).count { it.canExport() })
    }

    @Test fun twoConfirmedNeighboursRemainInBothPlansDuringTheQuestion() = runBlocking {
        val request = "$nine Примеры: 3 → 60, 0 → 24. Контроль: -7 → 4"
        val correct = input(request).stages!!.code
        val old = correct.replace(" + 3)", " + 2)").replace(" + 5)", " + 6)")
            .replace("0, 100", "0, 90")
        val q = questionFor(request, old)
        assertEquals("stage2", q.unresolved)
        assertEquals("101", q.input)
        assertEquals("184", q.original)
        assertEquals("204", q.proposed)
        val chat = ForgeDialogue()
        chat.askStage(request, "file.kt", q)
        val reply = chat.receive("204", false)!!
        val approved = ForgeAdmission.read(ForgeAdmission.REPAIR_ORDER, old, reply.task,
            null, ::asset, question = reply.question)
        assertEquals(3, approved.stageRepair!!.changes.size)
        assertNotNull(approved.stageRepair!!.chain)
        val result = wiring.runArchived(folder.root, approved, { true }) {}
        assertNull(result.stop)
        assertEquals(correct, result.draft)
        assertTrue(ForgeArchive.history(folder.root).single().canExport())
    }

    @Test fun independentQuestionsMustBothSurviveReadmission() = runBlocking {
        val plan = input(unclear).stages as StagePlan
        val old = plan.code.replace("0, 10", "0, 8").replace("n + 3", "n + n * (n - 6) * (n - 8) * (n - 10) + 3")
        val first = questionFor(unclear, old)
        val second = first.next()!!
        assertNotEquals(first.input, second.input)
        assertNotEquals(first.unresolved, second.unresolved)
        assertEquals(first.probes * 4, first.spent)
        assertThrows(IllegalArgumentException::class.java) {
            plan.repair(old, TaskExamples.parse(unclear)!!, first.spent - 1)
        }.also { assertFalse(it is StagePlan.Question) }
        val chat = ForgeDialogue()
        fun start() {
            assertFalse(chat.askStage(unclear, "file.kt", first).message.contains(first.proposed))
            val next = chat.receive(first.proposed, false)!!
            assertNull(next.task)
            assertTrue(next.message, next.message.contains(second.input))
            assertFalse(next.message.contains(second.proposed))
        }
        start()
        assertNull(chat.receive("отмена", false)!!.task)
        assertFalse(chat.active)
        start()
        assertNull(chat.receive(second.original, false)!!.task)
        assertFalse(chat.active)
        start()
        val reply = chat.receive(second.proposed, false)!!
        fun admit(source: String, q: StagePlan.Question?) = ForgeAdmission.read(
            ForgeAdmission.REPAIR_ORDER, source, reply.task, null, ::asset, question = q)
        assertThrows(IllegalArgumentException::class.java) { admit(old, first) }
        assertThrows(IllegalArgumentException::class.java) { admit(old + "\n", reply.question) }
        val approved = admit(old, reply.question)
        assertEquals(setOf(3, 4), approved.stageRepair!!.changes.map { it.example }.toSet())
        assertEquals(plan.code, wiring.runArchived(folder.root, approved, { true }) {}.draft)
    }

    @Test fun threeIndependentQuestionsCoverAllEightPlans() {
        val request = "$nine Примеры: 3 → 60, 0 → 24. Контроль: -7 → 4"
        val plan = input(request).stages as StagePlan
        val old = plan.code.replaceFirst("n * 2", "(n + n.coerceIn(0, 3) * (n.coerceIn(0, 3) - 3)) * 2")
            .replace("0, 100", "0, 90").replace("(n * 2)", "(n.coerceIn(2, 100) * 2)")
        val first = questionFor(request, old)
        val probes = generateSequence(first) { it.next() }.toList()
        assertEquals(setOf("prepare", "stage2", "finish"), probes.map { it.unresolved }.toSet())
        assertEquals(first.probes * 8, first.spent)
        val chat = ForgeDialogue()
        chat.askStage(request, "file.kt", first)
        val replies = probes.map { chat.receive(it.proposed, false)!! }
        assertTrue(replies.dropLast(1).all { it.task == null })
        val result = ForgeAdmission.read(ForgeAdmission.REPAIR_ORDER, old, replies.last().task,
            null, ::asset, question = replies.last().question)
        assertEquals(3, result.stageRepair!!.changes.size)
    }

    @Test fun twoUnprovedEditsCannotBeConfirmedByOneFinalAnswer() {
        val plan = input(unclear).stages as StagePlan
        val old = plan.code.replace("0, 10", "0, 8").replace("n + 3", "n.coerceIn(0, 8) + 3")
        val error = assertThrows(IllegalArgumentException::class.java) { input(unclear, code = old) }
        assertFalse(error is StagePlan.Question)
        assertTrue(error.message.orEmpty().contains("нескольких частей"))
    }

    @Test fun inferredStagesRequireFailureOfBothSingleRepairs() {
        val library = parts(first, second)
        val shifted = expected.replace("n * 2", "n * 3").replace("n * 4", "n * 5")
        val unchanged = expected.replace(") + 3", ") + 4").replace("n * 4", "(n - 1) * 4")
        val refused = assertThrows(IllegalArgumentException::class.java) { input(task, library, unchanged) }
        assertTrue(refused.message.orEmpty().contains("обеих правок"))
        val correct = input(task, library).stages!!.code
        assertEquals(expected, correct)
        val joint = input(task, library, shifted).stageRepair!!
        assertEquals(2, joint.changes.size)
        assertEquals(correct, joint.fixed)
        val masked = StagePlan(IntChain.compose(2, 0, true).program(), IntChain.compose(1, 0, true).program())
        val old = masked.code.replaceFirst("0, 100", "0, 120").replace("n.coerceIn(0, 100)", "n.coerceIn(0, 90)")
        val spec = TaskExamples.parse("Числа. Примеры: 3 → 6, 90 → 100. Контроль: -7 → 0")!!
        val failure = assertThrows(IllegalArgumentException::class.java) { masked.repair(old, spec) }
        assertTrue(failure.message.orEmpty().contains("обеих правок"))
    }

    @Test fun repairsBothStringStagesOnlyWithTheirLibrary() = runBlocking {
        seed(spaces)
        seed(normalize)
        val library = load()
        val chat = ForgeDialogue { library }
        chat.askGoal("sample.kt", stagedFile = true)
        chat.receive("$goal: $shown", true)
        val request = chat.receive(answer, false)!!.task!!
        val good = input(request, library).stages!!.code
        val old = good.replace("'-', ' '", "'-', '_'").replace("lowercase()", "uppercase()")
        val approved = input(request, library, old)
        assertEquals(2, approved.stageRepair!!.changes.size)
        val result = wiring.runArchived(folder.root, approved, { true }) {}
        assertNull(result.stop)
        assertEquals(good, result.draft)
        assertTrue(ForgeArchive.history(folder.root).single { it.isFileRepair }.canExport())
    }

    private val nine = "Напиши функцию, которая удваивает число, прибавляет 3, вычитает 1, " +
        "умножает на 3, прибавляет 4, ограничивает результат от 0 до 100, " +
        "удваивает результат, прибавляет 5 и вычитает 1."

    @Test fun threeStagesFromChatCompileOnceAndReplayAllBoundaries() = runBlocking {
        val request = ForgeDialogue().receive(nine, true)!!.task!!
        assertTrue(request.contains("3 → 60") && request.contains("-7 → 4"))
        val approved = input(request)
        val plan = approved.stages!!
        assertEquals(3, plan.count)
        assertTrue(plan.code.contains("finish(stage2(prepare(n)))"))
        assertTrue(plan.code.contains("private fun stage2(n: Int): Int = ((n * 3) + 4).coerceIn(0, 100)"))
        val result = wiring.runArchived(folder.root, approved, { true }) {}
        assertNull(result.stop)
        assertEquals(1, result.attempts)
        assertEquals(4, result.exampleMatches)
        assertEquals(1, result.controlMatches)
        assertTrue(result.samples.any { "Проверено частей: 3" in it })
        val entry = ForgeArchive.history(folder.root).single()
        assertTrue(entry.canExport())
        ZipInputStream(entry.exportZip().inputStream()).use { zip ->
            assertEquals("report.json", zip.nextEntry.name)
            assertEquals(3, JSONObject(zip.readBytes().decodeToString()).getInt("stages"))
            assertEquals("final.kt", zip.nextEntry.name)
            assertEquals(plan.code, zip.readBytes().decodeToString())
        }
        val run = File(entry.dir, "run.json")
        run.writeText(JSONObject(run.readText()).put("stages", 2).toString())
        assertFalse(entry.canExport())
        assertTrue(runCatching { entry.exportZip() }.isFailure)
        run.writeText(JSONObject(run.readText()).apply { remove("stages") }.toString())
        assertFalse(entry.canExport())
        assertTrue(runCatching { entry.exportZip() }.isFailure)
        val wrong = input(request.replace("-7 → 4", "-7 → 5"))
        val failed = wiring.runArchived(folder.root, wrong, { true }) {}
        assertEquals(plan.code, failed.draft)
        assertEquals(ForgeRun.Stop.SAMPLES, failed.stop)
        assertFalse(ForgeArchive.history(folder.root).any { it.canExport() })
    }

    @Test fun middleProbeUsesAllStagesAndPreservesBothNeighbours() = runBlocking<Unit> {
        val request = "$nine Примеры: 3 → 60, 0 → 24. Контроль: -7 → 4"
        val correct = input(request).stages!!.code
        assertTrue(StagePlan.looksStaged(correct))
        val old = correct.replace("0, 100", "0, 90")
        val chat = ForgeDialogue()
        val q = questionFor(request, old)
        assertEquals("101", q.input)
        assertEquals("184", q.original)
        assertEquals("204", q.proposed)
        chat.askStage(request, "file.kt", q)
        val reply = chat.receive("204", false)!!
        val approved = ForgeAdmission.read(ForgeAdmission.REPAIR_ORDER, old, reply.task, null, ::asset,
            question = reply.question)
        assertEquals("stage2", approved.stageRepair!!.changes.single().helper)
        val result = wiring.runArchived(folder.root, approved, { true }) {}
        assertNull(result.stop)
        assertEquals(2, result.attempts)
        assertEquals(correct, result.draft)
        assertTrue(ForgeArchive.history(folder.root).single().canExport())
        val reordered = old.replace("stage2(prepare(n))", "prepare(stage2(n))")
        assertThrows(IllegalArgumentException::class.java) { input(request, code = reordered) }
    }

    @Test fun twoNonAdjacentChangesAndMaskedMiddleStillRequireEvidence() = runBlocking {
        val request = ForgeDialogue().receive(nine, true)!!.task!!
        val correct = input(request).stages!!.code.replace("\n", "\r\n") + "\r\n"
        val old = correct.replace(" + 3)", " + 2)").replace(" + 5)", " + 6)")
        val approved = input(request, code = old)
        assertEquals(listOf("prepare", "finish"), approved.stageRepair!!.changes.map { it.helper })
        val result = wiring.runArchived(folder.root, approved, { true }) {}
        assertNull(result.stop)
        assertEquals(correct, result.draft)
        val third = old.replace("n * 3", "n * 4")
        val triple = input(request, code = third)
        assertEquals(3, triple.stageRepair!!.changes.size)
        assertNull(triple.stageRepair!!.pairScope)
        assertNotNull(triple.stageRepair!!.chain)
        val repaired = wiring.runArchived(folder.root, triple, { true }) {}
        assertNull(repaired.stop)
        assertEquals(2, repaired.attempts)
        assertEquals(correct, repaired.draft)
        val hidden = old.replace("0, 100", "0, 101")
        assertThrows(IllegalArgumentException::class.java) { input("$nine Примеры: 3 → 60, 0 → 24. Контроль: -7 → 4", code = hidden) }

        val zero = nine.replace("удваивает результат", "умножает результат на 0")
        val masked = ForgeDialogue().receive(zero, true)!!.task!!
        val good = input(masked).stages!!.code
        val faulty = good.replace("n * 3", "n * 4")
        assertEquals("stage2", input(masked, code = faulty).stageRepair!!.changes.single().helper)
    }

    @Test fun longRepairReplaysEveryChangeAndVetoesBadControl() = runBlocking<Unit> {
        val request = "$nine Примеры: 3 → 60, 0 → 24. Контроль: -7 → 4"
        val correct = input(request).stages!!.code
        val old = correct.replace(" + 3)", " + 2)").replace(" + 5)", " + 6)").replace("n * 3", "n * 4")
        val run = wiring.runArchived(folder.root, input(request, code = old), { true }) {}
        assertNull(run.stop)
        val entry = ForgeArchive.history(folder.root).single()
        assertTrue(entry.canExport())
        ZipInputStream(entry.exportZip().inputStream()).use { zip ->
            assertEquals("report.json", zip.nextEntry.name)
            val receipt = JSONObject(zip.readBytes().decodeToString())
            assertEquals(3, receipt.getInt("chainChanges"))
            assertFalse(receipt.has("jointRepair"))
        }
        val meta = File(entry.dir, "run.json")
        val saved = JSONObject(meta.readText())
        meta.writeText(saved.put("chainChanges", 4).toString())
        assertFalse(entry.canExport())
        saved.remove("chainChanges")
        meta.writeText(saved.toString())
        assertFalse(entry.canExport())
        val bad = input(request.replace("-7 → 4", "-7 → 5"), code = old)
        assertEquals(ForgeRun.Stop.SAMPLES, wiring.runArchived(folder.root, bad, { true }) {}.stop)
        assertFalse(ForgeArchive.history(folder.root).any { it.canExport() })
    }

    @Test fun repairsAllElevenPartsOfExplicitPlan() {
        val goal = "Напиши функцию, которая " + List(IntChain.limit) { "прибавляет 1" }.joinToString(", ")
        val request = ForgeDialogue().receive(goal, true)!!.task!!
        val correct = input(request).stages!!.code
        val patch = input(request, code = correct.replace(" + 1)", " + 2)")).stageRepair!!
        assertEquals(11, patch.changes.size)
        assertEquals(correct, patch.fixed)
        assertTrue(patch.chain!!.omissions.all { it != null })
    }

    @Test fun longestChainDoesNotNeedDeepExpressionsOrASecondAttempt() = runBlocking<Unit> {
        fun goal(n: Int) = "Напиши функцию, которая " + List(n) { "удваивает" }.joinToString(", ")
        val request = ForgeDialogue().receive(goal(IntChain.limit), true)!!.task!!
        val approved = input(request)
        assertEquals(11, approved.stages!!.count)
        val result = wiring.runArchived(folder.root, approved, { true }) {}
        assertNull(result.stop)
        assertEquals(1, result.attempts)
        assertEquals(1, result.controlMatches)
        assertTrue(ForgeArchive.history(folder.root).single().canExport())
        val tooLong = goal(IntChain.limit + 1)
        assertNull(ForgeDialogue().receive(tooLong, true)!!.task)
        val hand = "$tooLong. Примеры: 3 → 0, 0 → 0. Контроль: -7 → 0"
        assertThrows(IllegalArgumentException::class.java) { input(hand) }
    }
}
