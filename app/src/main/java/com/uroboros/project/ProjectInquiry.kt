package com.uroboros.project

import com.uroboros.will.forge.ProbePlan

/**
 * Один вопрос и одна редакция переданных исходников. Снимок живёт только до ответа.
 * Нет доступа к графу самого агента, последнему документу или запуску кода.
 */
internal class ProjectInquiry private constructor(
    val header: String, private val symbols: List<String>, private val files: Map<String, String>,
) {
    val isPython get() = files.keys.singleOrNull()?.endsWith(".py") == true

    fun probe(): ProbePlan? {
        val body = files.values.singleOrNull() ?: return null
        return ProbePlan.automatic(header, body)?.takeIf { it.source.startsWith("def") == isPython }
    }

    companion object {
        // Явная отправка через поле приложения. У Telegram свой допуск по заголовку.
        fun pasted(text: String): ProjectInquiry? {
            val raw = text.trim()
            if ("```" in raw && (!raw.startsWith("```") || !raw.endsWith("```"))) return null
            val code = ProbePlan.answer("", raw)?.source ?: return null
            val name = if (code.startsWith("def")) "Message.py" else "Message.kt"
            return ProjectInquiry("Функция из сообщения", emptyList(), mapOf(name to code))
        }

        // Только сформированный отчёт. Отказ разбора остаётся видимым.
        fun lead(report: String): String? = when {
            !report.startsWith("Kotlin · снимок ") && !report.startsWith("Python · снимок ") -> null
            "Разбор неполный." in report -> "Разобрал часть кода. Некоторые связи могли потеряться. Код не запускал."
            "Выбор неоднозначен." in report -> "Нашёл несколько объявлений. Выбор неоднозначен. Код не запускал."
            "в просмотренном коде не найдено." in report -> "В просмотренных файлах нашёл не всё. Код не запускал."
            else -> "Разобрал видимые связи ${report.substringBefore(' ')}. Код не запускал."
        }

        const val MAX_BYTES = 64 * 1024
        private val kotlin = Regex("""(?m)^[ \t]*(?:(?:private|public|internal|open|data|suspend|inline)[ \t]+){0,6}(?:package|import|class|object|fun|interface)\s+""")
        private val identifier = Regex("""[\p{L}_][\p{L}\d_]*(?:\.[\p{L}_][\p{L}\d_]*)*""")
        private val plainName = Regex("""[\p{L}\d_-]{1,80}\.(?:kt|py|txt)""", RegexOption.IGNORE_CASE)
        private val subject = Regex("""(?i)функци|метод|класс|(?:^|\s)код(?:а|е)?(?![\p{L}\d_])|kotlin|котлин|проект|скрипт|python|питон|исходник|\b(?:code|script|function|method)\b""")
        private val inspect = Regex("""(?i)разбер[иеё]|проанализир|покаж|исследу|как устроен|что дела|какие|разбор|посмотри|проверь|объясни|\b(?:review|inspect|analyze|analyse|explain|show|what does)\b""")
        private val edit = Regex("""(?<![\p{L}\d_])(?:не|исправь|создай|запусти|запускай|скомпилируй|собери|измени|переделай|перепиши|добавь|удали|поменяй|реализуй|not|never)(?![\p{L}\d_])""")

        private val actionVerb = Regex("""\b(?:run|execute|compile|rewrite|fix|edit|delete)\b""")
        private val symbolQuestion = Regex("""(?:вызывает|вызывают|вызывается|используется|делает|функци[яию]|метод|calls|who uses|where is)\s+`?([a-z_]\w{0,79}(?:\.[a-z_]\w{0,79}){0,3})(?![\p{L}\d_.])""", RegexOption.IGNORE_CASE)

        // Имена ищем в вопросе. Код, комментарии и строки не задают действий.
        fun targets(header: String): List<String>? {
            if (header.length !in 1..512 || '\n' in header || "://" in header) return null
            // Границы кириллицы задаём явно, регистр исходных имён сохраняем.
            val words = header.lowercase()
            if (edit.containsMatchIn(words)) return null
            val simple = symbolQuestion.find(header.trimEnd('.'))?.groups?.get(1)
            // Название функции run в вопросе о вызовах не означает просьбу о запуске.
            val action = simple?.let { header.removeRange(it.range) } ?: header
            if (actionVerb.containsMatchIn(action.lowercase())) return null
            val explicit = ProjectGraph.question(header.trimEnd('.'))?.filter { it in header && !it.endsWith(".py", true) }.orEmpty()
            if (explicit.isNotEmpty()) return explicit
            if (simple != null && simple.value.lowercase() !in setOf("python", "kotlin", "code", "script"))
                return listOf(simple.value)
            if (!subject.containsMatchIn(words) || !inspect.containsMatchIn(words)) return null
            return emptyList()
        }

        fun sourceExtension(name: String?) = name?.substringAfterLast('.', "")?.lowercase()
            ?.takeIf { it == "kt" || it == "py" }

        // Для текста без метки нужны признаки языка. Одного import недостаточно для Python.
        private val python = Regex("""(?m)^[ \t]*(?:(?:async[ \t]+)?def[ \t]+[\p{L}_][\p{L}\d_]*[ \t]*\(|class[ \t]+[\p{L}_][\p{L}\d_]*(?:\([^\n)]*\))?[ \t]*:|from[ \t]+[.\w]+[ \t]+import[ \t]+|if[ \t]+__name__[ \t]*==|print[ \t]*\()""")
        private val pythonHint = Regex("""(?i)\b(?:python3?|питон[ае]?|py)\b""")
        private val kotlinFunction = Regex("""(?m)^[ \t]*(?:(?:private|public|internal|open|suspend|inline)[ \t]+){0,6}fun[ \t]+""")
        private fun detect(source: String, header: String): String? {
            val part = source.take(MAX_BYTES).removePrefix("\uFEFF")
            return when {
                kotlinFunction.containsMatchIn(part) -> "kt"
                python.containsMatchIn(part) -> "py"
                pythonHint.containsMatchIn(header) && ("import " in part || '(' in part || '=' in part) -> "py"
                kotlin.containsMatchIn(part) -> "kt"
                else -> null
            }
        }

        fun inline(text: String): ProjectInquiry? {
            val end = text.indexOf('\n')
            if (end !in 1..512) return null
            val header = text.substring(0, end).trimEnd()
            val names = targets(header) ?: return null
            val raw = text.substring(end + 1).trimEnd().trimStart('\r', '\n')
            val fenced = raw.startsWith("```")
            val source = if (fenced) {
                if (!raw.endsWith("```") || '\n' !in raw) return null
                raw.substringAfter('\n').removeSuffix("```")
            } else raw
            val ext = when (if (fenced) raw.substringBefore('\n').trim().lowercase() else "") {
                "", "```" -> detect(source, header) ?: return null
                "```kt", "```kotlin" -> "kt"
                "```py", "```python", "```python3" -> "py"
                else -> return null
            }
            return ProjectInquiry(header, names, mapOf("Message.$ext" to source))
        }

        fun attachment(header: String, name: String, text: String): ProjectInquiry? {
            val names = targets(header) ?: return null
            val ext = sourceExtension(name) ?: run {
                if (!name.endsWith(".txt", true)) return null
                detect(text, header) ?: return null
            }
            val stem = name.takeIf(plainName::matches)?.substringBeforeLast('.') ?: "Source"
            return ProjectInquiry(header, names, mapOf("$stem.$ext" to text))
        }

        // Область видимости ограничена уже прочитанными файлами одного коммита.
        fun repository(question: String, files: Map<String, String>): ProjectInquiry {
            require(files.size in 1..4)
            return ProjectInquiry(question, targets(question).orEmpty(), files.toMap())
        }

        private val pathChars = Regex("""[\p{L}\d_./-]{1,140}""")
        fun path(value: String) = value.takeIf(pathChars::matches) ?: "путь скрыт"
        private fun label(name: String) = name.takeIf { it.length <= 96 && identifier.matches(it) } ?: "…"
    }

    /** Проверяем право и перед чтением, и после разбора. null означает отзыв. */
    fun answer(allowed: () -> Boolean): String? {
        if (!allowed()) return null
        if (files.values.any { it.length > MAX_BYTES || it.toByteArray().size > MAX_BYTES || '\u0000' in it })
            return "Для разбора нужен текст Kotlin или Python до 64 КиБ. Код не запускал.".takeIf { allowed() }
        if (isPython) {
            val (name, source) = files.entries.single()
            return PythonSource.report(path(name), source, symbols, allowed)?.takeIf { allowed() }
        }
        val graph = LocalProject("inquiry", allowed)
        return try {
            graph.index { files.map { (name, code) -> LocalProject.Source(name) { code.byteInputStream() } } }
            graph.report(this).takeIf { allowed() }
        } catch (_: LinkageError) {
            "Разбор Kotlin на этом устройстве недоступен.".takeIf { allowed() }
        } catch (_: Exception) {
            "Не удалось выделить функции Kotlin в просмотренном коде. Код не запускал.".takeIf { allowed() }
        } finally {
            graph.revoke()
        }
    }

    internal fun render(graph: ProjectGraph): String = buildString {
        appendLine("Kotlin · снимок ${graph.revision.take(12)}")
        graph.files.forEach { appendLine("• ${path(it.path)} · функций ${it.functions.size}") }
        if (graph.files.any { it.errors.isNotEmpty() || it.functions.any { n -> n.partial } })
            appendLine("Разбор неполный. Часть связей могла потеряться.")
        if (symbols.isEmpty()) {
            appendLine("Примеры объявлений")
            graph.files.forEach { source ->
                source.functions.take(8 / graph.files.size).forEach {
                    appendLine("• ${label(it.symbol)} · ${path(source.path)}:${it.line}")
                }
            }
        }
        val found = symbols.map { symbol ->
            val rows = graph.find(symbol)
            val one = rows.singleOrNull()
            if (one == null) {
                appendLine(if (rows.isEmpty()) "${label(symbol)} в просмотренном коде не найдено."
                    else "${label(symbol)} · несколько объявлений " + rows.take(4).joinToString { "${path(it.file.path)}:${it.node.line}" } + ". Выбор неоднозначен.")
            } else {
                val n = one.node
                appendLine("Объявление · ${label(n.symbol)}, ${path(one.file.path)}:${n.line}")
                val calls = n.calls.take(5).joinToString { "${label(it.name)} (стр. ${it.line})" }
                if (calls.isNotEmpty()) appendLine("Внутри видны вызовы · $calls")
                val impact = graph.impact(one, depth = 1, limit = 5)
                val origins = impact.steps.take(3).joinToString { "${label(it.origin.node.symbol)} (${path(it.origin.file.path)}:${it.site.line})" }
                appendLine(if (origins.isEmpty()) "Внешних вызовов здесь не установлено." else "Возможные вызывающие функции · $origins")
                if (impact.steps.size > 3 || impact.limited || impact.uncertain > 0) appendLine("Показаны только однозначные кандидаты в пределах обзора.")
            }
            one
        }
        if (found.size == 2 && found.all { it != null }) {
            val same = graph.compare(found[0]!!, found[1]!!)
            fun match(value: Boolean?) = when (value) { true -> "совпадают"; false -> "различаются"; null -> "неизвестны" }
            appendLine("Формы тел ${match(same.sameShape)}, явные типы ${match(same.sameContract)}. Равенство поведения не проверено.")
        }
        append("Обзор ограничен перечисленными файлами. Связи по именам предположительны. Код не запускал.")
    }
}
