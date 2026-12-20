package com.uroboros.will.forge

import com.uroboros.util.PromptBudget

/**
 * Снимок для одного подтверждения в приложении. Доверяем только чтению из APK.
 * Сравнение при повторном чтении включает полные тексты, а не только id или SHA.
 * Не подтверждает авторство, актуальность удалённой ветки и поведение программы.
 */
internal object ForgeAdmission {
    data class Dependency(val path: String, val text: String)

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
    ) {
        val designMd get() = intake.designMd
    }

    private val path = Regex("""(?:[a-zA-Z0-9_]+/)*[a-zA-Z0-9_]+\.kt""")
    private val entry = Regex(""""([a-zA-Z0-9_/]+\.(?:kt|java))":"L[0-5]"""")

    /** Сначала условия входа, только затем порядок и точный черновик. */
    fun read(id: String, asset: (String) -> String): Input {
        val check = ForgeOrder.read(id, asset)
        require(check.missing.isEmpty()) { check.missing.joinToString("\n") }
        val record = check.record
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
        val uncovered = ForgeGates.auditUncovered(map, files + source)
        require(uncovered.isEmpty()) { "Слой не объявлен: ${uncovered.joinToString()}" }

        val plan = requireNotNull(ChecklistGraph.design(ChecklistGraph.parse(record.designMd))) {
            "Цикл в зависимостях заказа"
        }
        val missing = ForgeIntake.missing(record, ForgeIntake.Stage.DRAFT, plan = plan)
        require(missing.isEmpty()) { missing.joinToString("\n") }
        require(record.draftOrigin == ForgeIntake.Origin.TEMPLATE) { "Ожидается исходник из сборки (TEMPLATE)" }
        val draft = asset("$id.kt")
        require(draft.isNotBlank() && PromptBudget.fits(draft)) { "Пустой или слишком большой черновик" }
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
            require(paths.size <= 2 && paths.distinct() == paths && source !in paths && paths.all(path::matches)) {
                "Неверный список зависимостей"
            }
            require((paths + source).all { "\"$it\":\"L1\"" in pairs }) {
                "Для совместной сборки каждый исходник должен быть в L1"
            }
        }
        val dependencies = paths.map { name ->
            val text = asset("$id.dep." + name.replace('/', '.'))
            require(text.isNotBlank() && PromptBudget.fits(text, 8192)) { "Пустая зависимость или больше 8 КиБ: $name" }
            Dependency(name, text)
        }
        return Input(record, map, files, draft, material, source, plan, stages.pending, dependencies)
    }
}
