package com.uroboros.will.forge

import com.uroboros.will.forge.SequenceProbe.Change
import com.uroboros.will.tasks.ChatTaskPlan
import com.uroboros.will.tasks.ForgeDialogue
import org.junit.Assert.*
import org.junit.Test

class SequenceProbeTest {
    private val source = "fun f(s: String): String = s"
    private val stock = "Создай приложение для учёта материалов на компьютере без сети, " +
        "приход и списание, остаток, запрет ухода в минус, сохранение после перезапуска"
    private fun chat(text: String): ForgeDialogue.Reply {
        val dialogue = ForgeDialogue()
        val build = ChatTaskPlan.forgeBuildRequest(text)
        assertTrue(text, build)
        val reply = checkNotNull(ChatTaskPlan.receiveForge(dialogue, text, build))
        assertNull(reply.task)
        assertNull(reply.selected)
        return reply
    }

    @Test fun findsOrderAndOmissionButDoesNotInventARepeatEffect() {
        val code = "$source.trim().replace(' ', '_')"
        val answer = chat("Разбери код: $code").message
        assertTrue(answer, "Перестановка шагов 1 и 2" in answer && "Пропуск" in answer)
        assertFalse("Повтор шага" in answer)
        val control = chat("Разбери функцию: $source.trim().lowercase()").message
        assertFalse(control, "Перестановка" in control)
        assertTrue(control, "не доказывает" in control)
        assertFalse("Перестановка" in chat("Разбери код: $source").message)
    }

    @Test fun probeComesFromTheProgramAndTheTailMustParse() {
        val code = "$source.replace('λ', 'ψ').replace('ψ', 'Ω')"
        val hit = SequenceReview.strings(checkNotNull(StringExamples.operations(code)))
            .found.single { it.edit.kind == Change.SWAP }
        assertTrue("λ" in hit.input)
        assertEquals(hit.input.replace('λ', 'ψ').replace('ψ', 'Ω'), hit.before)
        assertEquals(hit.input.replace('ψ', 'Ω').replace('λ', 'ψ'), hit.after)
        assertTrue("Не смог" in chat("Разбери код: $code.other()").message)
        assertNull(SequenceReview.text("$source.trim()" + ".trim()".repeat(8)))
        assertNull(ForkRequest.review("Он просил разобрать код: $code"))
    }

    @Test fun repetitionCanCreateASecondMatchAcrossEitherEdge() {
        for ((from, to) in listOf("ab" to "aa", "ab" to "bb", "фщ" to "фф", "λψ" to "ψψ")) {
            val code = source + """.replace("$from", "$to")"""
            val hit = SequenceReview.strings(checkNotNull(StringExamples.operations(code)))
                .found.single { it.edit.kind == Change.REPEAT }
            assertEquals(hit.input.replace(from, to), hit.before)
            assertEquals(hit.before.replace(from, to), hit.after)
            assertNotEquals(hit.before, hit.after)
            assertTrue("Повтор шага" in chat("Разбери код: $code").message)
        }
    }

    @Test fun budgetIncludesBothReplaysAndIndeterminateIsNotAgreement() {
        for (limit in 0..4) {
            var calls = 0
            val result = SequenceProbe.inspect(listOf("a", "b"), listOf(Unit), setOf(Change.SWAP), limit) { s, _ ->
                calls++
                s.joinToString("")
            }
            assertEquals(calls, result.spent)
            assertTrue(calls <= limit)
            assertEquals(limit == 4, result.found.isNotEmpty())
            assertEquals(limit < 4, result.cut)
        }
        var calls = 0
        val unstable = SequenceProbe.inspect(listOf("a"), listOf(Unit), setOf(Change.REPEAT)) { _, _ -> ++calls }
        assertTrue(unstable.found.isEmpty())
        assertEquals(1, unstable.unknown)
        val missing = SequenceProbe.inspect(listOf("a"), listOf(Unit), setOf(Change.OMIT)) { s, _ -> s.firstOrNull() }
        assertTrue(missing.found.isEmpty())
        assertEquals(1, missing.unknown)
    }

    @Test fun stockKeepsIdentityOfRefusalsAndNeverEditsTheRequest() {
        val steps = listOf(StockExample.Step(false, 5, false, 0), StockExample.Step(false, 5, true, 0))
        val example = StockExample(5, null, steps)
        val hit = SequenceReview.stock(example).found.single()
        assertEquals(0L, hit.before.balance)
        assertEquals(hit.before.balance, hit.after.balance)
        assertEquals(setOf(1), hit.before.refused)
        assertEquals(setOf(0), hit.after.refused)
        assertEquals(steps, example.steps)
        val single = chat("$stock, например, было 10, списали 5, осталось 5")
        assertFalse("перестановках соседних" in single.message)
        val reply = chat("$stock, например, было 10, пришло 12, списали 5, осталось 17")
        assertTrue(reply.message, "отдельной пробе с нулевым остатком" in reply.message)
        assertEquals(10L, reply.stockExample?.initial)
        assertEquals(17L, reply.stockExample?.steps?.last()?.balance)
        val disputed = chat("$stock, например, было 10, пришло 12, списали 5, осталось 16")
        assertFalse("перестанов" in disputed.message || "при обмене" in disputed.message)
        assertNull(disputed.stockExample)
    }

    @Test fun projectUsesDependenciesWithoutClosingTheGraph() {
        val request = "Создай приложение для учёта расходов на телефоне без интернета"
        val plan = ApplicationPlan.design(request)
        val note = checkNotNull(SequenceReview.plan(plan))
        assertTrue(note, "Подсчёт" in note && "Хранение" in note)
        assertTrue(note in chat(request).message)
        assertTrue(plan.graph.items.none { it.closed || it.evidence != null })
        assertNull(SequenceReview.plan(ApplicationPlan.design("Создай приложение для заметок")))
    }

    /** Контроль перебирает все 156 входов длины 0–3. Кузница их не получает.
     * Сравниваем два алфавита и две серии по 240 цепочек из восьми шагов. */
    @Test fun compareWithAnIndependentShortStringSearch() {
        for ((alphabet, pair, replacement) in listOf(
                Triple("ab AB", "ab", "aa"), Triple("ёж ЁЖ", "ёж", "жж"), Triple("ab AB", "ba", "ab")
        )) {
            val reserve = alphabet == "ab AB" && pair == "ba"
            val from = if (reserve) 'a' else pair[0]
            val to = if (reserve) 'B' else pair[1]
            val suffixes = listOf(".trim()", ".lowercase()", ".uppercase()", ".replace(' ', '_')",
                ".replace('" + from + "', '" + to + "')", """.replace("$pair", "$replacement")""")
            fun evaluate(order: List<Int>, input: String) = order.fold(input) { text, op ->
                when (op) {
                    0 -> text.trim()
                    1 -> text.lowercase()
                    2 -> text.uppercase()
                    3 -> text.replace(" ", "_")
                    4 -> text.replace(from, to)
                    else -> text.replace(pair, replacement)
                }
            }
            fun words(size: Int): List<String> = if (size == 0) listOf("")
                else words(size - 1).flatMap { prefix -> alphabet.map { prefix + it } }
            val inputs = (0..3).flatMap(::words)
            val hits = IntArray(3)
            fun checkOrder(order: List<Int>) {
                val code = source + order.joinToString("") { suffixes[it] }
                val report = SequenceReview.strings(checkNotNull(StringExamples.operations(code)))
                assertTrue(report.spent <= ForgeCore.Profile.MOBILE.budget)
                for (kind in Change.entries) {
                    fun edit(i: Int) = order.toMutableList().apply {
                        when (kind) {
                            Change.SWAP -> java.util.Collections.swap(this, i, i + 1)
                            Change.REPEAT -> add(i + 1, order[i])
                            Change.OMIT -> removeAt(i)
                        }
                    }
                    val different = order.indices.any { i ->
                        if (kind == Change.SWAP && i == order.lastIndex) return@any false
                        val other = edit(i)
                        inputs.any { evaluate(order, it) != evaluate(other, it) }
                    }
                    val hit = report.found.singleOrNull { it.edit.kind == kind }
                    // В исходном алфавите нет сигмы. Для пары с изменением
                    // регистра отдельно проверяем границу слова, не меняя
                    // состав и счётчики прежней серии из 156 входов.
                    val boundary = kind == Change.SWAP && order.size == 2 && 1 in order && 3 in order &&
                        alphabet.filter { it.isLetter() }.any {
                            val x = it.toString() + " Σ"
                            evaluate(order, x) != evaluate(edit(0), x)
                        }
                    assertEquals("$code $kind", different || boundary, hit != null)
                    if (hit != null) {
                        if (different) hits[kind.ordinal]++ else assertEquals("MATCH", report.forecast?.verdict)
                        assertEquals(hit.before, evaluate(order, hit.input))
                        assertEquals(hit.after, evaluate(edit(hit.edit.index), hit.input))
                        assertNotEquals(hit.before, hit.after)
                    }
                }
            }
            if (!reserve) {
                for (a in suffixes.indices) for (b in suffixes.indices) for (c in -1..suffixes.lastIndex)
                    checkOrder(listOf(a, b, c).filter { it >= 0 })
                assertArrayEquals(intArrayOf(116, 233, 49), hits)
            }
            if (alphabet == "ab AB") {
                hits.fill(0)
                val random = kotlin.random.Random(if (reserve) 7031 else 20270102)
                repeat(240) { checkOrder(List(8) { random.nextInt(suffixes.size) }) }
                assertArrayEquals(if (reserve) intArrayOf(185, 229, 51) else intArrayOf(156, 228, 43), hits)
            }
        }
    }

    /** Две разные замены могут бороться за одни и те же буквы.
     * Контроль ищет перестановку на 121 строке для каждой из 72 × 72 пар. */
    @Test fun adjacentReplacementsAreCheckedAcrossTheirBoundary() {
        fun words(n: Int): List<String> = if (n == 0) listOf("")
            else words(n - 1).flatMap { prefix -> "abc".map { prefix + it } }
        val data = (0..4).flatMap(::words)
        val pairs = words(2)
        val replacements = pairs.flatMap { a -> pairs.filter { it != a }.map { a to it } }
        var changes = 0
        for ((a, b) in replacements) for ((c, d) in replacements) {
            val code = source + """.replace("$a","$b").replace("$c","$d")"""
            val report = SequenceReview.strings(checkNotNull(StringExamples.operations(code)))
            assertTrue(report.spent <= ForgeCore.Profile.MOBILE.budget)
            fun before(s: String) = s.replace(a, b).replace(c, d)
            fun after(s: String) = s.replace(c, d).replace(a, b)
            val hit = report.found.singleOrNull { it.edit.kind == Change.SWAP }
            assertEquals(code, data.any { before(it) != after(it) }, hit != null)
            if (hit != null) {
                assertEquals(hit.before, before(hit.input))
                assertEquals(hit.after, after(hit.input))
                assertNotEquals(hit.before, hit.after)
                changes++
            }
        }
        assertEquals(4842, changes)
    }

    @Test fun eightStepsStillExposeTheMissingFinalOperation() {
        val code = source + ".uppercase()".repeat(3) + ".lowercase().trim().trim().lowercase().replace(' ', '_')"
        val report = SequenceReview.strings(checkNotNull(StringExamples.operations(code)))
        val omit = report.found.single { it.edit.kind == Change.OMIT }
        assertEquals(7, omit.edit.index)
        assertTrue(' ' in omit.after && ' ' !in omit.before)
        assertTrue(report.spent <= ForgeCore.Profile.MOBILE.budget)
    }
}
