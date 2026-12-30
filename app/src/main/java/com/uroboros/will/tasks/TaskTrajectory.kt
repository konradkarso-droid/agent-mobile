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
 * Сопоставимость только при известном, одинаковом отпечатке загрузки до и
 * после действия (не проверка содержимого файла модели); потерянная запись
 * остаётся аномалией прибора, не исходом инструмента.
 * Окно объявлено, не подобрано замером: такой же порядок объёма, как TaskReview.
 */
internal object TaskTrajectory {
    private const val WINDOW = 32
    private const val TRACE = "trajectoryTrace"
    private const val ROUTE = "trajectoryRoute"
    private const val LOST_PENDING = "trajectoryLostPending"
    private const val MISSING_FINISH = "trajectoryMissingFinish"

    private fun increment(row: JSONObject, field: String) {
        row.put(field, row.optLong(field) + 1)
    }

    private fun rows(array: JSONArray?) = (0 until (array?.length() ?: 0))
        .mapNotNull { array?.optJSONObject(it) }

    private fun trace(row: JSONObject): JSONArray = row.optJSONArray(TRACE)
        ?: JSONArray().also { row.put(TRACE, it) }

    private fun outcome(entry: JSONObject): ActionTrajectory.Outcome? =
        ActionTrajectory.Outcome.entries.firstOrNull { it.name == entry.optString("actual") }

    private fun model(entry: JSONObject, key: String = "modelId") =
        entry.optString(key, "").takeIf { !entry.isNull(key) && it.isNotBlank() }

    // Неизвестный отпечаток и смена загрузки не являются сопоставимой выборкой.
    private fun history(row: JSONObject, modelId: String?) = rows(row.optJSONArray(TRACE)).mapNotNull { entry ->
        if (modelId == null || model(entry) != modelId || model(entry, "modelIdAfter") != modelId) null
        else outcome(entry)?.takeIf { it.measured }?.let { ActionTrajectory.Sample(entry.optString("tool"), it) }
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
        for (counter in listOf(LOST_PENDING, MISSING_FINISH)) row.put(counter, previous.optLong(counter))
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
    fun prepare(row: JSONObject, modelId: String?) {
        interrupt(row)
        val version = row.optInt("version")
        val plan = row.optJSONArray("plan") ?: return
        if (row.optJSONObject(ROUTE)?.optInt("version", -1) == version) return
        val completed = row.getJSONArray("results").length()
        val previous = history(row, modelId)
        val points = JSONArray()
        for (index in completed until plan.length()) {
            val tool = plan.getJSONObject(index).getString("tool")
            points.put(JSONObject().put("index", index).put("tool", tool)
                .put("forecast", ActionTrajectory.forecast(tool, previous).json()))
        }
        row.put(ROUTE, JSONObject().put("version", version).put("modelId", modelId ?: JSONObject.NULL).put("points", points))
    }

    // Номер попытки не является номером шага. Повторное чтение квитанции
    // не даёт разрешения ещё раз выполнить уже законченный шаг.
    fun alreadyFinished(row: JSONObject, index: Int): Boolean = rows(row.optJSONArray(TRACE)).any {
        it.optString("task") == row.optString("id") && it.optInt("version", -1) == row.optInt("version") &&
            it.optInt("index", -1) == index && outcome(it) in
            setOf(ActionTrajectory.Outcome.CONFIRMED, ActionTrajectory.Outcome.FALLBACK)
    }

    private fun shape(row: JSONObject) = rows(row.optJSONArray("plan")).joinToString("/") { it.optString("tool") }

    // Как в Кузнице, считаем от текущей границы до конца. Объявленный минимум
    // в три отдельных поручения даёт медиану, устойчивую к одному выбросу.
    // Это время работы шагов. Не угадываем срок ответа человека или выдачи Telegram.
    fun remainingMs(row: JSONObject): Long? {
        if (row.optString("state") != "work" || row.optBoolean("cooling")) return null
        val route = row.optJSONObject(ROUTE) ?: return null
        val identity = model(route)?.takeUnless { it == "no-model" } ?: return null
        if (route.optInt("version", -1) != row.optInt("version")) return null
        val start = row.optJSONArray("results")?.length() ?: return null
        val end = row.optJSONArray("plan")?.length() ?: return null
        if (start >= end) return null
        val pattern = shape(row)
        val entries = rows(row.optJSONArray(TRACE))
        if (entries.any {
                it.optString("task") == row.optString("id") && it.optInt("version") == row.optInt("version") &&
                    (model(it) != identity || (it.has("actual") && model(it, "modelIdAfter") != identity))
            }) return null
        val samples = entries.filter {
            it.optString("task") != row.optString("id") && it.optString("shape") == pattern &&
                it.optLong("ms") > 0 && model(it) == identity && model(it, "modelIdAfter") == identity &&
                outcome(it) == ActionTrajectory.Outcome.CONFIRMED
        }.groupBy { it.optString("task") }
        val times = samples.values.mapNotNull { run ->
            val tail = run.filter { it.optInt("index", -1) in start until end }
            if (tail.map { it.optInt("version") }.distinct().size != 1) return@mapNotNull null
            var total = 0L
            for (i in start until end) {
                val t = tail.singleOrNull { it.optInt("index") == i }?.optLong("ms") ?: return@mapNotNull null
                if (Long.MAX_VALUE - total < t) return@mapNotNull null
                total += t
            }
            total
        }.sorted()
        return if (times.size < 3) null else times[times.size / 2]
    }

    private fun queue(row: JSONObject): String {
        val pending = rows(row.optJSONArray("pending"))
        if (pending.isEmpty()) return ""
        val estimate = remainingMs(row)
        val timing = if (estimate == null) "срок пока неизвестен"
            else "от начала текущего шага около ${maxOf(1L, estimate / 1000)} с работы без пауз и доставки"
        return "\nВ очереди после текущего поручения: ${pending.size}, готовых планов ${pending.count { it.has("prepared") }} · $timing"
    }

    /** Записать уточнённую ставку ДО вызова. Сохраняет и первоначальную.
     * Ручное продолжение увеличивает version, каждый новый execute — attempts
     * до checkpoint. Это проверено на восстановлении, не новый счётчик. */
    fun begin(row: JSONObject, index: Int, tool: String, zone: String, modelReady: Boolean, modelId: String?): String {
        val version = row.optInt("version")
        val id = "${row.getString("id")}/$version/$index/${row.optInt("attempts")}"
        val events = trace(row)
        if (rows(events).any { it.optString("id") == id }) return id
        val initial = rows(row.optJSONObject(ROUTE)?.optJSONArray("points")).firstOrNull {
            it.optInt("index", -1) == index && it.optString("tool") == tool
        }?.optJSONObject("forecast")
        val prediction = ActionTrajectory.forecast(tool, history(row, modelId)).json()
        while (events.length() >= WINDOW) {
            if (events.optJSONObject(0)?.has("actual") == false) increment(row, LOST_PENDING)
            events.remove(0)
        }
        events.put(JSONObject().put("id", id).put("task", row.getString("id"))
            .put("version", version).put("index", index).put("tool", tool).put("shape", shape(row))
            .put("routeForecast", initial?.let { JSONObject(it.toString()) } ?: JSONObject.NULL)
            .put("forecast", prediction).put("zoneBefore", zone).put("modelReady", modelReady)
            .put("modelId", modelId ?: JSONObject.NULL))
        return id
    }

    /** Запись только существующего исхода; первое наблюдение нельзя перезаписать. */
    fun finish(row: JSONObject, id: String, actual: ActionTrajectory.Outcome, zone: String, modelId: String?,
               elapsedMs: Long? = null) {
        val entry = rows(row.optJSONArray(TRACE)).firstOrNull { it.optString("id") == id }
        if (entry == null) {
            increment(row, MISSING_FINISH)
            return
        }
        if (entry.has("actual")) return
        entry.put("actual", actual.name).put("zoneAfter", zone).put("modelIdAfter", modelId ?: JSONObject.NULL)
        if (elapsedMs != null && elapsedMs > 0 && actual == ActionTrajectory.Outcome.CONFIRMED &&
            entry.optString("zoneBefore") == zone && entry.optBoolean("modelReady") && model(entry) == modelId) {
            entry.put("ms", elapsedMs)
        }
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

    // У выдачи и передачи места одно условие. Пустая строка после
    // восстановления не закрывает шаг даже при правильной длине массива.
    fun complete(row: JSONObject): Boolean {
        val count = row.optJSONArray("plan")?.length() ?: return false
        val results = row.optJSONArray("results") ?: return false
        return count > 0 && count == results.length() &&
            (0 until count).all { results.optString(it).isNotBlank() && !results.isNull(it) }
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

    /** Сохраняем различие между первоначальным планом и ставкой перед
     * действием. Удачный последний шаг не стирает раннее расхождение.
     * Сравнение ограничено окном текущей редакции этого поручения. */
    private fun review(row: JSONObject, route: JSONObject?): String = buildString {
        val state = row.optString("state")
        if (state == "cancelled") return@buildString
        val task = row.optString("id")
        val version = row.optInt("version")
        val first = rows(row.optJSONArray(TRACE)).firstOrNull { event ->
            val actual = outcome(event)
            if (event.optString("task") != task || event.optInt("version", -1) != version ||
                actual?.measured != true) return@firstOrNull false
            val before = model(event) ?: return@firstOrNull false
            if (before != model(event, "modelIdAfter")) return@firstOrNull false
            val initial = route?.takeIf { model(it) == before }?.let { event.optJSONObject("routeForecast") }
            listOf(initial, event.optJSONObject("forecast")).any {
                ActionTrajectory.compare(forecast(it), actual) == ActionTrajectory.Comparison.DEVIATION
            }
        }
        first?.let {
            append("\nПервое расхождение в окне · шаг ${it.optInt("index") + 1} · ${it.optString("tool")} · ${outcomeName(outcome(it))}")
        }
        if (state !in setOf("ready", "sending", "done")) return@buildString
        val receipt = when {
            !complete(row) -> "не все результаты плана записаны"
            state == "ready" -> "результат сохранён, выдача ещё не подтверждена"
            state == "sending" -> "подтверждения Telegram нет, повторно не отправляю"
            row.has("bot") -> "Telegram принял результат, прочтение неизвестно"
            row.has("format") -> "файл подготовлен, сохранение владельцем не проверено"
            else -> "ответ сохранён в приложении"
        }
        append("\nВыдача · $receipt")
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
            append("прогноз до действий · загрузка ${model(route) ?: "неизвестна"}")
            points.forEach {
                append("\n${it.optInt("index") + 1}. ${it.optString("tool")}: ${predictionText(forecast(it.optJSONObject("forecast")))}")
            }
        }
        val entries = rows(row.optJSONArray(TRACE))
        val current = entries.filter {
            it.optString("task") == row.optString("id") && it.optInt("version") == row.optInt("version")
        }
        current.lastOrNull()?.let { last ->
            val prediction = forecast(last.optJSONObject("forecast"))
            val observed = outcome(last)
            val actual = observed?.let(::outcomeName) ?: "ещё нет"
            append("\nПоследняя точка ${last.optInt("index") + 1}: ${last.optString("tool")}")
            append("\nПеред действием: ${predictionText(prediction)}")
            append("\nУсловия: ${zoneName(last.optString("zoneBefore"))}, модель ${if (last.optBoolean("modelReady")) "готова" else "не готова"}")
            if (last.has("zoneAfter")) append(" → ${zoneName(last.optString("zoneAfter"))}")
            append("\nОтпечаток загрузки: ${model(last) ?: "неизвестен"}")
            if (last.has("modelIdAfter") && model(last) != model(last, "modelIdAfter"))
                append(" → ${model(last, "modelIdAfter") ?: "неизвестен"} (не учим)")
            append("\nФакт: $actual · ${comparisonText(ActionTrajectory.compare(prediction, observed))}")
        }
        val comparisons = entries.map { ActionTrajectory.compare(forecast(it.optJSONObject("forecast")), outcome(it)) }
        append("\nОкно диалога: ${entries.size}/$WINDOW · совпало ${comparisons.count { it == ActionTrajectory.Comparison.MATCH }}")
        append(" · разошлось ${comparisons.count { it == ActionTrajectory.Comparison.DEVIATION }}")
        append(" · без ставки ${comparisons.count { it == ActionTrajectory.Comparison.NO_FORECAST }}")
        append(" · не измерено ${comparisons.count { it == ActionTrajectory.Comparison.INTERRUPTED }}")
        append(" · ожидают ${comparisons.count { it == ActionTrajectory.Comparison.PENDING }}")
        append("\nНе учат из-за отпечатка: ${entries.count {
            outcome(it)?.measured == true && (model(it) == null || model(it) != model(it, "modelIdAfter"))
        }}")
        append(when (row.optString("planSource")) {
            "queue" -> "\nПлан подготовлен в очереди без модели."
            "local" -> "\nПлан составлен без модели."
            "wrapped" -> "\nФормат плана исправлен без повторной генерации."
            else -> ""
        })
        append(queue(row))
        append(review(row, route))
        TaskReview.feedback(row).takeIf { it.isNotEmpty() }?.let { append("\n$it") }
        append(anomalies(row))
    }

    private fun anomalies(row: JSONObject): String =
        "\nАномалии прибора: вытеснено без факта ${row.optLong(LOST_PENDING)} · факт без записи ${row.optLong(MISSING_FINISH)}"

    /** Только текущая точка и сверка; маршрут остаётся в «Подробно». */
    fun compact(row: JSONObject): String = buildString {
        val index = row.optJSONArray("results")?.length() ?: 0
        val route = row.optJSONObject(ROUTE)?.takeIf { it.optInt("version", -1) == row.optInt("version") }
        val point = rows(route?.optJSONArray("points")).firstOrNull { it.optInt("index", -1) == index }
        append("Траектория: ")
        if (row.optString("state") == "cancelled") append("поручение отменено")
        else if (route == null) append("не записана; жду план/допуск")
        else if (point == null) append("нет оставшихся шагов")
        else append("точка ${index + 1}: ${point.optString("tool")} — ${predictionText(forecast(point.optJSONObject("forecast")))}")
        append(queue(row))
        rows(row.optJSONArray(TRACE)).lastOrNull {
            it.optString("task") == row.optString("id") && it.optInt("version") == row.optInt("version")
        }?.let {
            val actual = outcome(it)
            append("\nПоследняя точка ${it.optInt("index") + 1}: ${actual?.let(::outcomeName) ?: "ещё нет"} · ")
            append(comparisonText(ActionTrajectory.compare(forecast(it.optJSONObject("forecast")), actual)))
        }
        append(review(row, route))
        TaskReview.feedback(row).takeIf { it.isNotEmpty() }?.let { append("\n$it") }
        if (row.optLong(LOST_PENDING) != 0L || row.optLong(MISSING_FINISH) != 0L) append(anomalies(row))
    }
}
