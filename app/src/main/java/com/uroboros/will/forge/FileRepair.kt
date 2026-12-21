package com.uroboros.will.forge

/**
 * Граница правки одного выбранного файла. Компилятор получает целый снимок,
 * модель — одну функцию. Из ответа берём только выражение после знака равенства.
 * Префикс, суффикс и даже пробелы в объявлении всегда принадлежат оригиналу.
 * Нет импортов, соседних объявлений, вывода типа, блоков или комментариев в теле.
 */
internal class FileRepair private constructor(
    private val prefix: String,
    val function: String,
    private val suffix: String,
    private val key: List<String>,
    private val expression: String,
) {
    val line = prefix.count { it == '\n' } + 1
    val lastLine = line + function.count { it == '\n' }

    fun apply(program: ExampleSearch.Program, spec: TaskExamples): String? =
        apply(function.dropLast(expression.length) + program.expression(key[1]), spec)

    fun apply(answer: String, spec: TaskExamples): String? {
        val proposal = read(answer, spec) ?: return null
        if (proposal.key != key || proposal.prefix.isNotEmpty() || proposal.suffix.isNotEmpty()) return null
        val newline = if ("\r\n" in prefix || "\r\n" in function || "\r\n" in suffix) "\r\n" else "\n"
        val body = proposal.expression.replace("\r\n", "\n").replace("\n", newline)
        if (body == expression) return null
        val revised = function.dropLast(expression.length) + body
        // Ошибочное предложение отбрасываем до второго kotlinc. Контроль
        // остаётся за пределами подбора и проверяется только после компиляции.
        val checked = spec.check(revised, hidden = false) ?: return null
        if (checked.matched != checked.total) return null
        return prefix + revised + suffix
    }

    /** Проверяем область правки заново при выдаче из локального архива. */
    fun diff(code: String, spec: TaskExamples): String? {
        val after = read(code, spec) ?: return null
        if (apply(after.function, spec) != code) return null
        val start = line + function.dropLast(expression.length).count { it == '\n' }
        return buildString {
            appendLine("Выражение со строки $start")
            expression.lines().forEach { appendLine("- $it") }
            after.expression.lines().forEach { appendLine("+ $it") }
        }
    }

    companion object {
        const val FORM = "Нужна одна функция через = с явными типами Int → Int или String → String, без импортов. Добавьте примеры того же типа."
        private const val NAME = "[A-Za-z_][A-Za-z_0-9]*"
        private val pkg = Regex("""package[ \t]+$NAME(?:\.$NAME)*+""")
        private val wrapper = Regex("""object\s+TextFold\s*\{\s*""")
        private val head = Regex(
            """(public\s+)?fun\s+($NAME)\s*\(\s*($NAME)\s*:\s*(Int|String)\s*\)\s*:\s*\4\s*=\s*"""
        )
        private val forbidden = Regex("""[{};=]|//|/\*|\*/|\b(fun|val|var|class|typealias|object|interface|package|import)\b""")

        fun read(code: String, spec: TaskExamples): FileRepair? {
            if (spec.count == 0 || code.isBlank() || code.length > ForgeRun.MAX_DRAFT_BYTES ||
                '\r' in code.replace("\r\n", "")) return null
            var start = 0
            var end = code.length
            var hasPackage = false
            // Сдвигаем только индексы. Восстановление файла из lines() потеряло бы CRLF.
            while (start < end) {
                val next = code.indexOf('\n', start).let { if (it < 0) end else it + 1 }
                val line = code.substring(start, next).trim()
                if (line.isNotEmpty() && !line.startsWith("//")) {
                    if (hasPackage || !pkg.matches(line)) break
                    hasPackage = true
                }
                start = next
            }
            while (end > start) {
                val last = code.lastIndexOf('\n', end - 1) + 1
                val line = code.substring(last, end).trim()
                if (line.isNotEmpty() && !line.startsWith("//")) break
                end = last - 1
            }
            if (start >= end) return null
            while (start < end && code[start].isWhitespace()) start++
            while (end > start && code[end - 1].isWhitespace()) end--
            val obj = wrapper.matchAt(code, start)
            if (obj != null) {
                if (code[end - 1] != '}') return null
                start = obj.range.last + 1
                end--
                while (end > start && code[end - 1].isWhitespace()) end--
            }
            if (start >= end) return null
            val decl = head.matchAt(code, start) ?: return null
            val body = decl.range.last + 1
            if (body >= end || decl.groupValues[4] != spec.type || end - start > 2048) return null
            val expression = code.substring(body, end)
            if (forbidden.containsMatchIn(expression)) return null
            return FileRepair(code.take(start), code.substring(start, end), code.substring(end),
                decl.groupValues.drop(2), expression)
        }
    }
}
