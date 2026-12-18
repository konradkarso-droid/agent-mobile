package com.uroboros.will.forge

/** Чистый конвейер: граф и ворота раньше затрат; компилятор и редактор подаются снаружи. */
object ForgeRun {
    data class ForgeReport(
        val refused: List<String>,
        val plan: List<String>,
        val compiled: Boolean,
        val attempts: Int,
        val errors: List<ForgeRepair.ForgeError>,
        val draft: String,
    )

    /** Один текущий черновик. Эти же переходы использует suspend-адаптер без второго цикла ремонта. */
    internal enum class Next { COMPILE, REPAIR, STOP }
    internal data class Progress(val report: ForgeReport, val next: Next, val prompt: String? = null)

    internal fun prepare(designMd: String, auditMapJson: String, newFiles: List<String>, initialDraft: String): Progress {
        val plan = ChecklistGraph.design(ChecklistGraph.parse(designMd))
        val refused = (if (plan == null) listOf("цикл в зависимостях") else emptyList()) +
            ForgeGates.gates(designMd, auditMapJson, newFiles)
        return Progress(ForgeReport(refused, plan.orEmpty(), false, 0, emptyList(), initialDraft),
            if (refused.isEmpty()) Next.COMPILE else Next.STOP)
    }

    internal fun refuse(progress: Progress, reason: String, compileCalled: Boolean = false): Progress =
        Progress(progress.report.copy(
            refused = progress.report.refused + reason,
            attempts = progress.report.attempts + if (compileCalled) 1 else 0,
            compiled = false,
        ), Next.STOP)

    /** Считаем вызовы compile, не ожидание остывания и не вызовы редактора. */
    internal fun compiled(progress: Progress, log: String?): Progress {
        check(progress.next == Next.COMPILE)
        val report = progress.report.copy(attempts = progress.report.attempts + 1,
            compiled = log == null, errors = log?.let(ForgeRepair::parseErrors).orEmpty())
        if (log == null) return Progress(report, Next.STOP)
        val prompt = ForgeRepair.repairPrompt(report.errors, report.draft, report.attempts)
        if (prompt == null) return refuse(Progress(report, Next.STOP), "нет распознанных ошибок kotlinc для ремонта")
        if (report.attempts >= ForgeRepair.MAX_ATTEMPTS) return Progress(report, Next.STOP)
        return Progress(report, Next.REPAIR, prompt)
    }

    internal fun repaired(progress: Progress, draft: String?): Progress {
        check(progress.next == Next.REPAIR)
        return if (draft.isNullOrBlank()) refuse(progress, "ремонт не вернул исправленный черновик")
        else Progress(progress.report.copy(draft = draft), Next.COMPILE)
    }

    /** Без редактора можно проверить первый черновик, но нельзя изображать ремонт повторной компиляцией. */
    fun run(
        designMd: String,
        auditMapJson: String,
        newFiles: List<String>,
        initialDraft: String,
        compile: (String) -> String?,
        beforeCompile: () -> Boolean = { true },
    ): ForgeReport = run(designMd, auditMapJson, newFiles, initialDraft, compile, beforeCompile) { null }

    /** Ремонт возвращает новый черновик, не лог и не промпт; null — честный стоп. */
    fun run(
        designMd: String,
        auditMapJson: String,
        newFiles: List<String>,
        initialDraft: String,
        compile: (String) -> String?,
        beforeCompile: () -> Boolean = { true },
        repair: (String) -> String?,
    ): ForgeReport {
        var progress = prepare(designMd, auditMapJson, newFiles, initialDraft)
        while (progress.next != Next.STOP) {
            progress = when (progress.next) {
                Next.COMPILE -> if (beforeCompile()) compiled(progress, compile(progress.report.draft))
                    else refuse(progress, "компиляция остановлена тепловым гейтом")
                Next.REPAIR -> repaired(progress, repair(checkNotNull(progress.prompt)))
                Next.STOP -> progress
            }
        }
        return progress.report
    }
}
