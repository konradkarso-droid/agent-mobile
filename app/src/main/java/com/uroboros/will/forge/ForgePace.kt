package com.uroboros.will.forge

import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject

/**
 * Прогноз до конца успешного прогона по уже пройденному пути. Каждая
 * строка опыта — один прогон. Не переносим скорость проверки готового JAR
 * на сборку с нуля. Оставшееся время берём от той же точки в прошлых
 * прогонах, поэтому время генерации не умножается на число файлов.
 *
 * Сохраняются только вид работы, размер модуля, отпечаток загрузки, этапы,
 * длительности и расход в процентных пунктах. Другие приложения тоже
 * расходуют заряд. Это ориентир по телефону целиком, не допуск сторожа.
 */
internal class ForgePace(
    private val kind: String,
    private val model: () -> String?,
    private val clock: () -> Long,
    private val battery: () -> Int?,
    private val reserve: Int,
    read: () -> String,
    private val save: (String) -> Unit,
) {
    // Объявленные, не подобранные числа. Окно как у TaskTrajectory.
    // Для медианы берём три близких по уже затраченному времени прогона.
    private companion object {
        const val WINDOW = 32
        const val MIN = 3
    }

    private val history = try { JSONArray(read()) } catch (_: Exception) { null }
    private val identity = model()
    private val start = clock()
    private var waiting = 0L
    private var path = "start"
    private val points = JSONObject()
    private var previous = 0L
    private var valid = !identity.isNullOrBlank()
    private var unplugged = true
    private var lastCharge = 100
    private var initial: Long? = null
    var line = ""
        private set

    init { mark() }

    /** Только ошибки оценок, показанных до согласия. Два соседних
     * окна по три случая показывают направление, не доказывают улучшение. */
    fun estimate(): ForgeAdmission.Estimate {
        val errors = examples().mapNotNull { it.error }.takeLast(2 * MIN)
        val trend = if (errors.size < 2 * MIN) "" else {
            val medians = errors.chunked(MIN).map { time(it.sorted()[MIN / 2]) }
            "\nМедианная ошибка двух последних троек прогнозов · ${medians.first()} → ${medians.last()}"
        }
        return ForgeAdmission.Estimate(line + trend, initial, identity, kind)
    }

    /** Ожидание допуска в длительность не входит. Разряд во время паузы
     * от расхода задачи отделить не можем, такой пример для заряда пропускаем. */
    suspend fun admit(check: suspend () -> Boolean): Boolean {
        val before = clock()
        val charge = battery()
        val allowed = check()
        val delta = clock() - before
        if (delta < 0) valid = false else waiting += delta
        if (charge == null || battery() != charge) unplugged = false
        return allowed
    }

    fun compile(attempt: Int) = mark("/compile$attempt")
    fun part(reused: Boolean) = mark(if (reused) "/reuse" else "/build")

    private fun elapsed(): Long {
        val value = clock() - start - waiting
        if (value < previous || model() != identity) valid = false
        previous = value
        return value
    }

    private fun charge(): Int? {
        val value = battery()
        if (value == null || value !in 0..lastCharge) unplugged = false
        if (!unplugged) return null
        lastCharge = requireNotNull(value)
        return value
    }

    private data class Example(val elapsed: Long, val left: Long, val cost: Int?, val error: Long?)

    private fun examples(): List<Example> {
        val rows = history ?: return emptyList()
        return (maxOf(0, rows.length() - WINDOW) until rows.length()).mapNotNull { i ->
            val item = rows.optJSONObject(i) ?: return@mapNotNull null
            if (item.optString("kind") != kind || item.optString("model") != identity) return@mapNotNull null
            val point = item.optJSONObject("points")?.optJSONObject(path) ?: return@mapNotNull null
            val total = item.optLong("ms", -1)
            val then = point.optLong("ms", -1)
            if (then < 0 || total <= then) return@mapNotNull null
            val planned = item.optLong("planned", -1).takeIf { it > 0 }
            Example(then, total - then, point.optInt("cost", -1).takeIf { it in 0..100 },
                planned?.let { abs(it - total) })
        }
    }

    private fun time(ms: Long): String {
        val seconds = ms / 1000
        return when {
            ms == 0L -> "0 с"
            seconds == 0L -> "меньше секунды"
            seconds < 60 -> "$seconds с"
            else -> "${seconds / 60} мин ${seconds % 60} с"
        }
    }

    private fun mark(step: String = "") {
        path += step
        val spent = elapsed()
        val level = charge()
        points.put(path, JSONObject().put("ms", spent).put("level", level))
        val past = examples()
        line = when {
            history == null -> "Прогноз недоступен · история не прочиталась"
            !valid -> "Прогноз недоступен · нет сопоставимой загрузки или времени"
            past.size < MIN -> "Для прогноза похожих прогонов ${past.size}/$MIN"
            else -> {
                val nearest = past.asReversed().sortedBy { abs(it.elapsed - spent) }.take(MIN)
                val remaining = nearest.map { it.left }.sorted()[MIN / 2]
                if (step.isEmpty()) initial = remaining
                val costs = past.mapNotNull { it.cost }
                val risk = when {
                    level == null -> "нет непрерывного замера на батарее"
                    costs.size < MIN || costs.all { it == 0 } -> "расход заряда пока неизвестен"
                    level - costs.max() <= reserve -> "заряд может опуститься до порога $reserve% или ниже"
                    else -> "при таком расходе должно остаться больше $reserve% заряда"
                }
                val label = if (step.isEmpty()) "На работу" else "Осталось"
                "$label примерно ${time(remaining)} без ожидания допуска · $risk"
            }
        }
    }

    fun finish(success: Boolean, plan: ForgeAdmission.Estimate? = null): String {
        val duration = elapsed()
        val end = charge()
        val fact = if (valid) "Затрачено ${time(duration)} без ожидания допуска" else "Замер несопоставим"
        if (!success || !valid || duration <= 0L) return "$fact · в опыт не вошло"
        val expected = plan?.takeIf { it.kind == kind && it.model == identity }?.millis?.takeIf { it > 0 }
        val forecast = expected?.let {
            " · по плану ${time(it)} · ошибка ${time(abs(it - duration))}"
        }.orEmpty()
        val rows = history ?: return "$fact · история не прочиталась"
        for (key in points.keys()) {
            val point = points.getJSONObject(key)
            val level = point.remove("level") as? Int
            if (end != null && level != null) point.put("cost", level - end)
        }
        while (rows.length() >= WINDOW) rows.remove(0)
        rows.put(JSONObject().put("kind", kind).put("model", identity).put("ms", duration).put("points", points).put("planned", expected))
        return try {
            save(rows.toString())
            fact + forecast
        } catch (_: Exception) {
            "$fact$forecast · замер не сохранён"
        }
    }
}
