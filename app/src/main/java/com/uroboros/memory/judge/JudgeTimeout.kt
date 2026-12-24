package com.uroboros.memory.judge

enum class JudgeStage(val label: String) {
    DIRECT("прямой судья"),
    PRINTED("печатный судья"),
}

/**
 * Пара остаётся у человека после второй отсечки. Его решение хранится отдельно
 * от вердиктов модели.
 *
 * Слой: домен мозга (L3, объявлен в MAP audit.yml), без Android-зависимостей.
 * Строка таблицы judge_timeouts — [JudgeTimeoutRow] (L0, составной ключ
 * firstId+secondId). Мозг ([JudgeRun]) конструирует только этот домен; перевод
 * в строку и чтение таблицы делает [JudgeTimeoutDao] (L0): Room собирает домен
 * из SELECT * по именам колонок.
 */
data class JudgeTimeout(
    val firstId: Long,
    val secondId: Long,
    val stage: JudgeStage,
    val lastAt: Long,
    val repeated: Boolean = false,
    val humanDispute: Boolean? = null,
)

data class JudgePairIds(val firstId: Long, val secondId: Long)

/** Обезличенный замер одного обращения, которое остановил сторож. */
data class JudgeCpuPause(val stage: JudgeStage, val elapsedMs: Long, val cpuMs: Long)

/**
 * Один прибор на последовательный прогон. Каждое направление пары начинает
 * свой отсчёт. Общий журнал простоев не знает, какой вызов тогда шёл.
 * Считаем все потоки процесса, поэтому работа соседей может скрыть простой.
 * Малое время CPU само по себе не говорит, почему процесс ждал.
 */
internal class JudgeCallMeter(
    private val limitMs: Long,
    private val sample: () -> Reading?,
) {
    data class Reading(val elapsedMs: Long, val cpuMs: Long)

    private var start: Pair<JudgeStage, Reading>? = null

    fun begin(stage: JudgeStage) {
        start = read()?.let { stage to it }
    }

    /** Второе показание нужно только при отсечке конкретной пары по времени. */
    fun takePause(stage: JudgeStage): JudgeCpuPause? {
        val first = start
        start = null
        if (first == null || first.first != stage) return null
        val end = read() ?: return null
        val elapsed = end.elapsedMs - first.second.elapsedMs
        val cpu = end.cpuMs - first.second.cpuMs
        // Объявленная граница, не подобранная. Даже при позднем пробуждении
        // берём десятую часть лимита, чтобы долгий расчёт не стал простоем.
        if (elapsed < limitMs || cpu !in 0L until limitMs / 10) return null
        return JudgeCpuPause(stage, elapsed, cpu)
    }

    private fun read(): Reading? = try {
        sample()?.takeIf { it.elapsedMs >= 0 && it.cpuMs > 0 }
    } catch (e: java.util.concurrent.CancellationException) {
        throw e
    } catch (_: RuntimeException) {
        null
    }
}
