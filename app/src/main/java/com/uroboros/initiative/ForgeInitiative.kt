package com.uroboros.initiative

import com.uroboros.will.forge.ChecklistGraph
import com.uroboros.will.forge.FileRepair
import com.uroboros.will.forge.ForgeRun
import com.uroboros.will.forge.IntChain
import com.uroboros.will.forge.IntExamples
import com.uroboros.will.forge.ForgeRepair
import com.uroboros.will.forge.StringExamples
import com.uroboros.will.forge.TaskExamples

/**
 * Инициатива на доске владельца после события в Кузнице. Отдельно от
 * разговорного хода. Не запрашивает генерацию и не разрешает исполнение.
 */
internal object ForgeInitiative {
    /** Если владелец уже задал порядок действий, можно проверить его на копии
     * дешевле запроса модели. Свободный текст не достраиваем по совпадениям. */
    fun explicitRepair(file: FileRepair, spec: IntExamples.Spec): String? {
        if (spec.examples.size < 2 || spec.controls.isEmpty()) return null
        val chain = IntChain.parse(spec.goal) ?: return null
        return file.apply(chain.program(), spec)
    }

    /** В разговор возвращается только решение. Диагностика, файлы и ответы
     * контрольной выборки остаются в Кузнице. Остановка не даёт нового допуска. */
    fun afterStop(stop: ForgeRun.Stop?, failedControl: Boolean = false): String = when (stop) {
        ForgeRun.Stop.COOLING -> "Сработала защита телефона. Повторить можно после остывания."
        ForgeRun.Stop.COMPILER -> "Не получил результат компиляции. Сначала стоит проверить доступ к Termux и его ответ."
        ForgeRun.Stop.NO_DIAGNOSTICS -> "Не распознал ответ компилятора. Сохранил его для разбора, менять код пока рано."
        ForgeRun.Stop.GATES -> "Не все условия запуска выполнены. Нужно сверить постановку и допуск."
        ForgeRun.Stop.SIZE -> "Достигнут предел размера. Можно выделить меньшую часть задачи."
        ForgeRun.Stop.GENERATION -> "Не получил пригодный черновик. Поможет пример входа и ожидаемого результата."
        ForgeRun.Stop.SAMPLES -> if (failedControl)
            "Примеры прошли, отдельная проверка не прошла. Нужен новый открытый пример, который уточнит правило."
            else "Проверка примеров не прошла. Стоит уточнить правило на одном спорном входе."
        ForgeRun.Stop.REPAIR_DISABLED -> "Автоматическая правка здесь отключена. Можно отдельно разобрать причину сбоя."
        ForgeRun.Stop.REPAIR_STOPPED -> "Не удалось подтвердить правку. Можно сузить задачу до одной функции и примера."
        ForgeRun.Stop.LIMIT -> "Попытки исчерпаны. Сначала стоит разобрать оставшуюся ошибку в последнем черновике."
        null -> "Работа прервана. Перед новым запуском нужно сверить задачу и исходник."
    }

    /** Вопрос выбирает встречный поиск. Здесь проверяем только возможность
     * добавить ответ. Занятый вход, включая контроль, второго вопроса не даёт. */
    fun clarification(report: ForgeRun.ForgeReport, task: String): String? {
        val probe = report.repairProbe ?: return null
        if (report.stop != ForgeRun.Stop.SAMPLES || report.refused.isNotEmpty() ||
            !report.compiled || !report.draftTested || report.attempts != 1 ||
            report.controlMatches != null || report.controlCount == 0 ||
            (report.exampleMatches ?: return null) >= report.exampleCount) return null
        val answer = if (probe.startsWith('«')) "«»" else "0"
        return probe.takeIf { addAnswer(task, probe, answer) != null }
    }

    fun addAnswer(task: String, probe: String, answer: String): String? {
        val spec = TaskExamples.parse(task) ?: return null
        val next = spec.prompt.removeSuffix(".").trimEnd() + ", $probe → $answer" +
            task.removePrefix(spec.prompt)
        if (!ForgeRepair.validTask(next)) return null
        val parsed = TaskExamples.parse(next) ?: return null
        if (parsed.count != spec.count + 1 || spec.controlCount == 0) return null
        val unchanged = when (spec) {
            is IntExamples.Spec -> parsed is IntExamples.Spec && parsed.controls == spec.controls
            is StringExamples.Spec -> parsed is StringExamples.Spec && parsed.controls == spec.controls
        }
        return next.takeIf { unchanged }
    }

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
