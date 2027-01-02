package com.uroboros.will.forge

import com.uroboros.util.PromptBudget
import com.uroboros.initiative.ForgeInitiative

/**
 * Чистый suspend-конвейер: граф и ворота раньше затрат; ремонт ограничен здесь.
 * Не пушит, не гоняет CI, не исполняет и не верифицирует поведение программы.
 * Только null компилятора подтверждает сборку; новый/неразобранный формат stderr
 * даёт NO_DIAGNOSTICS с самим логом, не успех и не запрос модели.
 * Ремонт best-effort: отбраковка явно мусорного ответа не доказывает синтаксис
 * или сохранность смысла; нераспознанную (даже настоящую) ошибку не чиним.
 * Объём ограничен до дорогих операций, без тихой обрезки. Уже выделенную
 * вызывающим память и OOM внутри компилятора этот лимит не контролирует.
 * Отсутствие Termux L1 не определяет: L2 обязан вернуть явный CompilerRefusal.
 */
object ForgeRun {
    data class ForgeReport(
        val refused: List<String>,
        val plan: List<String>,
        val compiled: Boolean,
        val attempts: Int,
        val errors: List<ForgeRepair.ForgeError>,
        /** Последний испытанный черновик; до испытания — исходный, если в лимите. */
        val draft: String,
        val stop: Stop? = null,
        val stopReason: String? = null,
        val compilation: Compilation = Compilation.NOT_STARTED,
        val draftTested: Boolean = false,
        /** Последний stderr вызова, включая аномалию; errors относятся к сохранённому черновику. */
        val diagnosticLog: String? = null,
        val learning: String? = null,
        /** Только проверки ограниченного шаблона. Сборку и реальный запуск не подменяет. */
        val samples: List<String> = emptyList(),
        val attemptLimit: Int = ForgeRepair.MAX_ATTEMPTS,
        internal val nextProbe: ShortlistProbe? = null,
        /** Только последняя испытанная версия. null при отсутствии сверки. */
        val exampleCount: Int = 0,
        val exampleMatches: Int? = null,
        val controlCount: Int = 0,
        val controlMatches: Int? = null,
        val lessonApplied: Boolean = false,
        val expressionType: String? = null,
        val stringRepair: Boolean = false,
        val explicitRepair: Boolean = false,
        val searchComparisons: Int? = null,
        val repairChecks: Int = 0,
        val handoffs: Int = 0,
        /** Прогноз и его сверка не являются проверками самой программы. */
        val mirror: String? = null,
        val pace: String? = null,
        /** Только вход, отличающий варианты на открытых примерах. */
        internal val repairProbe: String? = null,
        /** Только отказы разбора из-за длины или числа операций при одиночном ремонте. */
        internal val repairCuts: Int = 0,
    )

    internal data class Prepared(
        val draft: String, val samples: List<String>, val nextProbe: ShortlistProbe? = null,
    )

    enum class LocalOrder(val id: String) {
        TEXT_FOLD(Counterexamples.CORE_ORDER), SHORTLIST(ShortlistStudy.ORDER);

        companion object {
            fun from(id: String) = entries.firstOrNull { it.id == id }
        }

        internal fun prepare(template: String, first: ShortlistProbe? = null): Prepared? = when (this) {
            TEXT_FOLD -> Counterexamples.local(template, ForgeCore.Profile.MOBILE)?.let {
                Prepared(it.draft, listOf("До компиляции · ${it.initial.describe()}",
                    summary(it.search.nodes, it.search.rejected)))
            }
            SHORTLIST -> ShortlistStudy.local(template, ForgeCore.Profile.MOBILE, first)?.let {
                Prepared(it.draft, listOf(summary(it.search.nodes, it.search.rejected)) +
                    it.evidence(ForgeCore.Profile.MOBILE) +
                    "До компиляции · shortlist и expected · сверка с классом ${it.controls}/${it.controls}", it.next)
            }
        }

        private fun summary(nodes: Int, rejected: Int) =
            "Локальное ядро · узлов $nodes · отсев $rejected · без запроса модели"
    }

    enum class Stop { GATES, COOLING, COMPILER, NO_DIAGNOSTICS, REPAIR_DISABLED, REPAIR_STOPPED, LIMIT, SIZE, SAMPLES, GENERATION }
    enum class Compilation { NOT_STARTED, RUNNING, SUCCEEDED, FAILED, UNRECOGNIZED, REFUSED }

    // Тот же уже объявленный (не измеренный) бюджет компонента, а не новый порог.
    const val MAX_DRAFT_BYTES = PromptBudget.DEFAULT_MAX_COMPONENT_BYTES

    private fun fitsDraft(draft: String): Boolean =
        draft.length <= MAX_DRAFT_BYTES && PromptBudget.fits(draft, MAX_DRAFT_BYTES)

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
        stagedOrder: Boolean = false,
        textFoldStudy: Boolean = false,
        coreOrder: LocalOrder? = null,
        firstProbe: ShortlistProbe? = null,
        task: String? = null,
        author: (suspend (String, String) -> String?)? = null,
        fileRepair: Boolean = false,
        preferLocal: Boolean = false,
        fragments: List<ForgeFragment> = emptyList(),
        preferSeparate: Boolean = false,
        compileModule: (suspend (String, List<String>) -> String?)? = null,
    ): ForgeReport {
        require((task == null) == (author == null))
        require(!fileRepair || task != null)
        require(task == null || (initialDraft.isNotEmpty() == fileRepair && !textFoldStudy && coreOrder == null && repair == null))
        val plan = ChecklistGraph.design(ChecklistGraph.parse(designMd))
        val refused = (if (plan == null) listOf("цикл в зависимостях") else emptyList()) +
            if (stagedOrder) ForgeGates.stages(designMd).refused +
                ForgeGates.auditUncovered(auditMapJson, newFiles).map { "слой не объявлен: $it" }
            else ForgeGates.gates(designMd, auditMapJson, newFiles)
        val checkFold = coreOrder == LocalOrder.TEXT_FOLD || (coreOrder == null && textFoldStudy)
        val fits = fitsDraft(initialDraft)
        val oneAttempt = (!fileRepair && fragments.isNotEmpty()) || coreOrder != null || (repair == null && author == null)
        var report = ForgeReport(refused, plan.orEmpty(), false, 0, emptyList(), if (fits) initialDraft else "",
            attemptLimit = if (oneAttempt) 1 else ForgeRepair.MAX_ATTEMPTS)
        fun finish(stop: Stop? = null, reason: String? = null): ForgeReport {
            report = report.copy(stop = stop, stopReason = reason)
            onReport(report)
            return report
        }
        if (refused.isNotEmpty()) return finish(Stop.GATES)
        val spec = if (task == null) null else {
            if (!ForgeRepair.validTask(task)) return finish(Stop.GENERATION, "Некорректная задача Kotlin")
            TaskExamples.parse(task) ?: return finish(Stop.SAMPLES, "Некорректные примеры или контроль")
        }
        report = report.copy(exampleCount = spec?.count ?: 0, controlCount = spec?.controlCount ?: 0,
            expressionType = spec?.takeIf { it.count > 0 }?.type)
        if (!fits) return finish(Stop.SIZE, "исходный черновик превышает $MAX_DRAFT_BYTES байт UTF-8; компиляции не было")
        onReport(report)

        // Кандидат живёт только до следующего результата. Пока не испытан,
        // он не перетирает отчёт с последним проверенным черновиком и ошибками.
        var candidate = initialDraft
        var stages: FunctionPlan? = null
        val selected = if (fileRepair) FileRepair.read(initialDraft, requireNotNull(spec)) else null
        if (fileRepair) report = report.copy(samples = listOf("Проверка выбранного файла без генерации"))
        val stageRepair = if (fileRepair && selected == null && spec != null) {
            if (!beforeCompile()) return finish(Stop.COOLING, "нет допуска к проверке частей")
            val search = ExampleSearch.from(spec, repair = true, fragments = fragments)
            try {
                FunctionPlan.repair(initialDraft, spec, search, preferSeparate = preferSeparate)
                    ?: return finish(Stop.SAMPLES, FileRepair.FORM)
            } catch (e: IllegalArgumentException) {
                return finish(Stop.SAMPLES, e.message)
            }
        } else null
        val searchRepair = selected != null && spec != null && ExampleSearch.requested(spec.goal, repair = true)
        if (searchRepair && !ExampleSearch.validRepair(requireNotNull(spec)))
            return finish(Stop.SAMPLES, "Для ремонта по примерам нужны две открытые пары и отдельный контроль того же типа")
        if (!fileRepair && spec != null && author != null) {
            if (!beforeCompile()) return finish(Stop.COOLING, "нет допуска к созданию кода")
            report = report.copy(samples = listOf("Создание первого черновика по задаче"))
            onReport(report)
            val instruction = ForgeRepair.CREATE + when {
                spec.count == 0 -> ""
                spec is StringExamples.Spec -> " " + ForgeRepair.STRING_FORM
                else -> " Одна функция fun с одним параметром Int и результатом Int, тело через =, без импортов. " +
                    "Используй целую арифметику, minOf, maxOf или coerceIn. Реши общее правило."
            }
            val search = if (preferLocal) ExampleSearch.from(spec, fragments = fragments) else null
            stages = if (preferLocal) FunctionPlan.from(spec, search) else null
            if (KotlinModule.requested(spec.goal) && stages !is KotlinModule)
                return finish(Stop.SAMPLES, KotlinModule.LIMIT)
            val local = when {
                stages != null -> {
                    report = report.copy(attemptLimit = 1)
                    if (!stages.matchesOpen(spec)) return finish(Stop.SAMPLES, "Части расчёта не прошли предварительную проверку")
                    stages.code
                }
                preferLocal -> FirstDraft.create(spec, search)
                else -> null
            }
            if (fragments.isNotEmpty() && (local == null || search?.composition == null))
                return finish(Stop.SAMPLES, "Не удалось повторить сборку из фрагментов")
            val first = local ?: ForgeRepair.code(author(instruction, spec.prompt))
            if (first != null && !fitsDraft(first)) return finish(Stop.SIZE, "первый ответ больше $MAX_DRAFT_BYTES байт")
            ForgeRepair.taskRejection(first)?.let { return finish(Stop.GENERATION, it) }
            candidate = checkNotNull(first)
            report = report.copy(draft = candidate, samples = listOf(
                when {
                    local == null -> "Первый черновик получен от модели"
                    stages != null -> "Без модели · частей ${stages.count} · ${stages.description}" +
                        (search?.let { " · " + it.evidence() } ?: "")
                    else -> "Первый черновик собран локально без запроса модели"
                }
            ))
            if (local != null && spec is IntExamples.Spec) {
                TestStrength.score(spec.goal, spec.examples)?.let { score ->
                    report = report.copy(samples = report.samples + score.describe())
                }
            }
            onReport(report)
        }
        if (coreOrder != null) {
            if (!beforeCompile()) return finish(Stop.COOLING, "нет допуска к локальному поиску")
            val local = coreOrder.prepare(initialDraft, firstProbe)
                ?: return finish(Stop.SAMPLES, "Ядро не подтвердило шаблон или результат")
            candidate = local.draft
            report = report.copy(samples = local.samples, nextProbe = local.nextProbe)
            onReport(report)
        }
        // Лимит общий для ошибок компиляции и учебного расхождения.
        while (true) {
            // После вставки короткого ответа в исходный файл лимит относится ко всему файлу.
            if (!fitsDraft(candidate)) return finish(Stop.SIZE, "Копия превышает $MAX_DRAFT_BYTES байт UTF-8")
            if (!beforeCompile()) return finish(Stop.COOLING, "компиляция остановлена тепловым гейтом")
            report = report.copy(attempts = report.attempts + 1, compilation = Compilation.RUNNING)
            onReport(report)
            val log = try {
                val module = stages as? KotlinModule
                if (module == null) compile(candidate) else {
                    if (compileModule == null) throw CompilerRefusal("нужна совместная компиляция модуля")
                    compileModule(candidate, module.dependencies)
                }
            } catch (refusal: CompilerRefusal) {
                report = report.copy(compilation = Compilation.REFUSED)
                return finish(Stop.COMPILER, refusal.message ?: "компилятор отказал")
            }
            val errors = log?.let(ForgeRepair::parseErrors).orEmpty()
            val anomaly = ForgeRepair.isAnomaly(failed = log != null, errors = errors)
            // Например, "no source files" не доказывает даже попытку проверить
            // исходник. Не замещаем испытанный текст/его ошибки кандидатом;
            // сам непрочитанный stderr сохраняем как отдельное показание.
            if (anomaly) {
                report = report.copy(compilation = Compilation.UNRECOGNIZED, diagnosticLog = log)
                return finish(Stop.NO_DIAGNOSTICS, "kotlinc вернул не-null лог без распознанных ошибок; формат или среда требуют проверки")
            }
            report = report.copy(
                compiled = log == null, errors = errors, draft = candidate,
                draftTested = true, diagnosticLog = log, exampleMatches = null, controlMatches = null,
                compilation = if (log == null) Compilation.SUCCEEDED else Compilation.FAILED,
            )
            val mismatch = if (log == null && checkFold) {
                val check = Counterexamples.check(candidate)
                val label = check?.describe() ?: "TextFold · форма не поддерживается"
                report = report.copy(samples = report.samples + "Попытка ${report.attempts} · $label")
                if (check == null) return finish(Stop.SAMPLES, "Сопоставить текст с образцом не удалось")
                check.failures.firstOrNull()
            } else null
            if (stageRepair != null) {
                if (log != null) return finish(Stop.REPAIR_STOPPED, "Сборка частей не прошла")
                if (report.attempts == 1 && stageRepair.changes.isNotEmpty()) {
                    report = report.copy(samples = report.samples +
                        stageRepair.diagnosis() + if (stageRepair.changes.size > 1)
                            "Каждая замена проверена отдельно. Соберу одну копию."
                        else "Замена проверена отдельно, остальные части сохранены.")
                    onReport(report)
                    candidate = stageRepair.fixed
                    continue
                }
                stages = stageRepair.plan
            }
            val function = if (selected != null) {
                FileRepair.read(candidate, requireNotNull(spec))?.function ?: return finish(Stop.SAMPLES, FileRepair.FORM)
            } else candidate
            val visible = if (log == null && spec != null && spec.count > 0) {
                fun verify(hidden: Boolean): TaskExamples.Result? = when {
                    stageRepair != null -> stageRepair.check(function, spec, hidden)
                    stages != null -> stages.check(function, spec, hidden)
                    else -> spec.check(function, hidden)
                }
                val checked = verify(false)
                    ?: return finish(Stop.SAMPLES, "Примеры не проверены. Выражение не поддерживается или не определено на входе.")
                report = report.copy(exampleMatches = checked.matched,
                    samples = report.samples + (if (stages == null) emptyList() else
                        listOf("Проверено частей: ${stages.count}, промежуточные значения совпали на ${checked.total} входах")) +
                        "Попытка ${report.attempts} · ${checked.describe()}")
                // Контроль видит только завершённый кандидат. Расхождение
                // на открытых примерах ведёт к ремонту без чтения ответа контроля.
                if (spec.controlCount > 0 && checked.firstError == null) {
                    val held = verify(true)
                        ?: return finish(Stop.SAMPLES, "Контроль не проверен. Выражение не определено на входе.")
                    report = report.copy(controlMatches = held.matched,
                        samples = report.samples + "Попытка ${report.attempts} · скрытый контроль ${held.matched}/${held.total}")
                    // При утечке контрольной пары в запрос она перестанет быть независимой.
                    if (held.firstError != null)
                        return finish(Stop.SAMPLES, "Примеры совпали, скрытый контроль не пройден. " +
                            held.firstError)
                }
                checked
            } else null
            val failure = visible?.firstError
            onReport(report)
            if (log == null && mismatch == null && failure == null) {
                if (fileRepair) {
                    val note = if (report.attempts == 1) "Исходник прошёл проверки. Правки не нужны."
                        else "Копия проверена. Оригинал сохранён. Различия и ZIP доступны в архиве."
                    report = report.copy(samples = report.samples + note)
                }
                return finish()
            }
            if (stages != null)
                return finish(Stop.REPAIR_DISABLED, "Составной черновик не прошёл проверку, модель не вызываю")
            if (coreOrder != null) return if (mismatch != null) finish(Stop.SAMPLES, "После сборки обнаружено расхождение")
                else finish(Stop.REPAIR_DISABLED, "Локальный заказ не вызывает модель")
            if ((mismatch != null || failure != null) && report.attempts >= ForgeRepair.MAX_ATTEMPTS)
                return finish(Stop.SAMPLES, "После ремонта осталось расхождение")
            if (spec != null && author != null) {
                if (report.attempts >= ForgeRepair.MAX_ATTEMPTS)
                    return finish(Stop.LIMIT, "После ремонта остались ошибки компиляции")
                if (!beforeCompile()) return finish(Stop.COOLING, "нет допуска к ремонту")
                if (selected != null && errors.any { it.line !in selected.line..selected.lastLine })
                    return finish(Stop.REPAIR_STOPPED, "Ошибка вне выбранной функции")
                if (searchRepair && selected != null) {
                    val first = visible?.firstIndex
                    val result = requireNotNull(ExampleSearch.from(spec, repair = true, first = first, fragments = fragments))
                    val priority = if (first == null) "" else " · ошибка исходника на примере №${first + 1}"
                    report = report.copy(samples = report.samples + result.evidence() +
                        "Сравнений после встречи ${result.comparisons}$priority")
                    if (failure != null && result.decision == ForgeCore.Decision.AMBIGUOUS)
                        report = report.copy(repairProbe = result.question)
                    val program = result.program ?: return finish(Stop.SAMPLES, when (result.decision) {
                        ForgeCore.Decision.BUDGET -> "Достигнут предел поиска на телефоне"
                        ForgeCore.Decision.EXHAUSTED -> "Ни одно из доступных правил не подошло"
                        else -> result.question?.let { "Подходят разные правила. Что должно получиться для $it?" }
                            ?: "Осталось несколько вариантов. Уточните задачу."
                    })
                    candidate = selected.apply(program, spec) ?: return finish(Stop.REPAIR_STOPPED,
                        "Не удалось проверить замену выражения на всех открытых примерах")
                    report = report.copy(searchComparisons = result.comparisons,
                        samples = report.samples + "Ремонт по примерам без модели · ${program.description}")
                    onReport(report)
                    continue
                }
                if (failure != null && selected != null && spec is IntExamples.Spec) {
                    val local = ForgeInitiative.explicitRepair(selected, spec)
                    if (local != null) {
                        candidate = local
                        report = report.copy(explicitRepair = true, samples = report.samples +
                            "Восстановил выражение по заданным действиям без модели. Проверю копию.")
                        onReport(report)
                        continue
                    }
                }
                if (failure != null && spec is StringExamples.Spec) {
                    val trial = visible.firstIndex?.let { RepairBoards.trial(function, spec.examples, it) }
                    if (trial != null) {
                        report = report.copy(repairChecks = trial.spent, handoffs = trial.moves.size - 1,
                            samples = report.samples + trial.describe())
                        onReport(report)
                    }
                    val review = if (trial == null) StringExamples.review(function, spec.examples,
                        spec.controls.mapTo(hashSetOf()) { it.input }) else null
                    if (review != null && review.cuts > 0) {
                        report = report.copy(repairCuts = review.cuts,
                            samples = report.samples + review.evidence())
                        if (review.disputed) {
                            if (selected != null && spec.controlCount > 0 && report.attempts == 1) {
                                report = report.copy(repairProbe = review.question?.let { "«$it»" })
                            }
                            return finish(Stop.SAMPLES, "После сверки предела остаются разные правки. " +
                                "Нужен ещё один открытый пример. Копию не выдаю.")
                        }
                        if (review.restored > 0 && spec.controlCount == 0)
                            return finish(Stop.SAMPLES, "Для проверки сокращённой копии нужен отдельный контроль.")
                    }
                    val inquiry = review?.inquiry
                    if (inquiry != null && selected != null && report.attempts == 1) {
                        val note = "Подходящих правок — ${review.choices}. Прогнозов — ${inquiry.spent}."
                        val reason = when {
                            spec.controlCount == 0 -> "Нет отдельного контроля."
                            inquiry.input == null -> "Не нашёл одного вопроса, различающего все правки."
                            else -> {
                                val probe = "«${inquiry.input}»"
                                val empty = ForgeInitiative.addAnswer(requireNotNull(task), probe, "«»")
                                if (empty != null && ForgeRepair.validTask(empty + "x".repeat(inquiry.answerBytes))) {
                                    report = report.copy(repairProbe = probe, samples = report.samples + note)
                                    return finish(Stop.SAMPLES, "Нужен ответ на ещё один пример. Копию не выдаю.")
                                }
                                "Для ответа не хватит места в задаче."
                            }
                        }
                        report = report.copy(samples = report.samples + "$note $reason")
                    }
                    val proposed = review?.draft ?: trial?.draft
                    val local = if (selected == null) proposed else proposed?.let { selected.apply(it, spec) }
                    if (local != null) {
                        report = report.copy(stringRepair = true,
                            samples = report.samples + "Замена в строковом выражении без запроса модели ремонта")
                        onReport(report)
                        candidate = local
                        continue
                    }
                }
                val diagnostics = if (selected == null) errors else {
                    errors.map { it.copy(line = it.line - selected.line + 1) }
                }
                val request = ForgeRepair.taskRepair(spec.prompt, function, diagnostics, failure)
                    ?: return finish(Stop.REPAIR_STOPPED, "Полный исходник с задачей и ошибками не помещается в запрос")
                val reason = if (failure == null) "Ремонт по диагностике kotlinc" else "Ремонт по контрпримеру"
                report = report.copy(samples = report.samples + reason)
                onReport(report)
                val instruction = when {
                    failure == null -> ForgeRepair.FIX
                    spec is StringExamples.Spec -> ForgeRepair.FIX_STRING
                    else -> ForgeRepair.FIX_EXAMPLE
                }
                val fixed = ForgeRepair.code(author(instruction, request))
                if (fixed != null && !fitsDraft(fixed)) return finish(Stop.SIZE, "ремонт превысил бюджет исходника")
                ForgeRepair.taskRejection(fixed, function)?.let { return finish(Stop.REPAIR_STOPPED, it) }
                candidate = if (selected == null) checkNotNull(fixed)
                    else selected.apply(checkNotNull(fixed), spec) ?: return finish(Stop.REPAIR_STOPPED,
                        "Нужна правка только выражения с той же сигнатурой и совпадением всех открытых примеров")
                continue
            }
            if (repair == null) return finish(Stop.REPAIR_DISABLED, "ремонт выключен")
            if (report.attempts >= ForgeRepair.MAX_ATTEMPTS)
                return finish(Stop.LIMIT, "исчерпан потолок попыток")
            val prompt = if (mismatch != null) Counterexamples.prompt(mismatch, report.draft)
                else ForgeRepair.repairPrompt(report.errors, report.draft, report.attempts)
                ?: return finish(Stop.REPAIR_STOPPED, "не получен промпт ремонта")
            val revised = repair(prompt)
            if (revised != null && !fitsDraft(revised))
                return finish(Stop.SIZE, "кандидат ремонта превышает $MAX_DRAFT_BYTES байт UTF-8; не испытан")
            ForgeRepair.rejection(revised, report.draft)?.let { return finish(Stop.REPAIR_STOPPED, it) }
            candidate = checkNotNull(revised)
        }
    }
}
