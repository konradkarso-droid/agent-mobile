package com.uroboros.will.forge

import com.uroboros.will.forge.ProbeResearch.Measurement
import com.uroboros.will.forge.ProbeResearch.Stop
import com.uroboros.will.forge.ProbeResearch.Trace
import com.uroboros.will.tasks.ChatTaskPlan
import com.uroboros.will.tasks.ForgeDialogue
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class ResearchMemoryTest {
    @get:Rule val folder = TemporaryFolder()
    private val dir get() = File(folder.root.canonicalFile, "forge")
    private val archive get() = File(dir, LessonBook.RESEARCH)
    private val revision = "a".repeat(40)
    private fun load(id: String = revision) = checkNotNull(LessonBook.research(dir, id) { true })

    @Test fun reloadRetainsTheNegativeCasesButRechecksThePrediction() {
        val calls = mutableListOf<Pair<Int, Int>>()
        val saved = mutableListOf<Trace>()
        fun run(prior: Trace?, last: Boolean? = true) = ProbeResearch.study(
            listOf(1, 2, 3), listOf(4, 5), listOf(1, 2), { 0 }, { _, h -> h }, prior = prior, save = { saved += it },
        ) { row, x, _ ->
            calls += row to x
            Measurement(if (x == 2 && row == 5) last else x == 2, 1)
        }
        val first = run(null)
        assertEquals(2, first.method)
        assertEquals(setOf(1), first.rejected)
        val trace = saved.single()
        assertEquals(7, trace.bits.length)
        calls.clear()
        val second = run(trace)
        assertEquals(first.method, second.method)
        assertEquals(first.rejected, second.rejected)
        assertEquals(listOf(trace, trace), saved)
        assertEquals(listOf(4 to 0, 4 to 2, 5 to 0, 5 to 2), calls)
        assertEquals(Stop.UNKNOWN, run(trace, null).stop)
        assertEquals(2, saved.size)
        val revoked = run(trace, false)
        assertEquals(Stop.MISS, revoked.stop)
        assertEquals(setOf(1, 2), revoked.rejected)
        calls.clear()
        val again = run(saved.last())
        assertTrue(calls.isEmpty())
        assertNull(again.method)
        assertEquals(revoked.rejected, again.rejected)
        assertThrows(IllegalArgumentException::class.java) { run(Trace("0", Stop.VERIFIED)) }
    }

    @Test fun oneFileHoldsTheStudiesAndCannotChangeTheIntegerBook() {
        val run = File(dir, "number/run").apply { check(mkdirs()) }
        fun hash(value: String) = ForgeIntake.checklistRef(value)
        val edit = LessonEdit(hash("числа"), "источник", hash("до"), hash("после"),
            0, "912345", null, null, null, "проверка")
        LessonBook.read(run).publish(edit)
        val integers = File(run.parentFile, LessonBook.FILE)
        val unchanged = integers.readBytes()
        val first = load()
        val bytes = archive.readBytes()
        assertTrue("опыт сохранён" in first.note)
        assertTrue(bytes.size in 1..LessonBook.BYTES)
        assertFalse("источник" in archive.readText() || "912345" in archive.readText())
        val second = load()
        assertTrue("опыт восстановлен" in second.note)
        assertEquals(first.snapshot { true }, second.snapshot { true })
        assertEquals(18, second.snapshot { true }?.size)
        assertArrayEquals(bytes, archive.readBytes())
        assertEquals(4L, second.stockInput(listOf(
            StockExample.Step(true, 7, false, 0), StockExample.Step(true, 4, false, 0),
            StockExample.Step(false, 15, false, 0))))
        val changed = load("b".repeat(40))
        assertTrue("опыт сохранён" in changed.note)
        assertFalse("Из памяти" in changed.describe())
        assertFalse(bytes.contentEquals(archive.readBytes()))
        assertArrayEquals(unchanged, integers.readBytes())
        assertTrue(LessonBook.read(run).blocked(edit))
        println("Шесть обзоров и двенадцать серий, байтов на диске " + bytes.size)
    }

    @Test fun corruptionCancellationAndSymlinksLeaveExistingDataAlone() {
        assertNull(LessonBook.research(dir, revision) { false })
        assertFalse(dir.exists())
        load()
        val bytes = archive.readBytes()
        assertNull(LessonBook.research(dir, "b".repeat(40)) {
            dir.listFiles().orEmpty().none { it.name.endsWith(".tmp") }
        })
        assertArrayEquals(bytes, archive.readBytes())
        assertEquals(listOf(archive.name), dir.list().orEmpty().toList())
        for (bad in listOf("{", "x".repeat(LessonBook.BYTES + 1), archive.readText().replace(revision, "b".repeat(40)))) {
            archive.writeText(bad)
            val book = load()
            assertTrue("только в этом сеансе" in book.note)
            assertFalse("Из памяти" in book.describe())
            assertEquals(bad, archive.readText())
        }
        assertTrue(archive.delete())
        val other = folder.newFile()
        other.writeBytes(bytes)
        Files.createSymbolicLink(archive.toPath(), other.toPath())
        assertTrue("только в этом сеансе" in load("b".repeat(40)).note)
        assertArrayEquals(bytes, other.readBytes())
    }

    @Test fun theDialogueKeepsTheOriginalBalanceAndNamesTheCorrectSwap() {
        val text = "Создай приложение для учёта материалов на компьютере без сети, приход и списание, " +
            "остаток, запрет ухода в минус, сохранение после перезапуска, " +
            "например, было 30, пришло 7, затем пришло 4, списали 15, осталось 26"
        val answer = checkNotNull(ChatTaskPlan.receiveForge(ForgeDialogue(), text, true))
        assertTrue(answer.message, "с начальным остатком 4 при обмене движений 2 и 3" in answer.message)
        assertTrue("прогноз да, факт да" in answer.message)
        assertEquals(30L, answer.stockExample?.initial)
        assertEquals(26L, answer.stockExample?.steps?.last()?.balance)
        assertNull(answer.task)
        assertNull(answer.selected)
    }

    @Test fun changingTheNumberOfEarlierReceiptsPreservesTheWitness() {
        // Все пары и суммы за пределами учебной серии. Проверяем, что
        // смещение номера действия не выдаётся за смену самого отказа.
        for (total in 17L..32L) for ((a, b) in listOf(-101L to -77L, -77L to -101L, 67L to -139L)) {
            val target = when {
                a > 0L -> -b - a
                else -> maxOf(-a, -b)
            }
            for (count in 1..6) {
                val parts = List(count - 1) { 1L } + (total - count + 1L)
                for (prefix in listOf(parts, parts.reversed()).distinct()) {
                    val steps = (prefix + a + b).map {
                        StockExample.Step(it > 0, kotlin.math.abs(it), false, 0)
                    }
                    val report = SequenceReview.stock(StockExample(1000L, null, steps))
                    val hit = report.found.single()
                    assertEquals(target - total, hit.input)
                    assertEquals(count, hit.edit.index)
                    assertEquals("MATCH", report.forecast?.verdict)
                    assertTrue(report.spent <= ForgeCore.Profile.MOBILE.budget)
                    assertTrue(hit.before.refused.all { it >= count } && hit.after.refused.all { it >= count })
                    assertNotEquals(hit.before.refused, hit.after.refused)
                }
            }
        }
    }

    /** Независимый перебор исходных остатков. При суммах до 16 включительно
     * на остатках больше 32 можно провести все списания в любом порядке. */
    @Test fun compareAgainstAllBalancesAndBothSwaps() {
        var old = 0
        var gain = 0
        var quiet = 0
        for (first in 1..16) for (middle in 1..16) for (last in 1..16) for (mixed in listOf(true, false)) {
            val changes = listOf(first, if (mixed) middle else -middle, -last)
            val steps = changes.map { StockExample.Step(it > 0, kotlin.math.abs(it.toLong()), false, 0) }
            fun outcome(n: Int, order: List<Int>): Pair<Int, Int> {
                var value = n
                var refused = 0
                for (id in order) {
                    if (value + changes[id] >= 0) value += changes[id] else refused += 1 shl id
                }
                return value to refused
            }
            fun differs(n: Int): Boolean {
                val original = outcome(n, listOf(0, 1, 2))
                return original != outcome(n, listOf(1, 0, 2)) || original != outcome(n, listOf(0, 2, 1))
            }
            val base = differs(0) || differs(100)
            val possible = base || (1..32).any(::differs)
            val report = SequenceReview.stock(StockExample(100L, null, steps))
            assertTrue(report.spent <= ForgeCore.Profile.MOBILE.budget)
            val hit = report.found.singleOrNull()
            assertEquals(changes.toString(), possible, hit != null)
            if (hit != null) assertTrue(differs(hit.input.toInt()))
            when {
                base -> { assertNull(report.forecast); old++ }
                possible -> {
                    assertEquals(1, hit!!.edit.index)
                    assertEquals("MATCH", report.forecast?.verdict)
                    gain++
                }
                else -> { assertNull(changes.toString(), report.forecast); quiet++ }
            }
        }
        assertTrue(gain > 0 && quiet > 0)
        println("Тройки движений. До " + old + ", дополнительно " + gain + ", без различия " + quiet)
        val large = StockExample.Step(true, Long.MAX_VALUE, false, 0)
        val debit = StockExample.Step(false, 11, false, 0)
        assertNull(SequenceReview.stock(StockExample(0, null, listOf(large, large, debit))).forecast)
    }
}
