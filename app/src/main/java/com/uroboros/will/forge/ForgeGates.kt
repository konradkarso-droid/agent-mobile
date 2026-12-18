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
}
