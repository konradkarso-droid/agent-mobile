package com.uroboros.will.forge

/**
 * Ворота «Звёздной кузницы» (ЧПУ-станок): детерминированная приёмка продукта
 * до сборки/пуша. Чистая логика L1 — ни Android, ни модели; агент наблюдатель,
 * вердикт считается кодом, а не суждением модели.
 *
 * Два ворота:
 *  - чек-лист репозитория: обязательные пункты "- [ ]" должны быть закрыты;
 *  - audit-карта: каждый новый исходник объявлен слоем (L1/L2/...), иначе
 *    Repo Audit в CI упадёт — ловим здесь, до пуша.
 *
 * Компиляция и unit-тесты — отдельные швы (TermuxKotlinCompiler / CI), не здесь:
 * эти ворота только про процесс и слои, дешёвые и проверяемые в JVM.
 */
object ForgeGates {

    /** Ключ audit-карты из полного пути исходника (после com/uroboros/). */
    fun repoKey(path: String): String =
        path.removePrefix("app/src/main/java/com/uroboros/")
            .removePrefix("app/src/test/java/com/uroboros/")

    /** Незакрытые обязательные пункты чек-листа: строки "- [ ] ...". */
    fun checklistOpen(markdown: String): List<String> =
        markdown.lineSequence()
            .map { it.trim() }
            .filter { it.startsWith("- [ ]") }
            .map { it.removePrefix("- [ ]").trim() }
            .filter { it.isNotEmpty() }
            .toList()

    /** Объявленные ключи audit-карты (JSON-объект путь->слой). */
    fun declaredKeys(mapJson: String): Set<String> =
        Regex("\"([^\"]+)\"\\s*:").findAll(mapJson).map { it.groupValues[1] }.toSet()

    /** Новые исходники, не объявленные в audit-карте. */
    fun auditUncovered(mapJson: String, newFiles: List<String>): List<String> {
        val declared = declaredKeys(mapJson)
        return newFiles.map(::repoKey).filter { it !in declared }
    }

    /** Вердикт ворот: пустой список = можно собирать/принимать. */
    fun gates(checklistMd: String, mapJson: String, newFiles: List<String>): List<String> =
        checklistOpen(checklistMd).map { "чек-лист не закрыт: $it" } +
            auditUncovered(mapJson, newFiles).map { "слой не объявлен: $it" }

    internal data class Stages(val refused: List<String>, val pending: List<String>)

    // Исполняемый заказ использует строгую разметку. У старого читающего
    // парсера неизвестный gate превращается в HUMAN, а строка без id исчезает.
    private val checkbox = Regex("""^[-*+]\s*\[""")
    private val field = Regex("""(id|gate|depends|stage|evidence):([^\s"]+)""")
    private val identifier = Regex("""[a-zA-Z0-9_-]+""")

    internal fun stages(md: String): Stages {
        val refused = mutableListOf<String>()
        val pending = mutableListOf<String>()
        val results = mutableSetOf<String>()
        val seen = mutableSetOf<String>()
        val graph = ChecklistGraph.parse(md)
        for ((index, raw) in md.lineSequence().withIndex()) {
            val line = raw.trim()
            if (!checkbox.containsMatchIn(line)) continue
            val tokens = line.drop(5).trim().split(Regex("""\s+"""))
            val fields = tokens.mapNotNull { field.matchEntire(it) }
                .associate { it.groupValues[1] to it.groupValues[2] }
            val id = fields["id"].orEmpty()
            val item = graph.byId[id]
            if (!(line.startsWith("- [ ] ") || line.startsWith("- [x] ")) ||
                tokens.size != fields.size || !identifier.matches(id) || !seen.add(id) ||
                item == null || fields["gate"] != item.gate.name.lowercase() ||
                fields["stage"]?.let { it != "result" && it != "before" } == true ||
                fields["depends"]?.split(',')?.any { !identifier.matches(it) } == true) {
                refused += "Строка ${index + 1}: неверная разметка, повтор или неизвестные ворота"
                continue
            }
            if (fields["stage"] == "result") results += id
            when {
                item.closed && item.evidence.isNullOrBlank() -> refused += "$id: нет свидетельства"
                !item.closed && id in results -> pending += id
                !item.closed -> refused += "$id: условие запуска не закрыто"
            }
        }
        if (seen.isEmpty() || graph.items.size != seen.size) refused += "Неполный граф заказа"
        for (item in graph.items) {
            for (dep in item.depends) {
                val parent = graph.byId[dep]
                if (parent == null || (item.id !in results && dep in results) ||
                    (item.closed && !parent.closed)) {
                    refused += "${item.id}: недопустимая зависимость $dep"
                }
            }
        }
        return Stages(refused, pending)
    }
}
