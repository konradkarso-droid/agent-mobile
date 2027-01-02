package com.uroboros.will.forge

import org.junit.Assert.*
import org.junit.Test

/** Опыт для выбора представления вопроса. Поиск шаблонов идёт только здесь.
 * Приложение получает короткую пробу и заново проверяет расхождение. */
class RepresentationStudyTest {
    private val ordinary = StringSearch.questions(emptyList()).toList()
    private val frames = buildList {
        val letters = "АеёßΣя"
        for (a in letters) {
            add("$a#")
            add("#$a")
            add("#$a#")
            for (b in letters) {
                add("$a#$b")
                add("$a$b#")
                add("#$a$b")
                for (c in letters) {
                    add("$a#$b$c")
                    add("$a$b#$c")
                }
            }
        }
    }.sortedBy { it.length }

    private class Swap(val action: String, val from: Char, val to: Char) {
        private val pair = listOf(action, "replace('$from', '$to')").map {
            requireNotNull(StringExamples.parse("fun f(x: String): String = x.$it"))
        }

        fun distinguishes(inputs: List<String>) = SequenceProbe.inspect(
            pair, inputs, setOf(SequenceProbe.Change.SWAP),
        ) { order, x -> order.fold(x) { text, op -> op(text) } }.found.isNotEmpty()

        fun distinguishes(frame: String) = distinguishes(listOf(frame.replace('#', from)))
    }

    @Test fun learnContextsFromSwapsThenCheckOtherSeparatorsAndCombinedActions() {
        val single = listOf("trim()", "uppercase()", "lowercase()")
        val actions = single + listOf("trim().lowercase()", "trim().uppercase()")
        val symbols = ".,_ -"
        val (train, test) = actions.flatMap { name ->
            symbols.flatMap { a -> symbols.filter { it != a }.map { b -> Swap(name, a, b) } }
        }.partition { it.action in single && it.from !in "_-" && it.to !in "_-" }
        assertEquals(18, train.size)
        assertEquals(82, test.size)

        // Учитываем только расхождения, пропущенные прежними пробами.
        // При одинаковом выигрыше первым идёт короткий шаблон.
        val rules = mutableMapOf<String, String>()
        for ((action, rows) in train.groupBy { it.action }) {
            val missed = rows.filterNot { it.distinguishes(ordinary) }
            val best = frames.maxBy { frame -> missed.count { it.distinguishes(frame) } }
            if (missed.any { it.distinguishes(best) }) rules[action] = best
        }
        assertFalse("uppercase()" in rules)
        assertTrue("trim()" in rules)
        val old = test.filter { it.distinguishes(ordinary) }
        val found = test.filter { row -> row in old ||
            rules.any { (action, frame) -> action in row.action && row.distinguishes(frame) } }
        val exhaustive = test.filter { row -> row in old || frames.any { row.distinguishes(it) } }
        assertEquals(exhaustive, found)
        assertTrue(found.size > old.size)
        println("Шаблонов ${frames.size}, правила $rules, на новых парах ${old.size} → ${found.size}")
    }

    private fun part(id: String, description: String) =
        TextFragment(id, "r", requireNotNull(FirstDraft.preset(description)?.text))

    private val goal = "Напиши функцию по примерам"

    @Test fun bothOrdersRequireAnActualDifferenceOnThisPlatform() {
        val lower = part("a", "Переведи текст в нижний регистр")
        val upper = part("b", "Переведи текст в верхний регистр")
        val replace = part("c", "Замени точки на пробелы")
        for (op in listOf(lower, upper)) {
            val both = listOf(listOf(op, replace), listOf(replace, op))
            fun answers(x: String) = both.map { order -> order.fold(x) { text, step -> step.operation(text) } }
            fun row(x: String) = "«$x» → «${answers(x).first()}»"
            val open = "$goal\nПримеры: " + row("А.Б") + ", " + row("в.г")
            for (pool in both) {
                fun search(request: String) = ExampleSearch.from(TaskExamples.parse(request), fragments = pool)!!
                val before = search(open)
                assertNull(before.program)
                val probes = answers("А.Σ")
                if (probes.distinct().size == 1) {
                    assertNull(before.question)
                    continue
                }
                assertEquals("«А.Σ»", before.question)
                for ((i, answer) in probes.withIndex()) {
                    val solved = search("$open, «А.Σ» → «$answer»")
                    val run = StringExamples.parse(solved.program!!.code)!!
                    assertEquals(answers("Ж.Σ")[i], run("Ж.Σ"))
                    assertTrue(solved.spent <= ForgeCore.Profile.MOBILE.budget)
                }
            }
        }
    }

    @Test fun eachStageRetainsItsOwnLimit() {
        val rules = StringSearch.find(listOf(StringExamples.Case(" Ё.А _ёж Ж", "е.а__еж_ж"),
            StringExamples.Case(" Ёж-ЛЁН  ", "еж-лен"))).program!!
        val chain = StagePlan.fromFragments(listOf(rules, rules, rules))
        val spec = StringExamples.Spec(goal, "", listOf(StringExamples.Case(" ЁЖ Ёж ", "еж_еж")),
            listOf(StringExamples.Case(" СЁМГА ", "семга")))
        assertNull(StringExamples.parse("fun f(x: String): String = " + "x" + ".trim()".repeat(9)))
        assertEquals(1, chain.check(chain.code, spec, false)?.matched)
        assertEquals(1, chain.check(chain.code, spec, true)?.matched)
        assertNull(chain.check(chain.code.replaceFirst("lowercase", "uppercase"), spec, true))
        val bad = ExampleSearch.Program("text", "String", "", { it }) { it + ".trim()".repeat(9) }
        val over = StagePlan.fromFragments(listOf(rules, bad))
        assertNull(over.check(over.code, spec, true))
    }

    @Test fun onlyAlreadyObservedFailuresPayForTheThirdStep() {
        val strip = part("a", "Убери пробелы по краям")
        val dots = part("b", "Замени подчёркивания на точки")
        val lower = TextFragment("c", "r", StringSearch.find(listOf(
            StringExamples.Case(" Ё.А _ёж Ж", "_е.а__еж_ж"),
            StringExamples.Case(" Ёж-ЛЁН  ", "_еж-лен__"))).program!!)
        val pool = listOf(lower, strip, dots)
        val rows = listOf(" А.-б_В,Г ДЁ ", " Б.,В_Г-б Ё").map { x ->
            StringExamples.Case(x, x.trim().lowercase().replace('ё', 'е').replace(' ', '.').replace('_', '.'))
        }
        fun search(answer: String, repair: Boolean = false) = ExampleSearch.from(
            StringExamples.Spec(goal, "", rows, listOf(StringExamples.Case(" Ё _Ё", answer))),
            repair = repair, fragments = pool)!!
        val result = search("е..е")
        val plan = result.stages!!
        val review = result.composition!!.review!!
        assertTrue(review.observed)
        assertTrue(review.excluded > review.cost)
        assertTrue(result.spent <= ForgeCore.Profile.MOBILE.budget)
        assertEquals(3, plan.count)
        assertEquals(plan.code, search("ошибка").stages!!.code)
        assertEquals(1, plan.check(plan.code, StringExamples.Spec(goal, "", rows,
            listOf(StringExamples.Case(" Ё _Ё", "е..е"))), true)?.matched)
        assertEquals(0, plan.check(plan.code, StringExamples.Spec(goal, "", rows,
            listOf(StringExamples.Case(" Ё _Ё", "ошибка"))), true)?.matched)
        val unfiltered = search("е..е", repair = true)
        assertNull(unfiltered.program)
        assertEquals(ForgeCore.Decision.BUDGET, unfiltered.decision)
        assertNull(ForgeCore.Screen.observed(3, 3, 2, 2) { _, _ -> true })
        assertNull(ForgeCore.Screen.observed(3, 0, 1, 2) { _, _ -> true })
    }

    /** У трёх действий бывает более короткая реализация. Успехом считаем
     * только совпадение на всех десяти отложенных входах. Ответ на один
     * вопрос даёт исходная цепочка. На настоящем устройстве его даёт человек. */
    @Test fun unseenTasksAfterAtMostOneAnswer() {
        val names = listOf("точки", "дефисы", "запятые", "подчёркивания", "пробелы")
        val simple = names.flatMap { a -> names.filter { it != a }.map { b -> "Замени $a на $b" } } +
            listOf("Убери пробелы по краям", "Переведи текст в нижний регистр",
                "Переведи текст в верхний регистр", "Убери пробелы по краям и переведи текст в нижний регистр",
                "Убери пробелы по краям и переведи текст в верхний регистр")
        val library = simple.mapIndexed { i, text -> part(i.toString(), text) } + (0..5).map { i ->
            val start = StringSearch.basic(i % 2 == 1, i / 2 == 1, i / 2 == 2).textOperation!!
            val rows = listOf(" Ё.А _ёж Ж", "\u00a0-Ёлка -У_Б, ").map { x ->
                StringExamples.Case(x, start(x).replace('ё', 'е').replace('Ё', 'Е').replace(' ', '_'))
            }
            TextFragment((25 + i).toString(), "r", StringSearch.find(rows).program!!)
        }
        val groups = listOf(
            listOf("Ёлка -- ЖИВЁТ.  Г,д", " Дм_,.Ёж "),
            listOf("Ё", " З.Я.И-б.В_ёЯ ,", " Цвет "),
            listOf("Новый-Год", " ГДЕ_Ж, Ё. "),
            listOf("ё..ё", "Ё.Ь.Ш", " Б_В-Ж и ."),
            listOf(" Ж.р", "Раз,два-три", " О_И а Ё"),
            listOf("К.И", "Ж-И", "Ч_Е", "Е,Ш", "Е Я", " ЁЛКА "),
            listOf("Ё,Б-В. я_Г", " Ёж и ёж ", "М.Я", "ЁЖ"),
            listOf("ABCе", "    ", " .Ёж-К,И_Я ", "É.αΣ", "Ё,+Т_И- "),
        )
        val controls = listOf(" Т.Σ,Л-Σ", "М_Σ,ж.Σ", "αΣ,Γ ςЁ", "  Ж.Я Е-Ё", "ß,Еα_Ь",
            " Е,Я .-И", "\u00a0ЁЖ-КОЛЮЧКА ", "НОЧЬ-день", " ЖЁЛТЫЙ.ЁЖ-БУС ", "И_.А,С-Е")
        val random = kotlin.random.Random(9831)
        var used = 0
        var direct = 0
        var asked = 0
        var after = 0
        var failed = 0
        var spent = 0
        repeat(50_000) { index ->
            val pool = library.indices.shuffled(random).take(3).map { library[it] }
            val n = random.nextInt(27)
            val path = listOf(n / 9, n / 3 % 3, n % 3)
            fun row(x: String) = StringExamples.Case(x, path.fold(x) { text, j -> pool[j].operation(text) })
            val rows = groups[index % groups.size].map(::row)
            fun solve(open: List<StringExamples.Case>) = ExampleSearch.from(
                StringExamples.Spec(goal, "", open, emptyList()), fragments = pool)!!
            val first = solve(rows)
            if (first.composition == null) return@repeat
            used++
            spent += first.spent
            check(first.spent <= ForgeCore.Profile.MOBILE.budget)
            val question = first.question
            val open = if (question == null) rows else {
                asked++
                val x = question.removeSurrounding("«", "»")
                check(rows.none { it.input == x })
                rows + row(x)
            }
            val result = if (question == null) first else solve(open)
            check(result.spent <= ForgeCore.Profile.MOBILE.budget)
            val stages = result.stages ?: return@repeat
            val spec = StringExamples.Spec(goal, "", open, controls.map(::row))
            check(stages.matchesOpen(spec))
            if (stages.check(stages.code, spec, true)?.matched != controls.size) failed++
            else if (question == null) direct++ else after++
        }
        println("Составных задач $used, узлов первого поиска $spent, сразу $direct, " +
            "вопросов $asked, после ответа $after, не прошли контроль $failed")
        assertTrue(direct > 0 && after > 0 && direct + after <= used && after <= asked)
    }
}
