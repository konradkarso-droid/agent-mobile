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
            return check(hidden, StringExamples.parse(code) ?: return null)
        }

        fun check(hidden: Boolean, operation: (String) -> String): TaskExamples.Result {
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

    const val MAX_OPS = 8
    const val MAX_LENGTH = 2048
    enum class Limit { LENGTH, OPERATIONS }

    // Поиску правок нужны только буквальные замены вслед за lowercase.
    // Данные о них применимы лишь после успешного разбора всего объявления.
    fun read(code: String, afterLower: ((MatchResult) -> Unit)?,
             onLimit: (Limit) -> Unit = {}): ((String) -> String)? {
        val ops = operations(code, afterLower, onLimit) ?: return null
        return { input -> ops.fold(input) { text, op -> op.apply(text) } }
    }

    // Данные для проб берём из того же полного разбора, что и при проверке кода.
    class Operation(val apply: (String) -> String, val literal: String? = null, val replacement: String? = null,
                    val trim: Boolean = false, val lower: Boolean = false)

    fun operations(code: String, afterLower: ((MatchResult) -> Unit)? = null,
                   onLimit: (Limit) -> Unit = {}): List<Operation>? {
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
        val ops = mutableListOf<Operation>()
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
                    "lowercase" -> ops.add(Operation({ it.lowercase() }, lower = true))
                    "uppercase" -> ops.add(Operation({ it.uppercase() }))
                    "trim" -> ops.add(Operation({ it.trim() }, trim = true))
                    else -> return null
                }
                pos = simple.range.last + 1
            } else {
                val change = replace.matchAt(body, pos) ?: return null
                val from = change.groupValues[2]
                val to = change.groupValues[3]
                if (from.length != to.length || from.any { it.isSurrogate() } || to.any { it.isSurrogate() } ||
                    (change.groupValues[1] == "'" && from.length != 1)) return null
                ops.add(Operation({ it.replace(from, to) }, from, to))
                if (lower) afterLower?.invoke(change)
                lower = false
                pos = change.range.last + 1
            }
        }
        return ops
    }
}
