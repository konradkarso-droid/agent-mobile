package com.uroboros.project

/** Обзор одного файла без интерпретатора. Сохраняем только имена и номера строк.
 * Отступ даёт область объявления, но не определяет тип объекта или цель вызова. */
internal object PythonSource {
    // Объявленные пределы на один вопрос, поверх ограничения на размер снимка.
    private const val NAMES = 256
    private const val SITES = 1024
    private const val DEPTH = 16
    private const val WIDTH = 192
    private val declaration = Regex("""^(?:(?:async\s+)?def|class)\s+([\p{L}_][\p{L}\p{M}\d_]*)\s*[(\[: ]""")
    private val call = Regex("""(?<![\p{L}\p{M}\d_])([\p{L}_][\p{L}\p{M}\d_]*)\s*\(""")
    private val keywords = setOf("if", "elif", "else", "for", "while", "return", "yield", "await",
        "and", "or", "not", "with", "except", "in", "is", "assert", "raise", "from", "import", "as", "del")
    private data class Scope(val name: String, val line: Int, val indent: Int, val isClass: Boolean)
    private data class Site(val name: String, val line: Int, val owner: Scope?)

    /** Маскируем литералы до поиска имён. Многострочные строки могут содержать
     * целую постороннюю программу. Содержимое f-строк тоже пропускается. */
    private class Mask {
        var quote = ""
        var partial = false
        fun line(raw: String): String {
            val out = StringBuilder()
            var i = 0
            while (i < raw.length) {
                val c = raw[i]
                when {
                    quote.isNotEmpty() -> when {
                        raw.startsWith(quote, i) -> { i += quote.length; quote = ""; out.append('~') }
                        c == '\\' -> i += 2
                        else -> i++
                    }
                    c == '#' -> break
                    c == '\'' || c == '"' -> {
                        if (i > 0 && raw[i - 1] in "fFrR") partial = true
                        quote = if (raw.startsWith(c.toString().repeat(3), i)) c.toString().repeat(3) else c.toString()
                        out.append('~')
                        i += quote.length
                    }
                    else -> { out.append(c); i++ }
                }
            }
            if (quote.length == 1 && i == raw.length) partial = true
            return out.toString()
        }
    }

    fun report(path: String, source: String, symbols: List<String>, allowed: () -> Boolean): String? {
        val scopes = mutableListOf<Scope>()
        val declarations = mutableListOf<Scope>()
        val sites = mutableListOf<Site>()
        val mask = Mask()
        var depth = 0
        var partial = false
        for ((index, raw) in source.removePrefix("\uFEFF").lineSequence().withIndex()) {
            if (index % 64 == 0 && !allowed()) return null
            val continued = mask.quote.isNotEmpty()
            val clean = mask.line(raw)
            val text = clean.trimStart()
            if (text.isEmpty()) continue
            val number = index + 1
            var declarationEnd = -1
            if (depth == 0 && !continued) {
                var indent = 0
                for (i in 0 until clean.length - text.length)
                    indent += if (clean[i] == '\t') 8 - indent % 8 else 1
                while (scopes.isNotEmpty() && scopes.last().indent >= indent) scopes.removeAt(scopes.lastIndex)
                val match = declaration.find(text)
                if (match != null) {
                    declarationEnd = match.groups[1]!!.range.last
                    val name = listOfNotNull(scopes.lastOrNull()?.name, match.groupValues[1]).joinToString(".")
                    if (declarations.size >= NAMES || scopes.size >= DEPTH || name.length > WIDTH) {
                        partial = true
                        break
                    }
                    val entry = Scope(name, number, indent, text.startsWith("class"))
                    declarations.add(entry)
                    scopes.add(entry)
                }
            }
            for (hit in call.findAll(text)) {
                val name = hit.groupValues[1]
                if (name in keywords || hit.range.first <= declarationEnd) continue
                if (name.length > WIDTH) { partial = true; continue }
                if (sites.size >= SITES) { partial = true; break }
                sites.add(Site(name, number, scopes.lastOrNull()))
            }
            for (c in text) when (c) {
                '(', '[', '{' -> depth++
                ')', ']', '}' -> if (depth == 0) partial = true else depth--
            }
            if (text.endsWith('\\')) partial = true
        }
        if (!allowed()) return null
        if (depth != 0 || mask.quote.isNotEmpty() || mask.partial) partial = true
        fun calls(owner: Scope?) = sites.asSequence().filter { it.owner == owner }.take(5)
            .joinToString { "${it.name} (стр. ${it.line})" }
        return buildString {
            appendLine("Python · снимок $path · объявлений ${declarations.size}")
            if (partial) appendLine("Разбор неполный. Часть связей могла потеряться.")
            if (symbols.isEmpty()) {
                for (item in declarations.take(8)) {
                    val kind = if (item.isClass) "класс" else "функция"
                    appendLine("• $kind ${item.name} · $path:${item.line}")
                    val inside = calls(item)
                    if (inside.isNotEmpty()) appendLine("  Вызовы · $inside")
                }
                if (declarations.size > 8) appendLine("Показаны первые восемь объявлений.")
                val main = calls(null)
                if (main.isNotEmpty()) appendLine("На уровне модуля · $main")
                if (declarations.isEmpty() && main.isEmpty()) appendLine("Объявлений и прямых вызовов в просмотренном коде не найдено.")
            }
            for (symbol in symbols.take(2)) {
                val matches = declarations.filter { it.name == symbol || it.name.endsWith(".$symbol") }
                val item = matches.singleOrNull()
                if (item == null) {
                    if (matches.isEmpty()) appendLine("${symbol.take(WIDTH)} в просмотренном коде не найдено.")
                    else appendLine("Выбор неоднозначен. " + matches.take(4).joinToString { "${it.name} ($path:${it.line})" })
                    continue
                }
                appendLine("Объявление · ${item.name}, $path:${item.line}")
                val inside = calls(item)
                if (inside.isNotEmpty()) appendLine("Внутри видны вызовы · $inside")
                val origins = sites.asSequence().filter { it.name == item.name.substringAfterLast('.') }.take(4)
                    .joinToString { "${it.owner?.name ?: "модуль"} ($path:${it.line})" }
                appendLine(if (origins.isEmpty()) "Вызовов по имени здесь не видно." else "Возможные места вызова · $origins")
            }
            append("Показаны примеры связей по имени в одном файле. Типы и динамические вызовы не проверял. Код не запускал.")
        }
    }
}
