package com.uroboros.will.forge

/**
 * Границы частей проектируем до появления файлов. Снизу каждый потребитель
 * должен получить данные нужного вида. Сверху от приёмки должна быть видна
 * каждая часть. Иначе можно написать и проверить код, который никому не нужен.
 */
internal class ApplicationModules private constructor(
    val order: List<Part>, val graph: ChecklistGraph.Graph, val acceptance: Acceptance,
) {
    enum class Data(val label: String) {
        AMOUNTS("суммы расходов"), RECORDS("записи"), TOTAL("итог"), BALANCE("остаток"), VALUE("результат"),
        CHART("диаграмма"), SCREEN("экран"), VERDICT("итог проверки")
    }

    // Требования приходят из постановки. Восстанавливать их из готового
    // графа нельзя — так пропуск целой ветки остался бы незамеченным.
    data class Acceptance(val value: Data, val store: Boolean, val chart: Boolean,
                          val offline: Boolean, val example: String?, val question: String? = null)

    data class Part(
        val id: String, val name: String, val language: String?,
        val inputs: Map<String, Data>, val output: Data, val test: String,
    ) {
        fun describe(): String {
            val from = inputs.values.joinToString(" и ") { it.label }.ifEmpty { "ввод пользователя" }
            val tool = language?.let { " · $it" }.orEmpty()
            return "$name$tool · $from → ${output.label}. $test"
        }
    }

    /** Каждый запуск принадлежит одному плану. Версию меняют при смене кода,
     * инструмента или условий теста. Пропущенная проверка остаётся открытой.
     * Положительное свидетельство может вернуть только внешний проверяющий. */
    class Run internal constructor(private val plan: ApplicationModules) {
        var state = plan.graph
            private set
        private var versions = emptyMap<String, String>()

        fun verify(revisions: Map<String, String>, check: (Part) -> String?) {
            require(revisions.keys.all { it in plan.graph.byId })
            val current = revisions.toMap()
            val dirty = mutableSetOf<String>()
            for (part in plan.order) {
                val revision = current[part.id]
                if (revision.isNullOrBlank() || revision != versions[part.id] ||
                    part.inputs.keys.any { it in dirty }) dirty += part.id
            }
            // Сбрасываем весь затронутый путь до первого вызова. Даже если
            // проверка оборвётся, старой приёмки у новой версии уже нет.
            state = ChecklistGraph.Graph(state.items.map {
                if (it.id in dirty) plan.graph.byId.getValue(it.id) else it
            })
            versions = current
            for (part in plan.order) {
                if (current[part.id].isNullOrBlank() ||
                    ChecklistGraph.state(state, part.id) != ChecklistGraph.State.READY) continue
                if (part.id == "check" && plan.acceptance.example.isNullOrBlank()) continue
                val evidence = check(part) ?: continue
                state = ChecklistGraph.close(state, part.id, evidence) ?: state
            }
        }
    }

    companion object {
        fun connect(parts: List<Part>, acceptance: Acceptance): ApplicationModules? {
            val byId = parts.associate { it.id to it.copy(inputs = it.inputs.toMap()) }
            val screen = byId["result"] ?: return null
            val check = byId["check"] ?: return null
            if (screen.output != Data.SCREEN || check.inputs["result"] != Data.SCREEN ||
                screen.inputs["logic"] != acceptance.value ||
                (screen.inputs["chart"] == Data.CHART) != acceptance.chart ||
                ("store" in check.inputs) != acceptance.store) return null
            if (parts.size != byId.size || byId["check"]?.output != Data.VERDICT ||
                byId["input"]?.inputs?.isEmpty() != true) return null
            for (part in parts) {
                if (part.id != "input" && part.inputs.isEmpty()) return null
                if (part.id != "check" && part.output == Data.VERDICT) return null
                if (part.inputs.any { (source, expected) -> byId[source]?.output != expected }) return null
            }
            val graph = ChecklistGraph.Graph(parts.map {
                val question = if (it.id == "input") acceptance.question else null
                val gate = if (question != null) ChecklistGraph.Gate.HUMAN else ChecklistGraph.Gate.TEST
                ChecklistGraph.Item(it.id, false, gate, it.inputs.keys.toList(), ask = question)
            })
            val ids = ChecklistGraph.design(graph) ?: return null
            val needed = mutableSetOf("check")
            for (id in ids.asReversed()) if (id in needed) needed += byId.getValue(id).inputs.keys
            if (needed != byId.keys) return null
            return ApplicationModules(ids.map { byId.getValue(it) }, graph, acceptance)
        }
    }
}
