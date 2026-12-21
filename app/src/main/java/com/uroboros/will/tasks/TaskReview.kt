package com.uroboros.will.tasks

import org.json.JSONArray
import org.json.JSONObject

/** Память о ходе работы одного диалога. Без реплик и выдержек. Отпечаток загрузки нужен для сопоставимости. */
internal object TaskReview {
    // Объявленная длина окна: старые ошибки не должны бессрочно задавать поведение.
    const val WINDOW = 32

    // Модель получает одну краткую памятку и максимум одну подсказку по наблюдениям.
    const val CHECK = "1. Какой результат просит человек? 2. Что уже известно из памяти и обещаний? " +
        "3. Какое действие доступно и оправдывает цену? 4. Если видишь развилку, можно ли совместить варианты или найти третий? " +
        "5. Чем подтвердить пункт? 6. При каком пробеле уточнить или остановиться? " +
        "7. Какую прошлую ошибку стоит проверить здесь?"

    private val advice = mapOf(
        "plan" to "Сократи план и проверь формат и доступные действия.",
        "memory" to "Уточни предмет воспоминания, если нет подходящей записи.",
        "web" to "Проверь, есть ли читаемый источник по теме.",
        "write" to "Укажи конкретный текст, который должен получиться.",
    )
    private fun known(model: String?) = !model.isNullOrBlank() && model != "no-model"

    fun record(events: JSONArray, id: String, tool: String, outcome: String,
               task: String, model: String?, suggested: String? = null) {
        if ((0 until events.length()).any { events.getJSONObject(it).getString("id") == id }) return
        while (events.length() >= WINDOW) events.remove(0)
        val event = JSONObject().put("id", id).put("tool", tool).put("outcome", outcome).put("task", task)
        if (known(model)) event.put("model", model)
        if (tool == "plan" && suggested in advice) event.put("suggested", suggested)
        events.put(event)
    }

    private fun rows(events: JSONArray) = (0 until events.length()).mapNotNull { events.optJSONObject(it) }

    /** Последний измеренный исход инструмента в каждом поручении.
     * Ремонт или возобновление того же задания не дают второго голоса.
     * После подсказки ждём два новых поручения. Старые события без
     * отпечатка остаются в истории, но не направляют другую загрузку. */
    fun select(events: JSONArray, current: String, model: String?, web: Boolean): String? {
        if (!known(model)) return null
        val all = rows(events)
        if (all.any { it.optString("task") == current && it.has("suggested") }) return null
        val recent = all.asReversed().filter {
            val task = it.optString("task")
            task.isNotBlank() && task != current && it.optString("model") == model
        }
        // Граница — всё поручение, в план которого ушла подсказка, включая его повторы.
        val used = recent.filter { it.optString("tool") == "plan" && it.has("suggested") }
        val candidates = recent.map { it.optString("tool") }.distinct()
        return candidates.firstOrNull { tool ->
            if (tool !in advice || (tool == "web" && !web)) return@firstOrNull false
            val stop = used.firstOrNull { it.optString("suggested") == tool }?.optString("task")
            val observations = recent.asSequence().takeWhile { it.optString("task") != stop }
                .filter { it.optString("tool") == tool && it.optString("outcome") in setOf("ok", "missing") }
                .distinctBy { it.optString("task") }.take(2).toList()
            observations.size == 2 && observations.all { it.optString("outcome") == "missing" }
        }
    }

    fun hint(tool: String?): String = advice[tool]?.let {
        "В двух последних сопоставимых поручениях $tool без результата. $it"
    }.orEmpty()

    /** Передача совета в запрос не означает, что модель его применила.
     * Для сверки требуются событие плана и итог именно указанного шага. */
    fun feedback(row: JSONObject): String {
        val events = row.optJSONArray("events") ?: return ""
        val here = rows(events).filter { it.optString("task") == row.optString("id") }
        val index = here.indexOfLast { it.optString("tool") == "plan" }
        if (index < 0) return ""
        val plan = here[index]
        val tool = plan.optString("suggested").takeIf { it in advice } ?: return ""
        val model = plan.optString("model")
        val item = here.drop(index).lastOrNull { it.optString("tool") == tool }
        val result = when {
            !known(model) || item == null || item.optString("model") != model -> "нет сопоставимого исхода"
            item.optString("outcome") == "ok" -> "шаг дал результат"
            item.optString("outcome") == "missing" -> "шаг без результата"
            else -> "нет сопоставимого исхода"
        }
        return "Подсказка при планировании · $tool · $result. Влияние подсказки не установлено."
    }
}
