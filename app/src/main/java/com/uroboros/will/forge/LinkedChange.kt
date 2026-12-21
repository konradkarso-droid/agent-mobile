package com.uroboros.will.forge

import com.uroboros.project.ProjectContext
import com.uroboros.project.ProjectGraph
import com.uroboros.util.PromptBudget
import com.uroboros.will.forge.ForgeAdmission.Dependency

/**
 * Переименование метода в копиях из APK. Список зависимостей заказа ограничивает
 * область поиска. Граф обязан подтвердить каждую декларацию и каждый вызов.
 * Ссылки через ::, отражение, внешние модули и поведение программы вне этой проверки.
 */
internal object LinkedChange {
    const val ORDER = "forge-linked"
    const val ROOT = "app/src/main/java/com/uroboros/"
    private val rule = Regex("""([a-z][A-Za-z0-9_]*) -> ([a-z][A-Za-z0-9_]*)""")

    data class Edit(val path: String, val line: Int, val before: String, val after: String)
    data class Plan(
        val revision: String, val rule: String, val files: List<Dependency>,
        val edits: List<Edit>, val tests: List<String>, val limited: Boolean,
    ) {
        fun summary() = buildString {
            appendLine("$rule · файлов ${files.size} · замен ${edits.size}")
            for (file in files) {
                val lines = edits.filter { it.path == file.path }.map { it.line }.sorted().joinToString()
                appendLine("${file.path} · строки $lines")
            }
            append("Тесты по графу (не запускались): " + tests.joinToString().ifEmpty { "не найдены" })
            if (limited) append(" · поиск тестов ограничен")
        }
        fun changes() = edits.joinToString("\n") { "${it.path} · ${it.line}\n- ${it.before}\n+ ${it.after}\n" }
    }

    fun prepare(graph: ProjectGraph, revision: String, rename: String, original: List<Dependency>): Plan {
        require(graph.project == "agent-mobile" && graph.revision == revision) { "Граф и заказ из разных снимков" }
        val (old, new) = requireNotNull(rule.matchEntire(rename)) { "Ожидается имя -> новоеИмя" }.destructured
        require(old != new && original.size in 2..KotlinModule.MAX_FILES && original.distinctBy { it.path }.size == original.size) {
            "Для переименования нужны разные имена и от двух до ${KotlinModule.MAX_FILES} файлов"
        }
        val nodes = original.map { source ->
            val file = graph.files.singleOrNull { it.path == ROOT + source.path }
            require(file != null && file.errors.isEmpty() &&
                ForgeIntake.checklistRef(source.text) == "sha256:" + file.hash) {
                "Снимок не подтверждает ${source.path}"
            }
            require(file.functions.none { it.name == new }) { "Имя $new уже занято в ${source.path}" }
            file
        }
        val caller = nodes.first()
        val contents = original.map { it.text.split('\n') }
        val sites = caller.functions.flatMap { it.calls }.filter { it.name == old }
        val edits = mutableListOf<Edit>()
        val origins = mutableSetOf<ProjectGraph.Address>()
        val used = mutableListOf<ProjectGraph.Site>()

        // Номера строк получены синтаксическим разбором именно этих байтов.
        // Не ищем совпадения в соседних строках, даже если имя встретилось лишь раз.
        fun edit(index: Int, number: Int, pattern: Regex) {
            val source = original[index]
            val line = contents[index].getOrNull(number - 1)
            val token = line?.let { pattern.findAll(it).singleOrNull()?.groups?.get(1) }
            require(line != null && token != null && edits.none { it.path == source.path && it.line == number }) {
                "Неоднозначная правка ${source.path}:$number"
            }
            edits += Edit(source.path, number, line, line.replaceRange(token.range, new))
        }

        for (i in 1 until nodes.size) {
            val file = nodes[i]
            val member = file.functions.singleOrNull { it.name == old }
            require(member != null && !member.partial && member.receiver == null &&
                member.owner.matches(Regex("[A-Z][A-Za-z0-9_]*"))) { "Нужен один обычный метод $old в ${file.path}" }
            val target = ProjectGraph.Address(file, member)
            val calls = graph.impact(target, depth = 1)
            require(!calls.limited && calls.uncertain == 0 && calls.steps.isNotEmpty()) {
                "Граф не подтвердил все вызовы ${member.symbol}"
            }
            edit(i, member.line, Regex("""^\s*(?:(?:public|internal)\s+)?fun\s+($old)\s*\("""))
            for (link in calls.steps) {
                val site = link.site
                require(link.origin.file == caller && !link.origin.node.partial &&
                    site.via == null && site.qualifier == member.owner) {
                    "Вызов ${member.symbol} вне разрешённой области или через косвенную ссылку"
                }
                origins += link.origin
                used += site
                edit(0, site.line, Regex("""(?<![\w.])${member.owner}\.($old)\s*\("""))
            }
        }
        require(used.size == sites.size && used.toSet() == sites.toSet()) { "В заказе отсутствует зависимость для $old" }
        val updated = original.mapIndexed { i, source ->
            val lines = contents[i].toMutableList()
            edits.filter { it.path == source.path }.forEach { lines[it.line - 1] = it.after }
            val text = lines.joinToString("\n")
            require(PromptBudget.fits(text, if (i == 0) ForgeRun.MAX_DRAFT_BYTES else KotlinModule.PART_BYTES)) {
                "После правки превышен размер ${source.path}"
            }
            Dependency(source.path, text)
        }
        require(KotlinModule.fitsBundle(updated.first().text, updated.drop(1).map { it.text })) {
            KotlinModule.SIZE_MESSAGE
        }
        // Тесты, найденные через вызывающие функции, только рекомендуем.
        // Они зависят от окружения проекта и не входят в команду Termux.
        val effects = origins.map { graph.impact(it, depth = 2) }
        val byCall = effects.flatMap { it.steps }.map { it.origin.file }.filter { it.test }
        // Тесты того же пакета могут входить и через другие методы объекта.
        val expected = original.map { it.path.removeSuffix(".kt") + "Test.kt" }
        val byName = graph.files.filter { it.test && it.path.substringAfter("/com/uroboros/") in expected }
        val tests = (byName + byCall).map { it.path }.filter { it.endsWith("Test.kt") }.distinct().sorted()
        // Полный список сохраняем. Перед совпадениями по имени показываем
        // проверку с прослеживаемым путём к изменяемому месту.
        val first = ProjectContext(effects).testOrder(tests).firstOrNull()
        val ordered = if (first == null) tests else listOf(first) + (tests - first)
        return Plan(revision, rename, updated, edits, ordered, effects.any { it.limited || it.uncertain > 0 })
    }
}
