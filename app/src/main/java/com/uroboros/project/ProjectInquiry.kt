package com.uroboros.project

/**
 * Один вопрос и одна редакция переданных исходников. Снимок живёт только до ответа.
 * Нет доступа к графу самого агента, последнему документу или запуску кода.
 */
internal class ProjectInquiry private constructor(
    val header: String, private val symbols: List<String>, private val files: Map<String, String>,
) {
    companion object {
        // Только сформированный отчёт. Отказ разбора остаётся видимым.
        fun lead(report: String): String? = when {
            !report.startsWith("Kotlin · снимок ") -> null
            "Разбор неполный." in report -> "Разобрал часть кода. Некоторые связи могли потеряться. Код не запускал."
            "Выбор неоднозначен." in report -> "Нашёл несколько объявлений. Выбор неоднозначен. Код не запускал."
            "в просмотренном коде не найдено." in report -> "В просмотренных файлах нашёл не всё. Код не запускал."
            else -> "Разобрал видимые связи Kotlin. Код не запускал."
        }

        const val MAX_BYTES = 64 * 1024
        private val kotlin = Regex("""(?m)^[ \t]*(?:(?:private|public|internal|open|data|suspend|inline)[ \t]+){0,6}(?:package|import|class|object|fun|interface)\s+""")
        private val identifier = Regex("""[\p{L}_][\p{L}\d_]*(?:\.[\p{L}_][\p{L}\d_]*)*""")
        private val plainName = Regex("""[\p{L}\d_-]{1,80}\.(?:kt|txt)""", RegexOption.IGNORE_CASE)
        private val subject = Regex("""(?i)функци|метод|класс|(?:^|\s)код(?:а|е)?(?![\p{L}\d_])|kotlin|котлин|проект""")
        private val inspect = Regex("""(?i)разбер[иеё]|проанализир|покаж|исследу|как устроен|что дела|какие""")
        private val edit = Regex("""(?<![\p{L}\d_])(?:не|исправь|создай|запусти|запускай|скомпилируй|собери|измени|переделай|перепиши|добавь|удали|поменяй|реализуй)(?![\p{L}\d_])""")

        // Имена ищем в вопросе. Код, комментарии и строки не задают действий.
        fun targets(header: String): List<String>? {
            if (header.length !in 1..512 || '\n' in header || "://" in header) return null
            // Границы кириллицы задаём явно, регистр исходных имён сохраняем.
            val words = header.lowercase()
            if (edit.containsMatchIn(words)) return null
            val explicit = ProjectGraph.question(header.trimEnd('.'))?.filter { it in header }.orEmpty()
            if (explicit.isNotEmpty()) return explicit
            val simple = Regex("""(?:вызывает|вызывают|вызывается|используется|делает|функци[яию]|метод)\s+`?([a-z_]\w{0,79})(?![\p{L}\d_.])""", RegexOption.IGNORE_CASE)
                .find(header)?.groupValues?.get(1)
            if (simple != null) return listOf(simple)
            if (!subject.containsMatchIn(words) || !inspect.containsMatchIn(words)) return null
            return emptyList()
        }

        fun inline(text: String): ProjectInquiry? {
            val end = text.indexOf('\n')
            if (end !in 1..512) return null
            val header = text.substring(0, end).trimEnd()
            val names = targets(header) ?: return null
            val raw = text.substring(end + 1).trimEnd()
            val source = if (raw.startsWith("```")) {
                if (raw.substringBefore('\n').trim().lowercase() !in setOf("```", "```kt", "```kotlin") ||
                    !raw.endsWith("```")) return null
                raw.substringAfter('\n', "").removeSuffix("```")
            } else raw
            if (!kotlin.containsMatchIn(source)) return null
            return ProjectInquiry(header, names, mapOf("Message.kt" to source))
        }

        fun attachment(header: String, name: String, text: String): ProjectInquiry? {
            val names = targets(header) ?: return null
            val kt = name.endsWith(".kt", true)
            if (!kt && !(name.endsWith(".txt", true) && kotlin.containsMatchIn(text))) return null
            val stem = name.takeIf(plainName::matches)?.substringBeforeLast('.') ?: "Source"
            return ProjectInquiry(header, names, mapOf("$stem.kt" to text))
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
            return "Для разбора нужен файл Kotlin до 64 КиБ. Код не запускал."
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
