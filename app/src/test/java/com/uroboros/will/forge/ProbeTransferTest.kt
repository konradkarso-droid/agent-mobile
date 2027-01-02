package com.uroboros.will.forge

import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class ProbeTransferTest {
    private val source = "fun f(x: String) = x"
    private val cold = SequenceReview.Library()
    private val learned = SequenceReview.Library().also { checkNotNull(it.snapshot { true }) }

    @After fun reset() = SequenceReview.install(SequenceReview.Library())

    @Test fun noTransferAfterCancellationOrWithoutIndependentEvidence() {
        val records = checkNotNull(learned.snapshot { true })
        val restored = SequenceReview.Library(records)
        assertEquals(records, restored.snapshot { true })
        for (lib in listOf(learned, restored)) {
            assertEquals(RepairQuestion.Join.SPLIT, lib.repairJoin())
            assertEquals(ExampleSearch.Strategy.NEIGHBOURS, lib.construction())
            assertEquals(12, lib.describe().lines().count { "2 из 2" in it })
        }
        // Пять разных обзоров с теми же размерами. При исчезновении
        // оснований прежние записи самих способов не дают права на перенос.
        val blank = SequenceReview.Library(records.mapValues { (_, v) ->
            if (v.stop == ProbeResearch.Stop.SURVEY && v.bits.length == 3) v.copy(bits = "000") else v
        })
        assertNotNull(blank.snapshot { true })
        assertNull(blank.repairJoin())
        assertNull(blank.construction())
        assertNull(blank.formula())
        assertNull(blank.controlRule())
        val pending = SequenceReview.Library(records)
        var calls = 0
        assertNull(pending.snapshot { ++calls < 24 })
        assertNull(pending.repairJoin())
        assertNull(pending.construction())
        assertEquals(records, pending.snapshot { true })
    }

    @Test fun onlyReportedExchangesCountAndAllOthersKeepTheirPriority() {
        var old = 0
        var gain = 0
        var total = 0
        for (a in FirstDraft.separatorSymbols) for (b in FirstDraft.separatorSymbols) if (a != b)
            for (reverse in listOf(false, true)) for (trim in listOf("before", "after", "both")) {
                val pair = listOf(".lowercase()", ".replace('$a','$b')").let { if (reverse) it.reversed() else it }
                val pre = if (trim == "after") "" else ".trim()"
                val post = if (trim == "before") "" else ".trim()"
                val code = source + pre + pair.joinToString("") + post
                val steps = checkNotNull(StringExamples.operations(code))
                SequenceReview.install(cold)
                val before = SequenceReview.strings(steps)
                SequenceReview.install(learned)
                val now = SequenceReview.strings(steps)
                assertTrue(now.spent <= ForgeCore.Profile.MOBILE.budget)
                total++
                if (before.found.any { it.edit.kind == SequenceProbe.Change.SWAP }) {
                    assertEquals(before, now)
                    old++
                    continue
                }
                val hit = now.found.singleOrNull { it.edit.kind == SequenceProbe.Change.SWAP } ?: continue
                assertEquals(if (pre.isEmpty()) 0 else 1, hit.edit.index)
                val changed = source + pre + pair.reversed().joinToString("") + post
                assertEquals(hit.before, checkNotNull(StringExamples.parse(code))(hit.input))
                assertEquals(hit.after, checkNotNull(StringExamples.parse(changed))(hit.input))
                assertNotEquals(hit.before, hit.after)
                assertEquals("MATCH", now.forecast?.verdict)
                gain++
            }
        println("Строки: всего $total, прежде $old, дополнительно $gain")
        assertTrue(gain > 0)
    }

    @Test fun repairAsksAFreeQuestionAndEitherAnswerCanWin() {
        var added = 0
        for (alphabet in listOf("абвгде", "abcdef", "θλμνξπ", "śćłżńó")) {
            for (a in alphabet) for (b in alphabet) if (a != b) {
                val z = alphabet.first { it != a && it != b }
                val code = source + ".lowercase().replace('${a.uppercaseChar()}','$z')" +
                    ".lowercase().replace(\"$a$b\",\"$z$z\")"
                val rows = listOf(StringExamples.Case("$a","$z"), StringExamples.Case("-$a","-$z"))
                val held = setOf("$a$a", "$a$b", "$b$a", "$b", "$b$b")
                SequenceReview.install(cold)
                val prior = StringExamples.review(code, rows, held)
                assertEquals(2, prior.choices)
                assertNull(prior.question)
                val ordinary = StringExamples.review(code, rows)
                SequenceReview.install(learned)
                assertEquals(ordinary.question, StringExamples.review(code, rows).question)
                val result = StringExamples.review(code, rows, held)
                val input = checkNotNull(result.question)
                assertNull(result.draft)
                assertTrue(input !in held && rows.none { it.input == input })
                assertEquals(4, result.inquiry?.spent)
                assertNull(StringExamples.review(code, rows, held + input).question)
                for (target in listOf(b, z)) {
                    val answer = StringExamples.Case(input, "$target-$z")
                    val draft = checkNotNull(StringExamples.repair(code, rows + answer))
                    val run = checkNotNull(StringExamples.parse(draft))
                    assertEquals(target.toString(), run("$b"))
                    assertEquals(answer.expected, run(input))
                }
                added++
            }
        }
        assertEquals(120, added)
        val live = listOf<(String) -> String>({ it }, { it.replace('b','c') })
        val occupied = setOf("a", "b", "ab", "ba", "aa", "bb")
        for (left in 0..5) {
            val result = RepairQuestion.infer(live, setOf('a','b'), occupied, left)
            assertTrue(result.spent <= left)
            assertEquals(if (left < 4) null else "a-b", result.input)
        }
    }

    @Test fun inferBeyondTheDictionaryWithoutReadingControlOrTakingOverRepair() {
        val goal = "Напиши функцию по примерам"
        fun spec(rows: List<IntExamples.Case>, control: Int = 0) = IntExamples.Spec(goal, "", rows,
            listOf(IntExamples.Case(-7, control)))
        var gain = 0
        var kept = 0
        SequenceReview.install(learned)
        for (a in -20..20) for (b in -25..25) for (start in listOf(-30, 10, 30)) {
            val rows = listOf(start + 1, start, -50).map { IntExamples.Case(it, it * a + b) }
            val old = IntSearch.find(rows)
            val chosen = checkNotNull(ExampleSearch.from(spec(rows)))
            assertTrue(chosen.spent <= ForgeCore.Profile.MOBILE.budget)
            if (old.decision != ForgeCore.Decision.EXHAUSTED) {
                assertEquals(old.meeting, chosen.meeting)
                assertEquals(old.chain?.code, chosen.program?.code)
                assertEquals(old.spent, chosen.spent)
                kept++
            } else if (rows.any { it.expected !in 0..100 }) {
                val code = checkNotNull(chosen.program).code
                val check = checkNotNull(IntExamples.operation(code))
                for (x in listOf(-7, 0, 100, -500, Int.MAX_VALUE, Int.MIN_VALUE))
                    assertEquals(x * a + b, check(x))
                assertEquals(code, ExampleSearch.from(spec(rows.reversed(), 44))?.program?.code)
                assertNull(ExampleSearch.from(spec(rows), repair = true)?.program)
                gain++
            } else assertNull(chosen.program)
        }
        println("Построение: прежний выбор $kept, новых функций $gain")
        assertTrue(gain > 0 && kept > 0)
        fun checkRefusal(vararg pairs: Pair<Int, Int>) {
            assertNull(ExampleSearch.from(spec(pairs.map { IntExamples.Case(it.first, it.second) }))?.construction)
        }
        checkRefusal(1 to 50, 2 to 57)
        checkRefusal(2 to 50, 3 to 57, 12 to 121)
        checkRefusal(2 to 50, 4 to 63, 12 to 120)
        checkRefusal(1 to 1000, 2 to 2000, 4 to 4000)
        checkRefusal(1 to Int.MIN_VALUE, 2 to Int.MAX_VALUE, 3 to 0)
    }
}
