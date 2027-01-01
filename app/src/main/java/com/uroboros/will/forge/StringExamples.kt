package com.uroboros.will.forge

/**
 * Модель ограниченного строкового выражения. Читаем всё объявление и применяем
 * только известные операции к данным. Не загружаем JAR и не вызываем чужой код.
 * Пределы длины и числа операций объявлены для телефона.
 */
internal object StringExamples {
    data class Case(val input: String, val expected: String)

    class Spec(goal: String, prompt: String, val examples: List<Case>, val controls: List<Case>) :
        TaskExamples(goal, prompt, examples.size, controls.size, "String") {
        override fun check(code: String, hidden: Boolean): TaskExamples.Result? {
            val operation = StringExamples.parse(code) ?: return null
            val cases = if (hidden) controls else examples
            var matched = 0
            var first: String? = null
            var index: Int? = null
            for ((input, expected) in cases) {
                val actual = operation(input)
                if (actual == expected) matched++
                else if (first == null) {
                    if (!hidden) index = matched
                    first = "вход \"$input\", ожидалось \"$expected\", получено \"$actual\""
                }
            }
            return TaskExamples.Result(cases.size, matched, first, index)
        }
    }

    // Кавычки задают границы, поэтому запятые, стрелки и пробелы внутри сохраняются.
    private val quoted = Regex("""(?:"([^"\\\r\n]{0,80})"|«([^«»\\\r\n]{0,80})»)""")
    private val arrow = Regex("""[ \t]*(?:→|->|=>)[ \t]*""")
    private val separator = Regex("""[ \t]*(?:[,;]|\r?\n)\s*""")

    fun rows(text: String): List<Case>? {
        val data = text.trim().removeSuffix(".").trimEnd()
        var pos = 0
        fun string(): String? {
            val match = quoted.matchAt(data, pos) ?: return null
            pos = match.range.last + 1
            return match.groups[1]?.value ?: match.groups[2]?.value
        }
        val result = mutableListOf<Case>()
        while (result.size < 12) {
            val input = string() ?: return null
            val delim = arrow.matchAt(data, pos) ?: return null
            pos = delim.range.last + 1
            result.add(Case(input, string() ?: return null))
            if (pos == data.length) return result
            val next = separator.matchAt(data, pos) ?: return null
            pos = next.range.last + 1
        }
        return null
    }

    private const val NAME = "[a-zA-Z_][a-zA-Z_0-9]*"
    private val header = Regex(
        """(?:package\s+com\.uroboros\.util\s+)?(object\s+TextFold\s*\{\s*)?""" +
            """(?:public\s+)?fun\s+$NAME\s*\(\s*($NAME)\s*:\s*String\s*\)\s*(?::\s*String\s*)?=\s*($NAME)"""
    )
    private val unary = Regex("""\s*\.\s*(lowercase|uppercase|trim)\s*\(\s*\)""")
    // Литералы одного вида и одной длины. Без интерполяции и экранирования.
    private val replace = Regex(
        """\s*\.\s*replace\s*\(\s*(['"])([^'"\\\r\n$]{1,2})\1\s*,\s*\1([^'"\\\r\n$]{1,2})\1\s*\)"""
    )

    fun parse(code: String): ((String) -> String)? = read(code, null)

    /** Только после полной сверки выражения. Две независимые замены
     * на одну букву. Первая не создаёт входов для второй и наоборот. */
    fun pair(code: String): List<Int>? {
        val s = code.trim()
        val h = header.matchAt(s, 0) ?: return null
        val op = unary.matchAt(s, h.range.last + 1) ?: return null
        if (op.groupValues[1] != "lowercase") return null
        val a = replace.matchAt(s, op.range.last + 1) ?: return null
        val b = replace.matchAt(s, a.range.last + 1) ?: return null
        if (s.substring(b.range.last + 1).trim() != (if (h.groups[1] == null) "" else "}")) return null
        val x = a.groupValues[2].singleOrNull() ?: return null
        val y = b.groupValues[2].singleOrNull() ?: return null
        val z = a.groupValues[3].singleOrNull() ?: return null
        if (b.groupValues[3] != z.toString() || z != z.lowercaseChar() || !z.isLowerCase()) return null
        if (!x.isUpperCase() || !y.isUpperCase() || x.lowercase().length != 1 || y.lowercase().length != 1 ||
            x.lowercaseChar() == x || y.lowercaseChar() == y ||
            setOf(x.lowercaseChar(), y.lowercaseChar(), z).size != 3) return null
        return listOf(a.groups[2]!!.range.first, b.groups[2]!!.range.first)
    }

    // Пробелы внутри и снаружи, буква ё и смешанный регистр различают все 24 варианта.
    val probes = listOf(" Ёж и ёж ", " ЛЁН и мёд ", " Ёлка и лёд ", " Ёмкий объём ")

    fun questions(rows: List<Case>) =
        (listOf(" -Ёж-ёж- ", "А_Б-В.Г,Д", " А-Б ", "Страße и Ёж") + probes)
            .asSequence().filter { x -> rows.none { it.input == x } }

    private const val MAX_OPS = 8
    private const val MAX_LENGTH = 2048
    private enum class Limit { LENGTH, OPERATIONS }

    // Только точные позиции из полного разбора. Содержимое строковых
    // литералов нельзя принять за вызов или вырезать по совпадению текста.
    private class Edit(val span: IntRange, val replacement: String) {
        fun apply(source: String, remove: IntRange? = null): String {
            // Индексы принадлежат исходнику. Делаем правую замену первой.
            if (remove == null) return source.replaceRange(span, replacement)
            if (remove.first > span.last) return source.removeRange(remove).replaceRange(span, replacement)
            check(remove.last < span.first)
            return source.replaceRange(span, replacement).removeRange(remove)
        }
    }

    private class Edits {
        val drafts = mutableListOf<Edit>()
        val letters = linkedSetOf<Char>()
        var redundant: IntRange? = null
    }

    class Review(
        val draft: String? = null, val cuts: Int = 0, val restored: Int = 0,
        val choices: Int = 0, val question: String? = null, val lengthCuts: Int = 0,
    ) {
        val disputed get() = restored > 0 && choices > 1
        fun evidence(): String {
            val limit = if (lengthCuts > 0) "$MAX_LENGTH знаков" else "$MAX_OPS операций"
            return "Предел разбора ($limit) отсёк правок — $cuts. " +
                "Дополнительно подошло после сокращения — $restored. Всего подходит — $choices."
        }
    }

    fun repair(code: String, examples: List<Case>): String? = review(code, examples).draft

    /** Воспроизводим старый одиночный выбор только при чтении его квитанции. */
    fun archivedRepair(code: String, examples: List<Case>): String? =
        search(code, examples, emptySet(), recover = false).draft

    fun review(code: String, examples: List<Case>, reserved: Set<String> = emptySet()): Review =
        search(code, examples, reserved, recover = true)

    private fun search(code: String, examples: List<Case>, reserved: Set<String>, recover: Boolean): Review {
        val edits = Edits()
        val original = read(code, edits) ?: return Review()
        if (examples.all { original(it.input) == it.expected }) return Review()
        val live = linkedMapOf<String, (String) -> String>()
        val source = code.trim()
        val cut = mutableListOf<Edit>()
        var lengthCuts = 0
        fun test(edit: Edit, remove: IntRange? = null) {
            val draft = edit.apply(source, remove)
            val op = read(draft, null) { limit ->
                if (remove == null) {
                    cut.add(edit)
                    if (limit == Limit.LENGTH) lengthCuts++
                }
            } ?: return
            if (examples.all { op(it.input) == it.expected }) live[draft] = op
        }
        for (edit in edits.drafts) test(edit)
        val before = live.size
        val redundant = edits.redundant
        if (recover && cut.isNotEmpty() && redundant != null) {
            // После lowercase эта прописная буква не встречается. Освобождаем
            // одну операцию в копии. Возвращаем только отсечённые правки.
            val same = parse(source.removeRange(redundant))
            if (same != null && examples.all { same(it.input) == original(it.input) }) {
                for (edit in cut) test(edit, redundant)
            }
        }
        val added = live.size - before
        val question = if (added > 0 && live.size > 1) {
            // Сначала проверяем сочетание букв из самих замен. При занятом
            // входе пробуем обратный порядок и подмножества. Ответы закрыты.
            val letters = edits.letters.filter { it.isLetter() }
            val probes = buildList {
                fun both(s: String) {
                    if (s.isNotEmpty()) { add(s); add(s.reversed()) }
                }
                val all = letters.joinToString("")
                both(all)
                for (i in all.indices) both(all.removeRange(i, i + 1))
                addAll(questions(examples).toList())
            }
            ForgeQuestions.separate(live.values.toList(), probes, reserved + examples.map { it.input },
                ForgeCore.Profile.MOBILE.budget) { op, x -> op(x) }
        } else null
        return Review(live.keys.singleOrNull(), cut.size, added, live.size, question, lengthCuts)
    }

    private fun read(code: String, options: Edits?, onLimit: (Limit) -> Unit = {}): ((String) -> String)? {
        if (code.length > MAX_LENGTH) {
            onLimit(Limit.LENGTH)
            return null
        }
        val source = code.trim()
        val head = header.matchAt(source, 0) ?: return null
        if (head.groupValues[2] != head.groupValues[3]) return null
        val body = if (head.groups[1] == null) source else {
            if (!source.endsWith('}')) return null
            source.dropLast(1).trimEnd()
        }
        val ops = mutableListOf<(String) -> String>()
        var pos = head.range.last + 1
        var lower = false
        while (pos < body.length) {
            if (ops.size >= MAX_OPS) {
                onLimit(Limit.OPERATIONS)
                return null
            }
            val simple = unary.matchAt(body, pos)
            if (simple != null) {
                lower = simple.groupValues[1] == "lowercase"
                when (simple.groupValues[1]) {
                    "lowercase" -> ops.add { it.lowercase() }
                    "uppercase" -> ops.add { it.uppercase() }
                    "trim" -> ops.add { it.trim() }
                    else -> return null
                }
                pos = simple.range.last + 1
            } else {
                val change = replace.matchAt(body, pos) ?: return null
                val from = change.groupValues[2]
                val to = change.groupValues[3]
                if (from.length != to.length || from.any { it.isSurrogate() } || to.any { it.isSurrogate() } ||
                    (change.groupValues[1] == "'" && from.length != 1)) return null
                ops.add { it.replace(from, to) }
                if (options != null && lower) {
                    // После lowercase прописная буква не встречается. Две разные
                    // буквы с одной целью модель иногда объединяет в подстроку.
                    if (from.length == 1 && from.lowercase().length == 1 && from != from.lowercase()) {
                        options.drafts.add(Edit(change.groups[2]!!.range, from.lowercase()))
                        if (options.redundant == null && from.single().isUpperCase())
                            options.redundant = change.range
                        options.letters.add(from.lowercase().single())
                    } else if (from.length == 2 && from[0] != from[1] && to[0] == to[1] && to[0] !in from) {
                        val split = from.map { ".replace('$it', '${to[0]}')" }.joinToString("")
                        options.drafts.add(Edit(change.range, split))
                        options.letters.addAll(from.toList())
                    }
                }
                lower = false
                pos = change.range.last + 1
            }
        }
        return { input -> ops.fold(input) { text, op -> op(text) } }
    }
}
