package com.uroboros.memory.dream

import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * Граница мозг/строка у спрошенных пар: [FactAgingStep] не ссылается на тип
 * строки [FactPairRow] — ни импортом, ни конструктором, ни именем в коде.
 * Комментарии и строки сняты, как у прибора (tools/audit, канал C): ссылка
 * в KDoc — не ссылка кода.
 */
class FactPairTest {

    @Test
    fun `мозг не ссылается на тип строки пары`() {
        val code = brainCode("FactAgingStep.kt")
        assertFalse("в FactAgingStep.kt код ссылается на FactPairRow", code.contains("FactPairRow"))
    }

    private fun brainCode(name: String): String {
        val candidates = listOf(
            "src/main/java/com/uroboros/memory/dream/$name",
            "app/src/main/java/com/uroboros/memory/dream/$name",
        )
        val source = candidates.map { java.io.File(it) }.firstOrNull { it.isFile }
            ?.readText(Charsets.UTF_8)
            ?: error("не найден исходник $name — запуск из app/ или из корня репозитория")
        return withoutCommentsAndStrings(source)
    }

    /** Срезка комментариев и строк, как у прибора (канал C); остаётся только код. */
    private fun withoutCommentsAndStrings(source: String): String = buildString {
        var i = 0
        var inString = false
        while (i < source.length) {
            val c = source[i]
            val next = source.getOrNull(i + 1)
            when {
                inString -> when {
                    c == '\\' && next != null -> { append("  "); i += 2 }
                    c == '"' -> { append(' '); inString = false; i++ }
                    else -> { append(' '); i++ }
                }
                c == '"' -> { inString = true; append(' '); i++ }
                c == '\'' -> {
                    val length = (if (next == '\\') 4 else 3).coerceAtMost(source.length - i)
                    append(" ".repeat(length)); i += length
                }
                c == '/' && next == '/' -> while (i < source.length && source[i] != '\n') { append(' '); i++ }
                c == '/' && next == '*' -> {
                    append(' '); i += 2
                    while (i < source.length && !(source[i] == '*' && source.getOrNull(i + 1) == '/')) { append(' '); i++ }
                    i += 2
                }
                else -> { append(c); i++ }
            }
        }
    }
}
