package com.uroboros.will.forge

import com.uroboros.will.tasks.ChatTaskPlan
import com.uroboros.will.tasks.ForgeDialogue
import org.junit.Assert.*
import org.junit.Test

class RepairQuestionTest {
    private val source = "fun f(x: String) = x"
    private val single = ".lowercase().replace('А','е')"
    private val pair = """.lowercase().replace("аб","ее")"""
    private val request = "Разбери код: $source$single$pair Примеры: «а» → «е», «-а» → «-е»"

    @Test fun analysisDoesNotConfirmAnOrderOrRevealControl() {
        fun read(text: String): String {
            val chat = ForgeDialogue()
            val build = ChatTaskPlan.forgeBuildRequest(text)
            assertTrue(build)
            val reply = requireNotNull(ChatTaskPlan.receiveForge(chat, text, build))
            assertNull(reply.task)
            assertNull(reply.selected)
            assertFalse(chat.active)
            return reply.message
        }
        assertTrue("для «б»" in read(request))
        val held = read("$request Контроль: «б» → «секрет»")
        assertTrue(held, "дают разные ответы" in held && "для «б»" !in held && "секрет" !in held)
        assertEquals(held, read("$request Контроль: «б» → «другое»"))
        for (y in listOf("е", "б")) assertTrue("одна из проверенных" in read("$request, «б» → «$y»"))
        assertTrue("Не нашёл" in read("$request, «б» → «!»"))
        assertTrue("Не смог" in read("$request в обход"))
        assertTrue("Не смог" in read(request.replace(pair, "$pair.extra()")))
        assertTrue("Не нашёл входа" in read(request.replace(pair, single)))
    }

    @Test fun newLetterMustPreserveEarlierDistinctions() {
        val rules = listOf<(String) -> String>(
            { "1" }, { if ('a' in it) "2" else "1" },
            { if (it == "ba") "3" else "1" })
        // На a совпадают 1 и 3. На ab расхождения всё ещё недостаточно.
        val q = RepairQuestion.infer(rules, linkedSetOf('a', 'b'), emptySet())
        assertEquals("ba", q.input)
        assertNull(RepairQuestion.infer(rules, setOf('a'), emptySet()).input)
        val tied = listOf<(String) -> String>({ it }, { it.replace("xy", "x") })
        assertEquals("xy", RepairQuestion.infer(tied, linkedSetOf('x', 'y'), emptySet()).input)
    }

    @Test fun countEveryPredictionAndRefuseAnUnstableReplay() {
        for (budget in 0..ForgeCore.Profile.MOBILE.budget) {
            var spent = 0
            val visited = mutableSetOf<String>()
            val rules = listOf<(String) -> String>({ visited += it; spent++; it }, { spent++; "z" })
            val q = RepairQuestion.infer(rules, setOf('a', 'b'), setOf("a"), budget)
            assertEquals(spent, q.spent)
            assertTrue(spent <= budget)
            assertFalse("a" in visited)
            assertEquals(if (budget < 4) null else "b", q.input)
        }
        var n = 0
        val changing = listOf<(String) -> String>({ (++n).toString() }, { "fixed" })
        assertNull(RepairQuestion.infer(changing, setOf('a'), emptySet()).input)
        val unsafe = listOf<(String) -> String>({ "«" }, { "z" })
        assertNull(RepairQuestion.infer(unsafe, setOf('a'), emptySet()).input)
    }

    @Test fun noSingleReplaceAndAllShortQuestionsOccupied() {
        // Другая структура. Нет правки регистра. Живы три способа
        // разбить пару, одиночные буквы и удвоения заняты контролем.
        for (alphabet in listOf("klmno", "цщижу", "δεθμρ", "żółćń")) {
            val a = alphabet.first()
            val z = alphabet.last()
            val parts = alphabet.substring(1, 4)
            val held = alphabet.take(4).flatMap { listOf("$it", "$it$it") }.toSet()
            val rows = listOf(StringExamples.Case("-$a", "-$z"), StringExamples.Case("$a!", "$z!"))
            for (shift in parts.indices) {
                val order = parts.drop(shift) + parts.take(shift)
                fun pair(c: Char) = if (c == parts.first()) "$a$c" else "$c$a"
                val code = source + order.map { """.lowercase().replace("${pair(it)}","$z$z")""" }.joinToString("")
                val result = StringExamples.review(code, rows, held)
                assertEquals(3, result.choices)
                val question = requireNotNull(result.question)
                assertFalse(question in held)
                assertTrue(requireNotNull(result.inquiry).spent <= ForgeCore.Profile.MOBILE.budget)
                for (target in order) {
                    fun output(s: String): String {
                        var text = s.lowercase()
                        for (c in order) text = if (c == target) text.replace(a, z).replace(c, z)
                            else text.replace(pair(c), "$z$z")
                        return text
                    }
                    val answer = StringExamples.Case(question, output(question))
                    val draft = requireNotNull(StringExamples.repair(code, rows + answer))
                    val run = requireNotNull(StringExamples.parse(draft))
                    for (probe in held) assertEquals(output(probe), run(probe))
                }
            }
        }
    }

    /** Повторяем семейства с двумя, тремя и четырьмя допустимыми правками.
     * Позиция правильной правки появляется только после выбора вопроса. */
    @Test fun separateAllPositionsAndRepeatWithAnotherAlphabetAndOperandOrder() {
        val earlier = listOf("щлпкд", "bhdmz", "сөюғэ", "ŋøłþe", "шtжfк", "wгdчe",
            "жзябё", "trixp", "кюёуа", "žбчèн", "юapкu", "тåдnы",
            "гяхшз", "nclab", "камыр", "aкöдс", "яøeхч", "βγδεα")
        val fresh = listOf("øчšяй", "lyzùt", "βёжκф", "љджсл", "шұіңх", "ögrüç", "գվաբե", "xykûr")
        for ((alphabets, reverse) in listOf(earlier to false, fresh to true)) {
            var answers = 0
            var moved = 0
            var checks = 0
            var cost = 0
            for (alphabet in alphabets) for (n in 2..4) for (position in 0 until n) {
                val letters = alphabet.take(n)
                val a = letters.first()
                val z = alphabet.last()
                val order = (1 until n).toMutableList().apply { add(position, 0) }
                fun literal(i: Int) = if (reverse) "${letters[i]}$a" else "$a${letters[i]}"
                val code = source + order.joinToString("") { i ->
                    if (i == 0) ".lowercase().replace('${a.uppercaseChar()}','$z')"
                    else """.lowercase().replace("${literal(i)}","$z$z")"""
                }
                val rows = listOf(StringExamples.Case("$a", "$z"), StringExamples.Case("-$a", "-$z"))
                val held = setOf(letters[1].toString())
                val result = StringExamples.review(code, rows, held)
                assertEquals(n, result.choices)
                assertNull(result.draft)
                val x = requireNotNull(result.question) { code }
                assertFalse(x in held || rows.any { it.input == x })
                if (n == 4) {
                    assertTrue(result.restored > 0)
                    assertNull(result.inquiry)
                } else {
                    val forecasts = requireNotNull(result.inquiry).spent
                    assertTrue(forecasts in 1..ForgeCore.Profile.MOBILE.budget)
                    cost += forecasts
                    val other = requireNotNull(StringExamples.review(code, rows, held + x).question)
                    assertFalse(other == x || other in held || rows.any { it.input == other })
                    moved++
                }
                val symbols = (letters + letters.uppercase() + "-").map { it.toString() }
                val pairs = symbols.flatMap { u -> symbols.map { u + it } }
                val controls = (symbols + pairs + pairs.flatMap { u -> symbols.map { u + it } })
                    .filter { s -> s != x && s !in held && rows.none { it.input == s } }
                val different = mutableSetOf<String>()
                for (target in order) {
                    fun expected(input: String): String {
                        var value = input.lowercase()
                        for (i in order) {
                            if (i == target) value = value.map { if (it == a || it == letters[i]) z else it }.joinToString("")
                            else if (i != 0) value = value.replace(literal(i), "$z$z")
                        }
                        return value
                    }
                    val y = expected(x)
                    assertTrue(different.add(y))
                    val selected = StringExamples.review(code, rows + StringExamples.Case(x, y), held)
                    assertEquals(1, selected.choices)
                    val run = requireNotNull(StringExamples.parse(requireNotNull(selected.draft)))
                    assertTrue(controls.all { run(it) == expected(it) })
                    answers++
                    checks += controls.size
                }
                assertNull(StringExamples.repair(code, rows + StringExamples.Case(x, "!")))
            }
            assertEquals(29 * alphabets.size, answers)
            assertEquals(5 * alphabets.size, moved)
            println("Repair questions: answers=$answers checks=$checks alternate=$moved forecasts=$cost")
        }
    }
}
