package com.uroboros.initiative

import com.uroboros.will.forge.ChecklistGraph

/**
 * Инициатива на доске владельца после события в Кузнице. Отдельно от
 * разговорного хода. Не запрашивает генерацию и не разрешает исполнение.
 */
internal object ForgeInitiative {
    data class Result(val step: String, val passed: Boolean, val observation: String)
    data class Step(val id: String, val title: String, val plan: String)

    /** Применяем свидетельства владельца только к местной копии списка.
     * Порядок задают зависимости заказа. Отказ не открывает зависимый шаг. */
    fun next(order: String, pending: List<String>, results: List<Result>, test: String?): Step? {
        var graph = ChecklistGraph.parse(order)
        val steps = requireNotNull(ChecklistGraph.design(graph)).filter { it in pending }
        require(steps.size == pending.size && results.size <= steps.size)
        for ((i, result) in results.withIndex()) {
            require(steps[i] == result.step && result.observation.isNotBlank())
            if (!result.passed) return null
            graph = requireNotNull(ChecklistGraph.close(graph, result.step, result.observation))
        }
        val id = steps.getOrNull(results.size) ?: return null
        val item = graph.byId.getValue(id)
        require(!item.closed && item.depends.all { graph.byId[it]?.closed == true })
        return when (item.gate) {
            ChecklistGraph.Gate.COMPILE -> Step(id, "Проверить сборку проекта",
                "Фрагмент собрался в Termux. Проверьте сборку проекта с этой правкой и укажите результат.")
            ChecklistGraph.Gate.CI -> Step(id, "Проверить CI", "Сверьте редакцию и итог прогона CI.")
            else -> when {
                id == "phone" -> Step(id, "Проверить на телефоне",
                    "Сверьте поведение этой версии на устройстве с условиями заказа.")
                test != null -> Step(id, "Проверить $test",
                    "Начните с $test и проверьте остальные условия заказа. Кузница эти тесты не запускала.")
                else -> Step(id, "Проверить поведение",
                    "Сравните полученный результат с ожидаемым на обычном и граничном входах.")
            }
        }
    }
}
