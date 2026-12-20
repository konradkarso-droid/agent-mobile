package com.uroboros.project

/**
 * Распределение мест уже после обхода. Учитываем только прослеживаемые пути
 * этого снимка. Наличие проверки в функции — повод её открыть, а не результат теста.
 * Вызовы с частичным разбором не занимают гарантированных мест.
 */
internal class ProjectContext(impacts: List<ProjectGraph.Impact>) {
    private val direct = linkedSetOf<String>()
    private val connected = mutableSetOf<String>()
    private val tests = mutableListOf<ProjectGraph.Link>()
    private val roots = impacts.mapTo(mutableSetOf()) { it.target.id }

    init {
        for (impact in impacts) {
            val root = impact.target
            if (root.node.partial || root.file.errors.isNotEmpty()) continue
            val reached = mutableSetOf(root.id)
            // impact выдаёт связи в ширину, поэтому предок уже встречался.
            for (link in impact.steps) {
                val from = link.origin
                if (link.candidate.id !in reached || from.node.partial || from.file.errors.isNotEmpty()) continue
                reached += from.id
                connected += from.file.path
                if (from.file.test) tests += link
                else if (link.candidate.id == root.id) direct += from.file.path
            }
        }
    }

    /** Сначала проверка, выпавшая из прошлого прогноза и связанная сейчас.
     * При прочих равных ближе прямой вызов, затем проверка отказа в том же методе. */
    fun testOrder(paths: Collection<String>, missed: Set<String> = emptySet()): List<String> =
        tests.filter { it.origin.file.path in paths && it.origin.file.path.endsWith("Test.kt") }
            .sortedWith(compareByDescending<ProjectGraph.Link> { it.origin.file.path in missed }
                .thenByDescending { it.candidate.id in roots }
                .thenByDescending { link -> link.origin.node.calls.any { it.name in negative } })
            .map { it.origin.file.path }.distinct()

    /** Вход уже упорядочен по прежним попаданиям. Окно опыта может совпасть
     * с задачей или проверкой. Остаток возвращается обычному порядку поиска.
     * Бюджет — число мест и фактические байты прежнего списка в UTF-8. */
    fun select(paths: List<String>, seats: Int, hits: Set<String> = emptySet(),
               missed: Set<String> = emptySet()): List<String> {
        val ordinary = paths.distinct()
        val baseline = ordinary.take(seats)
        if (ordinary.size <= seats || seats == 0) return baseline
        val budget = names(baseline).toByteArray().size
        val selected = linkedSetOf<String>()
        fun offer(path: String): Boolean {
            if (path in selected) return true
            if (selected.size >= seats || names(selected + path).toByteArray().size > budget) return false
            selected += path
            return true
        }
        ordinary.firstOrNull { it in hits && it in connected }?.let { offer(it) }
        ordinary.firstOrNull { it in direct }?.let { offer(it) }
        testOrder(ordinary, missed).firstOrNull { offer(it) }
        for (path in ordinary) {
            if (selected.size == seats) break
            offer(path)
        }
        return selected.toList()
    }

    companion object {
        private val negative = setOf("assertThrows", "assertFails", "assertFailsWith", "assertNull", "assertFalse", "fail")
        fun names(paths: Collection<String>) = paths.joinToString { it.substringAfterLast('/') }
    }
}
