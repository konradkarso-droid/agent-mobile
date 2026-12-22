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
 * Сохраняются только вид работы, размер модуля, отпечаток загрузки, исход, этапы,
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
        const val MIN = ForgeAdmission.Estimate.MIN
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
    private var reserveRisk: Boolean? = null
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
        // До появления учёта отказов оставались одни успехи.
        // Эти старые измерения пригодны только для оценки времени.
        val outcomes = if (!valid) emptyList() else history?.let { rows ->
            (maxOf(0, rows.length() - WINDOW) until rows.length()).mapNotNull { i ->
                val row = rows.optJSONObject(i) ?: return@mapNotNull null
                if (row.optString("kind") == kind && row.optString("model") == identity)
                    row.opt("success") as? Boolean else null
            }
        }.orEmpty()
        val count = outcomes.count { it }
        val record = if (outcomes.isEmpty()) "" else " · успешных прогонов $count/${outcomes.size}"
        return ForgeAdmission.Estimate(line + record + trend, initial, identity, kind, reserveRisk, count, outcomes.size)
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
        return (0 until rows.length()).mapNotNull { i ->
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
                if (step.isEmpty() && level != null && costs.size >= MIN && costs.any { it > 0 })
                    reserveRisk = level - costs.max() <= reserve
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

    fun finish(success: Boolean, plan: ForgeAdmission.Estimate? = null, stop: ForgeRun.Stop? = null): String {
        val duration = elapsed()
        val end = charge()
        val fact = if (valid) "Затрачено ${time(duration)} без ожидания допуска" else "Замер несопоставим"
        if (!valid || duration <= 0L) return "$fact · в опыт не вошло"
        val rows = history ?: return "$fact · история не прочиталась"
        val row = JSONObject().put("kind", kind).put("model", identity).put("success", success)
        if (!success) {
            // Отказ среды, нехватка допуска и отмена ничего не говорят о решении.
            if (stop !in setOf(ForgeRun.Stop.SAMPLES, ForgeRun.Stop.GENERATION,
                    ForgeRun.Stop.LIMIT, ForgeRun.Stop.REPAIR_STOPPED)) return "$fact · в опыт не вошло"
            return store(rows, row, "$fact · учтён только неуспех прогона")
        }
        val expected = plan?.takeIf { it.kind == kind && it.model == identity }?.millis?.takeIf { it > 0 }
        val forecast = expected?.let {
            " · по плану ${time(it)} · ошибка ${time(abs(it - duration))}"
        }.orEmpty()
        for (key in points.keys()) {
            val point = points.getJSONObject(key)
            val level = point.remove("level") as? Int
            if (end != null && level != null) point.put("cost", level - end)
        }
        return store(rows, row.put("ms", duration).put("points", points).put("planned", expected), fact + forecast)
    }

    // Два окна в одной записи. Отказы не вытесняют последние успешные
    // измерения времени. Для доли успехов берутся последние WINDOW исходов.
    private fun store(rows: JSONArray, row: JSONObject, result: String): String {
        rows.put(row)
        var successes = 0
        val cutoff = rows.length() - WINDOW
        for (i in rows.length() - 1 downTo 0) {
            val timed = rows.optJSONObject(i)?.has("ms") == true
            if (timed) successes++
            if (i < cutoff && (!timed || successes > WINDOW)) rows.remove(i)
        }
        return try {
            save(rows.toString())
            result
        } catch (_: Exception) {
            "Замер не сохранён"
        }
    }
}
