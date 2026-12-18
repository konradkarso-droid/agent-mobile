package com.uroboros.will.tasks

import com.uroboros.will.forge.ForgeRun

/**
 * Фиксированные входы для редких веток настоящего ForgeRun. Не компилирует
 * в Termux, не обращается к модели или сенсору, ничего не пишет на диск.
 * Проверяет логику/наблюдение, не доказывает достижимость входов в среде.
 * Вызовы ниже — счётчики подставных функций, не измерение работы устройства.
 */
internal object ForgeDiagnostic {
    enum class Scenario(val title: String) {
        LIMIT("Исчерпание попыток"),
        ANOMALY("Аномалия первого вызова"),
        ANOMALY_AFTER_REPAIR("Аномалия после ремонта"),
        COOLING_FIRST("Остывание до первой компиляции"),
        COOLING_SECOND("Остывание перед второй компиляцией"),
        COMPILER("Отказ инструмента"),
        REPAIR_DISABLED("Ремонт выключен"),
        REPAIR_STOPPED("Ремонт отклонён"),
        SIZE_INITIAL("Слишком большой исходник"),
        SIZE_REPAIR("Слишком большой кандидат"),
    }

    data class Calls(val compiles: Int = 0, val repairs: Int = 0)

    internal const val ORIGINAL = "fun answer(): Int = missing"
    internal const val REVISED = "fun answer(): Int = otherMissing"
    private const val FIXED = "fun answer(): Int = 42"
    private const val SAMPLE = "will/forge/Sample.kt"
    internal const val FIRST_LOG = "Sample.kt:1:21: error: unresolved reference 'missing'."
    internal const val SECOND_LOG = "Sample.kt:1:21: error: unresolved reference 'otherMissing'."
    internal const val ANOMALY_LOG = "error: no source files"

    suspend fun run(
        scenario: Scenario,
        pauseForDisplay: suspend () -> Unit,
        onReport: (ForgeRun.ForgeReport) -> Unit,
        onThermal: (ForgeTask.Thermal) -> Unit,
        onCalls: (Calls) -> Unit,
    ): ForgeRun.ForgeReport {
        var calls = Calls()
        val editor: (suspend (String) -> String?)? =
            if (scenario == Scenario.REPAIR_DISABLED) null else { _ ->
                calls = calls.copy(repairs = calls.repairs + 1)
                onCalls(calls)
                when (scenario) {
                    Scenario.LIMIT -> REVISED
                    Scenario.REPAIR_STOPPED -> "Не могу исправить"
                    Scenario.SIZE_REPAIR -> FIXED + " // " + "x".repeat(ForgeRun.MAX_DRAFT_BYTES)
                    else -> FIXED
                }
            }

        return ForgeRun.run(
            "- [x] id:sample depends:design\n- [x] id:design",
            "{\"$SAMPLE\":\"L1\"}",
            listOf(SAMPLE),
            if (scenario == Scenario.SIZE_INITIAL) "я".repeat(ForgeRun.MAX_DRAFT_BYTES / 2 + 1) else ORIGINAL,
            compile = { draft ->
                calls = calls.copy(compiles = calls.compiles + 1)
                onCalls(calls)
                // RUNNING уже опубликован самим ForgeRun; даём экрану показать его.
                pauseForDisplay()
                when {
                    scenario == Scenario.COMPILER -> throw ForgeRun.CompilerRefusal("подставной отказ среды")
                    scenario == Scenario.ANOMALY ||
                        (scenario == Scenario.ANOMALY_AFTER_REPAIR && draft == FIXED) -> ANOMALY_LOG
                    draft == ORIGINAL -> FIRST_LOG
                    draft == REVISED -> SECOND_LOG
                    draft == FIXED -> null
                    else -> error("неожиданный черновик диагностической пробы")
                }
            },
            beforeCompile = {
                val blocked = scenario == Scenario.COOLING_FIRST ||
                    (scenario == Scenario.COOLING_SECOND && calls.compiles == 1)
                // Подставное ожидание, не проверка/изменение реальной SafetyZone.
                if (blocked) {
                    onThermal(ForgeTask.Thermal.WAITING)
                    pauseForDisplay()
                }
                onThermal(if (blocked) ForgeTask.Thermal.REFUSED else ForgeTask.Thermal.ALLOWED)
                !blocked
            },
            repair = editor,
            onReport = onReport,
        )
    }
}
