package com.uroboros.will.forge

import com.uroboros.util.PromptBudget
import com.uroboros.will.CompileResult
import com.uroboros.will.TermuxKotlinCompiler

/**
 * Шов к настоящему kotlinc и модели; охлаждение и бюджет остаются снаружи L1.
 * Не пушит/не гоняет CI, не запускает код и не проверяет его смысл на устройстве.
 * Отсутствие Termux, запрет и сбой среды — громкий CompilerRefusal, не null.
 * В TermuxKotlinCompiler исходник и jar создаются в ~/uroboros_tote, НЕ в /tmp
 * (на устройстве /tmp недоступен для записи). Внутренние tmp JVM этим швом не управляются.
 * Фактическую запись файлов проверяет живой прогон L2 на устройстве по чек-листу;
 * JVM-тест намеренно не проверяет файловую систему чужого процесса Termux.
 * Termux ограничивает вывод; ForgeRun ограничивает черновик, не гарантируя
 * отсутствие OOM в чужом процессе. Ремонт best-effort, неизвестный формат
 * диагностики завершает прогон без ложного зелёного света.
 */
class ForgeWiring internal constructor(
    private val compile: suspend (String) -> CompileResult,
    private val infer: suspend (String, String) -> String?,
) {
    constructor(compiler: TermuxKotlinCompiler, infer: suspend (String, String) -> String?) :
        this(compiler::compile, infer)

    suspend fun run(
        designMd: String,
        auditMapJson: String,
        newFiles: List<String>,
        initialDraft: String,
        material: String,
        cooled: suspend () -> Boolean,
        onReport: (ForgeRun.ForgeReport) -> Unit = {},
    ): ForgeRun.ForgeReport = ForgeRun.run(
        designMd, auditMapJson, newFiles, initialDraft,
        compile = { draft ->
            when (val result = compile(draft)) {
                is CompileResult.Success -> null
                // Termux уже отделил шум; не переформулируем диагностику.
                is CompileResult.CompileFailure -> result.stderr
                is CompileResult.Unavailable -> throw ForgeRun.CompilerRefusal("компилятор недоступен: ${result.reason}")
                is CompileResult.Denied -> throw ForgeRun.CompilerRefusal("компиляция запрещена: ${result.reason}")
            }
        },
        beforeCompile = cooled,
        repair = { prompt ->
            if (!cooled() || !PromptBudget.fits(prompt) || !PromptBudget.fits(material)) null
            else infer(prompt, material)
        },
        onReport = onReport,
    )
}
