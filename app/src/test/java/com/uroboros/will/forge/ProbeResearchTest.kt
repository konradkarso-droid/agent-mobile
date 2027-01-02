package com.uroboros.will.forge

import com.uroboros.will.forge.ProbeResearch.Measurement
import com.uroboros.will.forge.ProbeResearch.Stop
import com.uroboros.will.forge.SequenceProbe.Change
import com.uroboros.will.tasks.ChatTaskPlan
import com.uroboros.will.tasks.ForgeDialogue
import org.junit.Assert.*
import org.junit.Test

class ProbeResearchTest {
    private val budget = ForgeCore.Profile.MOBILE.budget

    // Другой предмет опыта. Ищем позицию, различающую две разметки списка.
    private fun study(
        train: List<Int> = listOf(3, 5, 7), fresh: List<Int> = listOf(9, 11),
        ideas: List<String> = listOf("край", "середина", "начало"),
        limit: Int = budget, read: (Int, Int) -> Boolean? = { n, i -> n / 2 == i },
    ): ProbeResearch.Book<String> {
        var calls = 0
        val book = ProbeResearch.study(train, fresh, ideas, { 0 }, { n, h ->
            when (h) {
                "начало" -> 0
                "край" -> n - 1
                else -> n / 2
            }
        }, limit) { n, i, left ->
            assertEquals(limit - calls, left)
            calls++
            Measurement(read(n, i), 1)
        }
        assertEquals(calls, book.spent)
        return book
    }

    @Test fun noSecondVoteForTheSameInputAndNoTeachingOnTheFinalSeries() {
        val calls = mutableSetOf<Pair<Int, Int>>()
        val book = study { n, i ->
            assertTrue(calls.add(n to i))
            n / 2 == i
        }
        assertEquals("середина", book.method)
        assertEquals(setOf("начало", "край"), book.rejected)
        assertEquals(11, book.spent)
        assertEquals(listOf("MATCH", "MATCH"), book.checks.map { it.verdict })
        assertEquals(book, study(ideas = listOf("начало", "середина", "край", "край")))
        assertEquals(Stop.DUPLICATE, study(fresh = listOf(7, 9)).stop)
        assertEquals(Stop.DUPLICATE, study(train = listOf(3, 3, 3)).stop)
        assertEquals(Stop.EARLY, study(fresh = emptyList()).stop)
        val tied = study(ideas = listOf("середина", "половина")) { n, i ->
            check(n < 9)
            n / 2 == i
        }
        assertEquals(Stop.TIE, tied.stop)
        assertNull(tied.method)
        val early = study(train = listOf(3, 5)) { n, i -> check(n < 9); n / 2 == i }
        assertEquals(Stop.EARLY, early.stop)
        assertTrue(early.checks.isEmpty())
    }

    @Test fun aMissRevokesTheMethodAndUnknownIsNotRefutation() {
        val miss = study { n, i -> n / 2 == i && n != 11 }
        assertNull(miss.method)
        assertEquals(Stop.MISS, miss.stop)
        assertTrue("середина" in miss.rejected)
        assertEquals(listOf("MATCH", "MISS"), miss.checks.map { it.verdict })
        val lost = study { n, i -> if (n == 11 && i != 0) null else n / 2 == i }
        assertNull(lost.method)
        assertEquals(Stop.UNKNOWN, lost.stop)
        assertFalse("середина" in lost.rejected)
        assertEquals("UNKNOWN", lost.checks.last().verdict)
        val ordinary = study { n, i -> n == 9 || n / 2 == i }
        assertEquals(Stop.MISS, ordinary.stop)
        assertEquals(Stop.NO_GAIN, study { _, _ -> false }.stop)
        assertNull(study { _, _ -> true }.method)
        for (limit in 0 until 11) {
            val result = study(limit = limit)
            assertTrue(result.spent <= limit)
            assertEquals(Stop.LIMIT, result.stop)
            assertNull(result.method)
        }
        assertEquals(Stop.VERIFIED, study().stop)
    }

    @Test fun compareForecastsWithActualKotlinOnNewPairsInBothDirections() {
        val symbols = FirstDraft.separatorSymbols
        val active = SequenceReview.frame('.') != null
        var hits = 0
        var quiet = 0
        for (a in symbols) for (b in symbols - a) for (reverse in listOf(false, true)) {
            val ops = listOf("lowercase()", "replace('$a', '$b')")
            val body = (if (reverse) ops.reversed() else ops).joinToString(".")
            val program = "fun f(x: String): String = x." + body
            val result = SequenceReview.strings(checkNotNull(StringExamples.operations(program)))
            val evidence = result.found.singleOrNull { it.edit.kind == Change.SWAP }
            assertTrue(result.spent <= budget)
            if (!active) {
                assertNull(result.forecast)
                assertNull(evidence)
                continue
            }
            val text = "А" + a + "Σ"
            val first = text.lowercase().replace(a, b)
            val second = text.replace(a, b).lowercase()
            assertEquals(program, first != second, evidence != null)
            assertEquals(program, first != second, result.forecast?.expected)
            assertEquals("MATCH", result.forecast?.verdict)
            if (evidence == null) quiet++ else {
                assertEquals(text, evidence.input)
                assertEquals(if (reverse) second else first, evidence.before)
                assertEquals(if (reverse) first else second, evidence.after)
                hits++
            }
        }
        if (active) assertTrue(quiet > 0 && hits > 0)
        println("Перестановки с регистром. Различий " + hits + ", совпадений " + quiet)
        assertNull(SequenceReview.strings(checkNotNull(StringExamples.operations(
            "fun f(x: String): String = x.uppercase().replace('.', ',')"))).forecast)
    }

    @Test fun stockBooksGiveDifferentInputsAndOrdinarySuccessKeepsPriority() {
        fun sample(a: Long, b: Long, mixed: Boolean, reverse: Boolean, initial: Long): StockExample {
            val steps = listOf(StockExample.Step(mixed, a, false, 0), StockExample.Step(false, b, false, 0))
            return StockExample(initial, null, if (reverse) steps.reversed() else steps)
        }
        var learned = 0
        var ordinary = 0
        for (a in 1L..40L) for (b in 1L..40L) for (mixed in listOf(false, true))
            for (reverse in listOf(false, true)) {
                val row = sample(a, b, mixed, reverse, 100)
                val report = SequenceReview.stock(row)
                val hit = report.found.single()
                assertTrue(report.spent <= budget)
                assertNotEquals(hit.before.refused, hit.after.refused)
                if (mixed && a >= b) {
                    assertNull(report.forecast)
                    assertEquals(0L, hit.input)
                    ordinary++
                } else {
                    assertEquals(if (mixed) b - a else maxOf(a, b), hit.input)
                    assertEquals("MATCH", report.forecast?.verdict)
                    learned++
                }
                assertEquals(100L, row.initial)
            }
        println("Склад. Обычная проба " + ordinary + ", по опыту " + learned)
        val invalid = SequenceReview.stock(sample(1, Long.MAX_VALUE, true, false, Long.MAX_VALUE))
        assertTrue(invalid.unknown > 0)
        assertNull(invalid.forecast)
        val extreme = SequenceReview.stock(sample(Long.MAX_VALUE, 1, false, false, 0))
        assertEquals(Long.MAX_VALUE, extreme.found.single().input)
    }

    @Test fun thePlanShowsTheExtraTrialWithoutReplacingTheOwnersNumbers() {
        val goal = "Создай приложение для учёта материалов на компьютере без сети, приход и списание, " +
            "остаток, запрет ухода в минус, сохранение после перезапуска, " +
            "например, было 30, пришло 4, списали 15, осталось 19"
        val answer = checkNotNull(ChatTaskPlan.receiveForge(ForgeDialogue(), goal, true))
        assertTrue(answer.message, "с начальным остатком 11" in answer.message)
        assertTrue("прогноз да, факт да" in answer.message)
        assertEquals(30L, answer.stockExample?.initial)
        assertEquals(19L, answer.stockExample?.steps?.last()?.balance)
        assertNull(answer.task)
        assertNull(answer.selected)
        assertEquals(SequenceReview.research(), SequenceReview.research())
    }

    // Проверяем перенос самого исследования на коллекции. В учебной ленте
    // каждое событие пока встречается один раз. Как вскрыть зависимость
    // между сортировкой по времени и сохранением первого события по имени?
    @Test fun discoverWhenSortingAndKeepingTheFirstEventDisagree() {
        data class Event(val name: String, val time: Int)
        val rows = listOf("а", "б", "в", "г", "д").mapIndexed { i, name ->
            listOf(Event(name, 10 + i), Event("фон", i))
        }
        for (ascending in listOf(true, false)) {
            val result = ProbeResearch.study(
                rows.take(3), rows.drop(3), listOf(0, -1, 1),
                standard = { it }, make = { list, shift ->
                    list + list.first().copy(time = list.first().time + shift)
                },
            ) { _, input, left ->
                SequenceProbe.inspect(listOf("порядок", "повторы"), listOf(input), setOf(Change.SWAP), left) { ops, x ->
                    ops.fold(x) { data, op ->
                        when {
                            op == "повторы" -> data.distinctBy { it.name }
                            ascending -> data.sortedBy { it.time }
                            else -> data.sortedByDescending { it.time }
                        }
                    }
                }.measurement()
            }
            assertEquals(if (ascending) -1 else 1, result.method)
            assertEquals(2, result.checks.size)
            assertTrue(result.spent <= budget)
        }
    }
}
