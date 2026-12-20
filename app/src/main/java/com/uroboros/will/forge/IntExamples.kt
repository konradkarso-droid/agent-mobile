package com.uroboros.will.forge

/**
 * Проверка модели одного выражения, без запуска файла. Нет разрешения имён
 * проекта, импортов, пользовательских вызовов или обхода непонятных участков.
 * Поддерживаем только целый файл известной формы после успешной компиляции.
 */
internal object IntExamples {
    data class Case(val input: Int, val expected: Int)
    data class Failure(val sample: Case, val actual: Int) {
        fun describe() = "вход ${sample.input}, ожидалось ${sample.expected}, получено $actual"
    }
    data class Check(val total: Int, val failures: List<Failure>) {
        val matched get() = total - failures.size
        fun describe() = "по выражению совпало $matched/$total" +
            (failures.firstOrNull()?.let { " · ${it.describe()}" } ?: "")
    }

    private val marker = Regex("""(?:^|\s)пример(?:ы)?\s*:""", RegexOption.IGNORE_CASE)
    private val control = Regex("""(?:^|\s)контроль\s*:""", RegexOption.IGNORE_CASE)
    private val pair = Regex("""(-?[0-9]{1,10})\s*(?:→|->|=>)\s*(-?[0-9]{1,10})""")

    data class Spec(val goal: String, val prompt: String, val examples: List<Case>, val controls: List<Case>)

    fun parse(task: String): List<Case>? = spec(task)?.examples

    /** Отложенные пары видит только проверка. Неверный блок не отправляем модели как текст. */
    fun spec(task: String): Spec? {
        val hidden = control.find(task)
        val prompt = if (hidden == null) task else task.substring(0, hidden.range.first).trimEnd()
        val start = marker.find(prompt) ?: return if (hidden == null) Spec(task, task, emptyList(), emptyList()) else null
        val goal = prompt.substring(0, start.range.first).trimEnd()
        if (goal.isBlank()) return null
        val examples = rows(prompt.substring(start.range.last + 1)) ?: return null
        val controls = if (hidden == null) emptyList() else rows(task.substring(hidden.range.last + 1)) ?: return null
        if (examples.size + controls.size > 12 || controls.any { c -> examples.any { it.input == c.input } }) return null
        return Spec(goal, prompt, examples, controls)
    }

    private fun rows(text: String): List<Case>? {
        val data = text.trim().removeSuffix(".").replace('−', '-')
        val rows = data.split(Regex("""[,;]\s*|\r?\n"""))
        if (rows.size !in 1..12) return null
        val result = mutableListOf<Case>()
        for (row in rows) {
            val (x, y) = pair.matchEntire(row.trim())?.destructured ?: return null
            val point = Case(x.toIntOrNull() ?: return null, y.toIntOrNull() ?: return null)
            if (result.any { it.input == point.input }) return null
            result.add(point)
        }
        return result
    }

    private val token = Regex("""[A-Za-z_][A-Za-z_0-9]*|[0-9]+|[(){}:.,=+*/;%-]""")

    private fun words(code: String): List<String>? {
        if (code.length > 2048 || "++" in code || "--" in code) return null
        val words = mutableListOf<String>()
        var pos = 0
        while (pos < code.length) {
            if (code[pos].isWhitespace()) { pos++; continue }
            val part = token.matchAt(code, pos) ?: return null
            if (words.size >= 160) return null
            words.add(part.value)
            pos = part.range.last + 1
        }
        // Перенос в блоке может начать следующее выражение после return.
        if ("{" in words && code.substringAfter('{').substringBefore('}').trim().any { it == '\n' || it == '\r' }) return null
        return words
    }

    /** Нормализуем лишь объявление и чтения единственного параметра. Имя
     * функции, числа, знаки и имена вызываемых методов сохраняются. */
    fun pattern(code: String, input: Int): String? {
        val words = words(code) ?: return null
        val marked = words.toMutableList()
        return try {
            Reader(words, input) { marked[it] = "@" }.read()
            marked.joinToString("\u0000")
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: ArithmeticException) {
            null
        }
    }

    fun check(code: String, cases: List<Case>): Check? {
        if (cases.size !in 1..12) return null
        val words = words(code) ?: return null
        return try {
            Check(cases.size, cases.mapNotNull { sample ->
                val value = Reader(words, sample.input).read()
                if (value == sample.expected) null else Failure(sample, value)
            })
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: ArithmeticException) {
            null
        }
    }

    private class Reader(
        private val words: List<String>, private val value: Int,
        private val onParameter: ((Int) -> Unit)? = null,
    ) {
        private var pos = 0
        private lateinit var parameter: String

        private fun next(): String = requireNotNull(words.getOrNull(pos++))
        private fun take(word: String): Boolean {
            if (words.getOrNull(pos) != word) return false
            pos++
            return true
        }
        private fun requireToken(word: String) = require(take(word))
        private fun name() = next().also { require(it.first().isLetter() || it.startsWith('_')) }

        fun read(): Int {
            take("public")
            requireToken("fun")
            name()
            requireToken("(")
            parameter = name()
            onParameter?.invoke(pos - 1)
            requireToken(":")
            requireToken("Int")
            requireToken(")")
            val typed = take(":")
            if (typed) requireToken("Int")
            val block = take("{")
            if (block) {
                require(typed)
                requireToken("return")
            } else requireToken("=")
            val result = expression(0)
            take(";")
            if (block) requireToken("}")
            require(pos == words.size)
            return result
        }

        // JVM Int, включая переполнение. Глубина и число операций ограничены независимо.
        private fun expression(depth: Int): Int {
            require(depth <= 12)
            var n = product(depth)
            while (true) n = when {
                take("+") -> n + product(depth)
                take("-") -> n - product(depth)
                else -> return n
            }
        }

        private fun product(depth: Int): Int {
            var n = factor(depth)
            while (true) n = when {
                take("*") -> n * factor(depth)
                take("/") -> n / factor(depth)
                take("%") -> n % factor(depth)
                else -> return n
            }
        }

        private fun factor(depth: Int): Int {
            val negative = take("-")
            var n = when {
                take("(") -> expression(depth + 1).also { requireToken(")") }
                take(parameter) -> { onParameter?.invoke(pos - 1); value }
                words.getOrNull(pos)?.firstOrNull()?.isDigit() == true -> next().toInt()
                else -> {
                    val math = take("kotlin")
                    if (math) { requireToken("."); requireToken("math"); requireToken(".") }
                    val op = next()
                    require(if (math) op == "min" || op == "max" else op == "minOf" || op == "maxOf")
                    requireToken("(")
                    val a = expression(depth + 1)
                    requireToken(",")
                    val b = expression(depth + 1)
                    requireToken(")")
                    if (op == "min" || op == "minOf") minOf(a, b) else maxOf(a, b)
                }
            }
            while (take(".")) {
                val op = next()
                requireToken("(")
                val bound = expression(depth + 1)
                n = when (op) {
                    "coerceAtLeast" -> n.coerceAtLeast(bound)
                    "coerceAtMost" -> n.coerceAtMost(bound)
                    else -> {
                        require(op == "coerceIn")
                        requireToken(",")
                        n.coerceIn(bound, expression(depth + 1))
                    }
                }
                requireToken(")")
            }
            return if (negative) -n else n
        }
    }
}
