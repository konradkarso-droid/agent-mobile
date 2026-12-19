package com.uroboros.will.tasks

import com.uroboros.will.ActionTrajectory
import org.json.JSONArray
import org.json.JSONObject

/**
 * Шов ChatTasks: прогноз маршрута и его снимок перед действием хранятся
 * рядом с существующим планом, не в ленте и не в смешанных событиях TaskReview.
 * Пишет только номера, инструмент, условия и исходы; не хранит текст задачи.
 * При обрыве между записью ставки и результатом — нет наблюдения.
 * Не подтверждает доставку, корректность текста и причины отказа судьи.
 * Окно объявлено, не подобрано замером: такой же порядок объёма, как TaskReview.
 */
internal object TaskTrajectory {
    private const val WINDOW = 32
    private const val TRACE = "trajectoryTrace"
    private const val ROUTE = "trajectoryRoute"

    private fun rows(array: JSONArray?) = (0 until (array?.length() ?: 0))
        .mapNotNull { array?.optJSONObject(it) }

    private fun trace(row: JSONObject): JSONArray = row.optJSONArray(TRACE)
        ?: JSONArray().also { row.put(TRACE, it) }

    private fun outcome(entry: JSONObject): ActionTrajectory.Outcome? =
        ActionTrajectory.Outcome.entries.firstOrNull { it.name == entry.optString("actual") }

    private fun history(row: JSONObject) = rows(row.optJSONArray(TRACE)).mapNotNull { entry ->
        outcome(entry)?.takeIf { it.measured }?.let { ActionTrajectory.Sample(entry.optString("tool"), it) }
    }

    private fun ActionTrajectory.Forecast.json(): JSONObject = JSONObject()
        .put("confirmed", confirmed).put("fallback", fallback).put("unconfirmed", unconfirmed)

    private fun forecast(json: JSONObject?) = ActionTrajectory.Forecast(
        json?.optInt("confirmed")?.coerceAtLeast(0) ?: 0,
        json?.optInt("fallback")?.coerceAtLeast(0) ?: 0,
        json?.optInt("unconfirmed")?.coerceAtLeast(0) ?: 0,
    )

    /** При смене задачи сохраняется окно только этого диалога, без переноса маршрута. */
    fun inherit(previous: JSONObject?, row: JSONObject) {
        val history = previous?.optJSONArray(TRACE) ?: return
        val copy = JSONArray()
        rows(history).takeLast(WINDOW).forEach { copy.put(JSONObject(it.toString())) }
        row.put(TRACE, copy)
        interrupt(row)
    }

    /** Старый незавершённый вызов не становится обучающим примером. */
    fun interrupt(row: JSONObject) {
        rows(row.optJSONArray(TRACE)).filter { !it.has("actual") }.forEach {
            it.put("actual", ActionTrajectory.Outcome.INTERRUPTED.name)
        }
    }

    /** Все оставшиеся отскоки записываются до первого из них; повтор того же
     * плана после перезапуска не пересчитывает первоначальный прогноз. */
    fun prepare(row: JSONObject) {
        interrupt(row)
        val version = row.optInt("version")
        val plan = row.optJSONArray("plan") ?: return
        if (row.optJSONObject(ROUTE)?.optInt("version", -1) == version) return
        val completed = row.getJSONArray("results").length()
        val previous = history(row)
        val points = JSONArray()
        for (index in completed until plan.length()) {
            val tool = plan.getJSONObject(index).getString("tool")
            points.put(JSONObject().put("index", index).put("tool", tool)
                .put("forecast", ActionTrajectory.forecast(tool, previous).json()))
        }
        row.put(ROUTE, JSONObject().put("version", version).put("points", points))
    }

    /** Записать уточнённую ставку ДО вызова. Сохраняет и первоначальную.
     * Номер попытки берётся из существующего сохранённого состояния ChatTasks. */
    fun begin(row: JSONObject, index: Int, tool: String, zone: String, modelReady: Boolean): String {
        val version = row.optInt("version")
        val id = "${row.getString("id")}/$version/$index/${row.optInt("attempts")}"
        val events = trace(row)
        if (rows(events).any { it.optString("id") == id }) return id
        val initial = rows(row.optJSONObject(ROUTE)?.optJSONArray("points")).firstOrNull {
            it.optInt("index", -1) == index && it.optString("tool") == tool
        }?.optJSONObject("forecast")
        val prediction = ActionTrajectory.forecast(tool, history(row)).json()
        while (events.length() >= WINDOW) events.remove(0)
        events.put(JSONObject().put("id", id).put("task", row.getString("id"))
            .put("version", version).put("index", index).put("tool", tool)
            .put("routeForecast", initial?.let { JSONObject(it.toString()) } ?: JSONObject.NULL)
            .put("forecast", prediction).put("zoneBefore", zone).put("modelReady", modelReady))
        return id
    }

    /** Запись только существующего исхода; первое наблюдение нельзя перезаписать. */
    fun finish(row: JSONObject, id: String, actual: ActionTrajectory.Outcome, zone: String) {
        val entry = rows(row.optJSONArray(TRACE)).firstOrNull { it.optString("id") == id } ?: return
        if (!entry.has("actual")) entry.put("actual", actual.name).put("zoneAfter", zone)
    }

    private fun outcomeName(outcome: ActionTrajectory.Outcome?) = when (outcome) {
        ActionTrajectory.Outcome.CONFIRMED -> "подтверждён"
        ActionTrajectory.Outcome.FALLBACK -> "переход без местного ответа"
        ActionTrajectory.Outcome.UNCONFIRMED -> "не подтверждён"
        ActionTrajectory.Outcome.INTERRUPTED -> "не измерен (прерван)"
        null -> "неизвестно"
    }

    private fun zoneName(zone: String): String = when (zone) {
        "COMFORT" -> "норма"
        "WARNING" -> "предупреждение"
        "FATIGUE" -> "усталость"
        "CRITICAL" -> "критическая"
        else -> "неизвестная зона ($zone)"
    }

    private fun predictionText(forecast: ActionTrajectory.Forecast): String =
        "${outcomeName(forecast.expected)} (наблюдений ${forecast.count}: " +
            "подтв. ${forecast.confirmed}, переходов ${forecast.fallback}, не подтв. ${forecast.unconfirmed})"

    private fun comparisonText(comparison: ActionTrajectory.Comparison) = when (comparison) {
        ActionTrajectory.Comparison.PENDING -> "жду факт"
        ActionTrajectory.Comparison.INTERRUPTED -> "не измерен"
        ActionTrajectory.Comparison.NO_FORECAST -> "не было ставки"
        ActionTrajectory.Comparison.MATCH -> "совпало"
        ActionTrajectory.Comparison.DEVIATION -> "разошлось"
    }

    /** Самостоятельная строка прибора. Текст ответа и результаты не изменяются. */
    fun summary(row: JSONObject): String = buildString {
        val route = row.optJSONObject(ROUTE)?.takeIf { it.optInt("version", -1) == row.optInt("version") }
        val points = rows(route?.optJSONArray("points"))
        append("Траектория: ")
        if (row.optString("state") == "cancelled") append("поручение отменено")
        else if (route == null) append("не записана; жду план/допуск")
        else if (points.isEmpty()) append("нет оставшихся шагов")
        else {
            append("прогноз до действий")
            points.forEach {
                append("\n${it.optInt("index") + 1}. ${it.optString("tool")}: ${predictionText(forecast(it.optJSONObject("forecast")))}")
            }
        }
        val entries = rows(row.optJSONArray(TRACE))
        val current = entries.filter { it.optString("task") == row.optString("id") }
        current.lastOrNull()?.let { last ->
            val prediction = forecast(last.optJSONObject("forecast"))
            val observed = outcome(last)
            val actual = observed?.let(::outcomeName) ?: "ещё нет"
            append("\nПоследняя точка ${last.optInt("index") + 1}: ${last.optString("tool")}")
            append("\nПеред действием: ${predictionText(prediction)}")
            append("\nУсловия: ${zoneName(last.optString("zoneBefore"))}, модель ${if (last.optBoolean("modelReady")) "готова" else "не готова"}")
            if (last.has("zoneAfter")) append(" → ${zoneName(last.optString("zoneAfter"))}")
            append("\nФакт: $actual · ${comparisonText(ActionTrajectory.compare(prediction, observed))}")
        }
        val comparisons = entries.map { ActionTrajectory.compare(forecast(it.optJSONObject("forecast")), outcome(it)) }
        append("\nОкно диалога: ${entries.size}/$WINDOW · совпало ${comparisons.count { it == ActionTrajectory.Comparison.MATCH }}")
        append(" · разошлось ${comparisons.count { it == ActionTrajectory.Comparison.DEVIATION }}")
        append(" · без ставки ${comparisons.count { it == ActionTrajectory.Comparison.NO_FORECAST }}")
        append(" · не измерено ${comparisons.count { it == ActionTrajectory.Comparison.INTERRUPTED }}")
        append(" · ожидают ${comparisons.count { it == ActionTrajectory.Comparison.PENDING }}")
    }
}
