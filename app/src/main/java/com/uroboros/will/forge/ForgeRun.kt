package com.uroboros.will.forge

/** Чистый suspend-конвейер: граф и ворота раньше затрат; ремонт ограничен здесь, не в шве. */
object ForgeRun {
    data class ForgeReport(
        val refused: List<String>,
        val plan: List<String>,
        val compiled: Boolean,
        val attempts: Int,
        val errors: List<ForgeRepair.ForgeError>,
        val draft: String,
        val stop: Stop? = null,
    )

    enum class Stop { GATES, COOLING, COMPILER, NO_DIAGNOSTICS, REPAIR_DISABLED, REPAIR_STOPPED, LIMIT }

    /** Отказ среды, не ошибка исходника. Не превращать в промпт ремонта. */
    class CompilerRefusal(message: String) : Exception(message)

    suspend fun run(
        designMd: String,
        auditMapJson: String,
        newFiles: List<String>,
        initialDraft: String,
        compile: suspend (String) -> String?,
        beforeCompile: suspend () -> Boolean = { true },
        repair: (suspend (String) -> String?)? = null,
        onReport: (ForgeReport) -> Unit = {},
    ): ForgeReport {
        val plan = ChecklistGraph.design(ChecklistGraph.parse(designMd))
        val refused = (if (plan == null) listOf("цикл в зависимостях") else emptyList()) +
            ForgeGates.gates(designMd, auditMapJson, newFiles)
        var report = ForgeReport(refused, plan.orEmpty(), false, 0, emptyList(), initialDraft)
        fun finish(stop: Stop? = null, reason: String? = null): ForgeReport {
            report = report.copy(stop = stop, refused = report.refused + listOfNotNull(reason))
            onReport(report)
            return report
        }
        if (refused.isNotEmpty()) return finish(Stop.GATES)
        onReport(report)

        while (report.attempts < ForgeRepair.MAX_ATTEMPTS) {
            if (!beforeCompile()) return finish(Stop.COOLING, "компиляция остановлена тепловым гейтом")
            report = report.copy(attempts = report.attempts + 1)
            onReport(report)
            val log = try {
                compile(report.draft)
            } catch (refusal: CompilerRefusal) {
                return finish(Stop.COMPILER, refusal.message ?: "компилятор отказал")
            }
            report = report.copy(compiled = log == null, errors = log?.let(ForgeRepair::parseErrors).orEmpty())
            onReport(report)
            if (log == null) return finish()
            if (repair == null) return finish(Stop.REPAIR_DISABLED, "ремонт выключен")
            val prompt = ForgeRepair.repairPrompt(report.errors, report.draft, report.attempts)
                ?: return finish(Stop.NO_DIAGNOSTICS, "нет распознанных ошибок kotlinc для ремонта")
            if (report.attempts >= ForgeRepair.MAX_ATTEMPTS)
                return finish(Stop.LIMIT, "исчерпан потолок попыток")
            val revised = repair(prompt)
            if (revised.isNullOrBlank()) return finish(Stop.REPAIR_STOPPED, "ремонт не вернул исправленный черновик")
            report = report.copy(draft = revised)
        }
        return finish(Stop.LIMIT, "исчерпан потолок попыток")
    }
}
