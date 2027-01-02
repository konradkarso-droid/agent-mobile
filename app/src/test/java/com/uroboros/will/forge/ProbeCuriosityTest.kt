package com.uroboros.will.forge

import com.uroboros.will.forge.ProbeResearch.Measurement
import com.uroboros.will.forge.ProbeResearch.Trace
import com.uroboros.will.tasks.ChatTaskPlan
import com.uroboros.will.tasks.ForgeDialogue
import org.junit.Assert.*
import org.junit.Test

class ProbeCuriosityTest {
    @Test fun coverageUsesPredictionsAloneAndRetainsTies() {
        val rules = (0..3).toList()
        val columns = listOf("0000", "0001", "0011", "1010")
        fun pick(choices: List<String>) = ForgeQuestions.byCoverage(rules, choices) { i, x -> x.getOrNull(i) }
        assertEquals(ForgeQuestions.Coverage("0011", 4), pick(columns))
        assertEquals(ForgeQuestions.Coverage("1010", 4), pick(columns.reversed()))
        assertNull(pick(listOf("0000", "012")))
    }

    @Test fun theSameSurveyCanOpenDifferentQuestionsOrNone() {
        val trace = mutableListOf<Trace>()
        val rows = listOf("a", "b").flatMap { tag ->
            (1..3).map { listOf("$tag$it?", "$tag$it!") }
        }
        fun survey(
            variants: List<List<String>> = rows, budget: Int = 43, prior: Trace? = null,
            allowed: () -> Boolean = { true }, answer: (String) -> Boolean?,
        ) = ProbeCuriosity.survey(variants, listOf("слева", "справа"), String::first,
            { h, row -> if (row.endsWith('!')) h else "одно" }, budget, allowed, prior, { trace += it }) { row, _ ->
            assertTrue(row.endsWith('!'))
            Measurement(answer(row), 1)
        }
        val a = survey { it.startsWith("a") }
        val saved = trace.single()
        assertEquals(listOf(ProbeCuriosity.Question('a', listOf("a1!", "a2!", "a3!"))), a.questions)
        val restored = survey(prior = saved) { error("лишнее чтение") }
        assertEquals(6, restored.restored)
        assertEquals(0, restored.spent)
        assertEquals(a.questions, restored.questions)
        assertEquals('b', survey { it.startsWith("b") }.questions.single().topic)
        assertTrue(survey { false }.questions.isEmpty())
        assertTrue(survey(rows.take(2) + rows.take(2)) { true }.questions.isEmpty())
        assertTrue(survey(rows.map { it.take(1) }) { error("все согласны") }.questions.isEmpty())
        trace.clear()
        val cut = survey(budget = 3) { true }
        assertEquals(3, cut.spent)
        assertFalse(cut.complete)
        assertTrue(cut.questions.isEmpty())
        assertFalse(survey { null }.complete)
        assertFalse(survey(allowed = { false }) { error("нет допуска") }.complete)
        assertTrue(trace.isEmpty())
        assertThrows(IllegalArgumentException::class.java) {
            survey(prior = saved.copy(bits = "1")) { error("не читать") }
        }
    }

    private fun sample(amounts: List<Int>) = StockExample(100L, null, amounts.map {
        StockExample.Step(it > 0, kotlin.math.abs(it.toLong()), false, 0)
    })

    @Test fun onlyACompleteStudyCanChangeTheProbe() {
        val library = SequenceReview.Library()
        val data = sample(listOf(-7, 4, -15))
        assertNull(SequenceReview.stock(data, library).forecast)
        var calls = 0
        assertNull(library.snapshot { ++calls < 10 })
        assertNull(SequenceReview.stock(data, library).forecast)
        val records = checkNotNull(library.snapshot { true })
        assertEquals(4, records.values.count { it.stop == ProbeResearch.Stop.SURVEY })
        val next = SequenceReview.Library(records)
        assertEquals(records, next.snapshot { true })
        assertTrue("Из памяти — 6" in next.describe())
        for (book in listOf(library, next)) {
            val result = SequenceReview.stock(data, book)
            val proof = result.found.single()
            assertEquals(0, proof.edit.index)
            assertEquals(3L, proof.input)
            assertEquals(setOf(0, 2), proof.before.refused)
            assertEquals(setOf(2), proof.after.refused)
            assertEquals("MATCH", result.forecast?.verdict)
            assertNull(SequenceReview.stock(sample(listOf(-3, 5, -10)), book).forecast)
            assertNull(SequenceReview.stock(sample(listOf(-5, -4, -8)).let {
                StockExample(Long.MAX_VALUE, null, it.steps + StockExample.Step(true, Long.MAX_VALUE, false, 0))
            }, book).forecast)
        }
        val survey = records.entries.single { it.value.stop == ProbeResearch.Stop.SURVEY && it.value.bits.length == 6 }
        val noGaps = SequenceReview.Library(mapOf(survey.key to survey.value.copy(bits = "000000")))
        assertNotNull(noGaps.snapshot { true })
        assertTrue("нет повторяющегося пропуска" in noGaps.describe())
        assertNull(SequenceReview.stock(data, noGaps).forecast)
    }

    @Test fun dialogueDoesNotReplaceTheOwnersNumbersOrAuthorizeAnOrder() {
        val lib = SequenceReview.Library()
        checkNotNull(lib.snapshot { true })
        SequenceReview.install(lib)
        try {
            val text = "Создай приложение для учёта материалов на компьютере без сети, приход и списание, " +
                "остаток, запрет ухода в минус, сохранение после перезапуска, " +
                "например, было 30, списали 7, пришло 4, затем списали 15, осталось 12"
            val answer = checkNotNull(ChatTaskPlan.receiveForge(ForgeDialogue(), text, true))
            assertTrue(answer.message, "с начальным остатком 3 при обмене движений 1 и 2" in answer.message)
            assertTrue("Любопытство Кузницы" in answer.message)
            assertEquals(30L, answer.stockExample?.initial)
            assertEquals(12L, answer.stockExample?.steps?.last()?.balance)
            assertNull(answer.task)
            assertNull(answer.selected)
            val unclear = checkNotNull(ChatTaskPlan.receiveForge(ForgeDialogue(), text.replace("затем ", ""), true))
            assertNull(unclear.stockExample)
            assertFalse("Любопытство Кузницы" in unclear.message)
        } finally {
            SequenceReview.install(SequenceReview.Library())
        }
    }

    /** Для всех начальных остатков, на которых ещё возможен отказ,
     * перебираем каждую соседнюю перестановку. Номера отказов относятся
     * к исходным шагам. Верхняя граница — сумма всех возможных списаний. */
    @Test fun allSignsAndAllAdjacentSwaps() {
        val before = SequenceReview.Library()
        val after = SequenceReview.Library()
        checkNotNull(after.snapshot { true })
        for ((size, limit) in listOf(3 to 16, 4 to 8, 5 to 4, 6 to 4)) {
            var old = 0
            var gain = 0
            var shifted = 0
            var quiet = 0
            val count = (1..size).fold(1) { n, _ -> n * 2 * limit }
            for (code in 0 until count) {
                var digits = code
                val amounts = List(size) {
                    val digit = digits % (2 * limit)
                    digits /= 2 * limit
                    if (digit < limit) -digit - 1 else digit - limit + 1
                }
                val order = sample(amounts)
                fun run(start: Int, swap: Int): Pair<Int, Int> {
                    var value = start
                    var refused = 0
                    for (i in amounts.indices) {
                        val id = when (i) { swap -> i + 1; swap + 1 -> i - 1; else -> i }
                        if (value + amounts[id] < 0) refused += 1 shl id else value += amounts[id]
                    }
                    return value to refused
                }
                val possible = (0..size * limit).any { n ->
                    val original = run(n, -2)
                    (0 until size - 1).any { run(n, it) != original }
                }
                val base = SequenceReview.stock(order, before)
                val result = SequenceReview.stock(order, after)
                assertTrue(result.spent <= ForgeCore.Profile.MOBILE.budget)
                val hit = result.found.singleOrNull()
                assertEquals(amounts.toString(), possible, hit != null)
                when {
                    base.found.isNotEmpty() -> { assertEquals(base, result); old++ }
                    hit == null -> { assertNull(result.forecast); quiet++ }
                    else -> {
                        assertEquals("MATCH", result.forecast?.verdict)
                        val n = hit.input.toInt()
                        assertNotEquals(run(n, -2), run(n, hit.edit.index))
                        if (hit.edit.index == 0) gain++ else shifted++
                    }
                }
            }
            println("Движений $size. Было $old, дополнительно $gain, со сдвигом $shifted, без различия $quiet")
            assertTrue(gain > 0 && quiet > 0)
            if (size >= 4) assertTrue(shifted > 0)
        }
    }
}
