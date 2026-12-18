package com.uroboros.will.forge

import com.uroboros.will.CompileResult
import com.uroboros.will.TermuxKotlinCompiler

/**
 * Шов к настоящему kotlinc. Ожидание остывания и редактор подаёт задача;
 * ни блокирующего ожидания корутин, ни своего контура энергии здесь нет.
 * Внешний цикл вызывает один шаг; CI и push выполняются вне приложения.
 */
class ForgeWiring internal constructor(
    private val compile: suspend (String) -> CompileResult,
    private val cooled: suspend () -> Boolean,
    private val repair: suspend (String) -> String?,
) {
    constructor(compiler: TermuxKotlinCompiler, cooled: suspend () -> Boolean, repair: suspend (String) -> String?) :
        this(compiler::compile, cooled, repair)

    /** Первый шаг компилирует черновик; следующий сначала целенаправленно ремонтирует его. */
    internal suspend fun operate(progress: ForgeRun.Progress): ForgeRun.Progress {
        var ready = progress
        if (ready.next == ForgeRun.Next.REPAIR) {
            if (!cooled()) return ForgeRun.refuse(ready, "ремонт остановлен тепловым гейтом")
            ready = ForgeRun.repaired(ready, repair(checkNotNull(ready.prompt)))
        }
        if (ready.next != ForgeRun.Next.COMPILE) return ready
        if (!cooled()) return ForgeRun.refuse(ready, "компиляция остановлена тепловым гейтом")
        return when (val result = compile(ready.report.draft)) {
            is CompileResult.Success -> ForgeRun.compiled(ready, null)
            // Termux уже отделил шум; не переформулируем диагностику для модели.
            is CompileResult.CompileFailure -> ForgeRun.compiled(ready, result.stderr)
            is CompileResult.Unavailable -> ForgeRun.refuse(ready, "компилятор недоступен: ${result.reason}", compileCalled = true)
            is CompileResult.Denied -> ForgeRun.refuse(ready, "компиляция запрещена: ${result.reason}", compileCalled = true)
        }
    }

    companion object {
        /** Прибор для экрана: зелёный kotlinc не означает зелёный CI или сохранность смысла программы. */
        fun describe(report: ForgeRun.ForgeReport): String = buildString {
            appendLine("Кузница")
            appendLine("План: ${report.plan.joinToString(" → ").ifEmpty { "не получен" }}")
            appendLine("Компиляция: ${if (report.compiled) "успех" else "нет подтверждённого успеха"}")
            appendLine("Попыток компиляции: ${report.attempts}/${ForgeRepair.MAX_ATTEMPTS}")
            if (report.refused.isNotEmpty()) {
                appendLine("Причины остановки:")
                report.refused.forEach { appendLine("• $it") }
            }
            if (report.errors.isNotEmpty()) {
                appendLine("Ошибки kotlinc:")
                report.errors.forEach { appendLine("${it.file}:${it.line}: ${it.message}") }
            }
            appendLine("Черновик: ${if (report.draft.isNotBlank()) 1 else 0}")
            append("CI и проверка поведения программы — отдельно.")
        }
    }
}
