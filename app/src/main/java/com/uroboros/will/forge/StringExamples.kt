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

    /** Проверяем максимум одну правку на операцию. Скрытые входы сюда не передаются.
     * Если примеры допускают разные правки, выбор остаётся за моделью. */
    fun repair(code: String, examples: List<Case>): String? {
        val options = mutableListOf<String>()
        val original = read(code, options) ?: return null
        if (examples.none { original(it.input) != it.expected }) return null
        return options.distinct().singleOrNull { candidate ->
            val op = parse(candidate) ?: return@singleOrNull false
            examples.all { op(it.input) == it.expected }
        }
    }

    private fun read(code: String, options: MutableList<String>?): ((String) -> String)? {
        if (code.length > 2048) return null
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
            if (ops.size >= 8) return null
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
                        options.add(source.replaceRange(change.groups[2]!!.range, from.lowercase()))
                    } else if (from.length == 2 && from[0] != from[1] && to[0] == to[1] && to[0] !in from) {
                        val split = from.map { ".replace('$it', '${to[0]}')" }.joinToString("")
                        options.add(source.replaceRange(change.range, split))
                    }
                }
                lower = false
                pos = change.range.last + 1
            }
        }
        return { input -> ops.fold(input) { text, op -> op(text) } }
    }
}
