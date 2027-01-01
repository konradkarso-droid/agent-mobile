package com.uroboros.will.forge

import com.uroboros.project.ProjectGraph
import com.uroboros.util.PromptBudget

/**
 * Снимок для одного подтверждения в приложении. Правила всегда из APK.
 * Только заказы проверки и ремонта файла принимают отдельно выбранный исходник.
 * Сравнение при повторном чтении включает полные тексты, а не только id или SHA.
 * Не подтверждает авторство, актуальность удалённой ветки и поведение программы.
 */
internal object ForgeAdmission {
    const val FILE_ORDER = "forge-file"
    const val REPAIR_ORDER = "forge-file-repair"
    const val TASK_ORDER = "forge-kotlin"

    fun selectedFile(bytes: ByteArray): String {
        require(bytes.size in 1..ForgeRun.MAX_DRAFT_BYTES) { "Ожидается от 1 до 6000 байт Kotlin" }
        val text = bytes.decodeToString(throwOnInvalidSequence = true)
        require(text.isNotBlank() && '\u0000' !in text) { "Нужен непустой текст Kotlin в UTF-8" }
        return text
    }

    data class Dependency(val path: String, val text: String)

    /** Оценка до подтверждения. Не задаёт ни состав заказа, ни допуск. */
    data class Estimate(
        val line: String, val millis: Long?, val model: String?, val kind: String,
        val reserveRisk: Boolean? = null, val successes: Int = 0, val trials: Int = 0,
    ) {
        // Тот же минимальный объём опыта, что и у оценки времени.
        val rate get() = if (trials >= MIN) successes.toDouble() / trials else null
        companion object { const val MIN = 3 }
    }

    data class Input(
        val intake: ForgeIntake.Record,
        val auditMapJson: String,
        val newFiles: List<String>,
        val initialDraft: String,
        val material: String,
        val source: String,
        val plan: List<String>,
        val pending: List<String>,
        val dependencies: List<Dependency> = emptyList(),
        val task: String? = null,
        val linked: LinkedChange.Plan? = null,
        val fragments: List<ForgeFragment> = emptyList(),
        val probeOrder: ProbeOrder? = null,
        val question: StagePlan.Question? = null,
    ) {
        // Отметка прибора не участвует в равенстве заказа. Копирование
        // Input сбросило бы уже вычисленный поиск и граф до показа плана.
        var estimate: Estimate? = null
            private set
        fun withEstimate(value: Estimate?) = apply { estimate = value }

        val compileDraft get() = linked?.files?.first()?.text ?: initialDraft
        val compileDependencies get() = linked?.files?.drop(1) ?: dependencies
        val designMd get() = intake.designMd
        val spec by lazy { task?.let(TaskExamples::parse) }
        val stages by lazy {
            if (intake.orderId == TASK_ORDER) spec?.let { FunctionPlan.from(it, search) } else null
        }
        val module get() = stages as? KotlinModule
        val stageRepair by lazy {
            if (intake.orderId != REPAIR_ORDER) null else spec?.let {
                if (FileRepair.read(initialDraft, it) != null) null
                else FunctionPlan.repair(initialDraft, it, search,
                    probeBudget = if (question == null) ForgeCore.Profile.MOBILE.budget - (search?.spent ?: 0) else 0,
                    order = probeOrder ?: ProbeOrder(), revision = intake.orderSha)
            }
        }
        val localFirst by lazy {
            intake.orderId == TASK_ORDER && spec?.let {
                stages?.matchesOpen(it) ?: (search?.composition == null && FirstDraft.create(it, search) != null)
            } == true
        }
        val search by lazy {
            if (intake.orderId == TASK_ORDER || fragments.isNotEmpty())
                ExampleSearch.from(spec, repair = searchRepair, fragments = fragments) else null
        }
        val participants get() = if (search?.composition != null) fragments else emptyList()
        val localSteps get() = if (localFirst) stages?.description ?: search?.program?.description ?: spec?.goal?.let(IntChain::parse)?.description else null
        val searchRepair get() = intake.orderId == REPAIR_ORDER &&
            spec?.let { ExampleSearch.requested(it.goal, repair = true) } == true
        val canAskRepair get() = searchRepair || (intake.orderId == REPAIR_ORDER &&
            spec is StringExamples.Spec && controlCount > 0 && stageRepair == null)

        // Повторяем развилку до и после уточнения. Произвольный последний
        // пример не заменяет ответ на вопрос о той же функции.
        fun resolvedRepair(): Boolean {
            if (searchRepair) return (search ?: ExampleSearch.from(spec, repair = true))?.program != null
            val rows = spec as? StringExamples.Spec ?: return false
            if (!canAskRepair || rows.count < 2) return false
            val original = FileRepair.read(initialDraft, rows) ?: return false
            val prior = StringExamples.review(original.function, rows.examples.dropLast(1),
                rows.controls.mapTo(hashSetOf()) { it.input })
            if (!prior.disputed || prior.question != rows.examples.last().input) return false
            val draft = StringExamples.repair(original.function, rows.examples) ?: return false
            return original.apply(draft, rows) != null
        }
        val exampleCount get() = spec?.count ?: 0
        val controlCount get() = spec?.controlCount ?: 0
    }

    val path = Regex("""(?:[a-zA-Z0-9_]+/)*[a-zA-Z0-9_]+\.kt""")
    private val entry = Regex(""""([a-zA-Z0-9_/]+\.(?:kt|java))":"L[0-5]"""")

    /** Сначала условия входа, только затем порядок и точный черновик. */
    fun read(id: String, asset: (String) -> String) = read(id, null, asset)

    fun read(id: String, selected: String?, asset: (String) -> String) = read(id, selected, null, asset)

    fun read(id: String, selected: String?, task: String?, asset: (String) -> String) =
        read(id, selected, task, null, asset)

    fun read(id: String, selected: String?, task: String?, graph: (() -> ProjectGraph)?, asset: (String) -> String,
             fragments: List<ForgeFragment> = emptyList(), probeOrder: ProbeOrder? = null,
             question: StagePlan.Question? = null): Input {
        require(question == null || id == REPAIR_ORDER)
        require((id == TASK_ORDER || id == REPAIR_ORDER) == (task != null)) { "Нужна отдельная постановка задачи Kotlin" }
        val spec = task?.let {
            require(ForgeRepair.validTask(task)) { "Нужна непустая задача до 1600 байт UTF-8" }
            requireNotNull(TaskExamples.parse(task)) {
                "Укажите до 12 разных входов одного типа. Примеры: -1 → 0 или строки в кавычках «Ёж» → «еж». Затем при желании добавьте контроль."
            }
        }
        require(spec !is IntExamples.Spec || !IntChain.tooLong(spec.goal)) {
            "Для одной цепочки допустимо до ${IntChain.limit} действий. Разделите задачу."
        }
        val local = id == FILE_ORDER || id == REPAIR_ORDER
        require(local == (selected != null)) {
            if (local) "Выберите файл .kt через «+» в чате" else "Подмена исходника этого заказа запрещена"
        }
        val check = ForgeOrder.read(id, asset)
        require(check.missing.isEmpty()) { check.missing.joinToString("\n") }
        require((id == LinkedChange.ORDER) == (check.rename != null)) { "Переименование требует отдельного заказа" }
        val record = check.record
        val available = if (spec != null && ExampleSearch.requested(spec.goal, spec is StringExamples.Spec, id == REPAIR_ORDER))
            fragments.filter { it.revision == record.orderSha && it.type == spec.type }.take(FragmentSearch.LIMIT) else emptyList()
        val stages = ForgeGates.stages(record.designMd)
        require(stages.refused.isEmpty()) { stages.refused.joinToString("\n") }

        val source = requireNotNull(check.draft) { "Не указан путь черновика" }
        require(path.matches(source)) { "Неверный путь черновика" }
        val material = requireNotNull(check.material) { "Не указан материал заказа" }
        require(PromptBudget.fits(material)) { "Превышен бюджет материала" }
        val files = when (val paths = check.newFiles) {
            null -> error("Не объявлены новые файлы")
            "none" -> emptyList()
            else -> paths.split(',')
        }
        require(files.all(path::matches) && files.distinct() == files) { "Неверный список новых файлов" }
        val pairs = asset("audit.map").trim().removeSuffix(",").split(',').map(String::trim)
        val keys = pairs.map { entry.matchEntire(it)?.groupValues?.get(1) ?: error("Повреждена карта аудита") }
        require(keys.distinct() == keys) { "Повтор в карте аудита" }
        val map = pairs.joinToString(",", "{", "}")
        // Изолированный файл не добавляется в репозиторий. Не присваиваем ему
        // слой другого файла, даже если его настоящее имя совпадает с проектным.
        if (local) require(record.draftOrigin == ForgeIntake.Origin.LOCAL_FILE &&
            source == "Selected.kt" && files.isEmpty() && check.dependencies.isEmpty()) {
            "Ожидается изолированный файл без изменений проекта"
        }
        if (id == TASK_ORDER) require(record.draftOrigin == ForgeIntake.Origin.MODEL &&
            source == "Generated.kt" && files.isEmpty() && check.dependencies.isEmpty()) {
            "Для построения нужен изолированный заказ без внешних зависимостей"
        }
        val uncovered = ForgeGates.auditUncovered(map, if (local || task != null) emptyList() else files + source)
        require(uncovered.isEmpty()) { "Слой не объявлен: ${uncovered.joinToString()}" }

        val plan = requireNotNull(ChecklistGraph.design(ChecklistGraph.parse(record.designMd))) {
            "Цикл в зависимостях заказа"
        }
        val missing = ForgeIntake.missing(record, ForgeIntake.Stage.DRAFT, plan = plan)
        require(missing.isEmpty()) { missing.joinToString("\n") }
        // До подтверждения нет исходника. Его создаёт первый ход внутри TOTE.
        if (id == TASK_ORDER) {
            val input = Input(record, map, files, "", material, source, plan, stages.pending, task = task, fragments = available)
            if (spec is IntExamples.Spec) {
                val conflict = TestStrength.conflict(spec.goal, spec.examples)
                require(conflict == null) { conflict.orEmpty() }
            }
            if (spec != null && KotlinModule.requested(spec.goal))
                require(input.module != null) { KotlinModule.LIMIT }
            if (spec != null && (ExampleSearch.requested(spec.goal) || input.stages != null)) {
                require(input.localFirst) {
                    "По этим примерам пока нельзя выбрать одно правило. Уточните задачу в чате и оставьте отдельный контроль."
                }
            }
            return input
        }
        val draft = if (selected != null) {
            require('\u0000' !in selected) { "Ожидается текст Kotlin" }
            selected
        } else {
            require(record.draftOrigin == ForgeIntake.Origin.TEMPLATE) { "Ожидается исходник из сборки (TEMPLATE)" }
            asset("$id.kt")
        }
        require(draft.isNotBlank() && PromptBudget.fits(draft)) { "Пустой или слишком большой черновик" }
        if (id == REPAIR_ORDER) {
            val single = FileRepair.read(draft, requireNotNull(spec)) != null
            val input = Input(record, map, files, draft, material, source, plan, stages.pending, task = task,
                fragments = available, probeOrder = if (single || question != null) null else probeOrder, question = question)
            require(single || input.stageRepair != null) {
                FileRepair.FORM + " Для файла Кузницы повторите исходную задачу или подбор по примерам."
            }
            require(question == null || question.confirmed(input)) {
                "Изменился файл, пример или план. Выберите файл заново."
            }
            if (input.searchRepair) {
                require(ExampleSearch.validRepair(spec)) {
                    "Для подбора нужны две открытые пары и отдельный контроль того же типа, что и функция."
                }
            }
            return input
        }
        if (id == Counterexamples.ORDER || id == Counterexamples.CORE_ORDER) {
            require(source == "util/TextFold.kt" && ForgeIntake.checklistRef(draft) == Counterexamples.FIXTURE) {
                "Изменился учебный шаблон TextFold"
            }
        }
        if (id == ShortlistStudy.ORDER) {
            require(source == ShortlistStudy.SOURCE && ForgeIntake.checklistRef(draft) == ShortlistStudy.FIXTURE) {
                "Изменился исходник LocalContinuation"
            }
        }
        // Каждый файл от одного коммита, включая повторную сверку перед стартом.
        // У исходников для компилятора отдельный бюджет. В промпт они не попадают.
        val paths = check.dependencies
        if (paths.isNotEmpty()) {
            require(files.isEmpty() && ForgeRun.LocalOrder.from(id) == null && id != Counterexamples.ORDER) {
                "Сборка комплекта доступна только для штатных исходников"
            }
            require(paths.size < KotlinModule.MAX_FILES && paths.distinct() == paths && source !in paths && paths.all(path::matches)) {
                "Неверный список зависимостей"
            }
            require((paths + source).all { "\"$it\":\"L1\"" in pairs }) {
                "Для совместной сборки каждый исходник должен быть в L1"
            }
        }
        val dependencies = paths.map { name ->
            val text = asset("$id.dep." + name.replace('/', '.'))
            require(text.isNotBlank() && PromptBudget.fits(text, KotlinModule.PART_BYTES)) { "Пустая зависимость или больше 8 КиБ: $name" }
            Dependency(name, text)
        }
        if (dependencies.isNotEmpty()) {
            require(KotlinModule.fitsBundle(draft, dependencies.map { it.text })) { KotlinModule.SIZE_MESSAGE }
        }
        val linked = check.rename?.let { rename ->
            require(dependencies.isNotEmpty()) { "Укажите зависимости для совместной правки" }
            val snapshot = requireNotNull(graph) { "Нет графа проекта" }.invoke()
            LinkedChange.prepare(snapshot, requireNotNull(record.orderSha), rename,
                listOf(Dependency(source, draft)) + dependencies)
        }
        return Input(record, map, files, draft, material, source, plan, stages.pending, dependencies, linked = linked)
    }
}
