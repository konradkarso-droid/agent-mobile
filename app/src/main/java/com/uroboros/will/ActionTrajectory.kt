package com.uroboros.will

/**
 * Чистый L1: ставка до действия, наблюдение после. Не план, не ворота,
 * не суд качества и не политика повторов. Источник сопоставимых наблюдений
 * передаёт шов; здесь нет модели, часов, ФС, Android или TOTE.
 *
 * Первый прогноз — частота исходов того же инструмента, не калиброванная
 * вероятность и не причинная модель. При равенстве или отсутствии фактов
 * ставки нет. Прерванное действие не даёт образца неудачи. Не меняет план.
 */
object ActionTrajectory {
    enum class Outcome {
        CONFIRMED, FALLBACK, UNCONFIRMED, INTERRUPTED;
        val measured get() = this != INTERRUPTED
    }

    data class Sample(val tool: String, val outcome: Outcome)

    /** Неизменяемый снимок наблюдений, существовавших до действия. */
    data class Forecast(val confirmed: Int = 0, val fallback: Int = 0, val unconfirmed: Int = 0) {
        init { require(confirmed >= 0 && fallback >= 0 && unconfirmed >= 0) }
        val count get() = confirmed + fallback + unconfirmed
        val expected: Outcome?
            get() {
                val counts = listOf(Outcome.CONFIRMED to confirmed, Outcome.FALLBACK to fallback,
                    Outcome.UNCONFIRMED to unconfirmed)
                val max = counts.maxOf { it.second }
                return counts.singleOrNull { it.second == max && max > 0 }?.first
            }
    }

    enum class Comparison { PENDING, INTERRUPTED, NO_FORECAST, MATCH, DEVIATION }

    fun forecast(tool: String, history: Iterable<Sample>): Forecast {
        var confirmed = 0
        var fallback = 0
        var unconfirmed = 0
        for (sample in history) if (sample.tool == tool) when (sample.outcome) {
            Outcome.CONFIRMED -> confirmed++
            Outcome.FALLBACK -> fallback++
            Outcome.UNCONFIRMED -> unconfirmed++
            Outcome.INTERRUPTED -> Unit
        }
        return Forecast(confirmed, fallback, unconfirmed)
    }

    fun compare(forecast: Forecast, actual: Outcome?): Comparison = when {
        actual == null -> Comparison.PENDING
        !actual.measured -> Comparison.INTERRUPTED
        forecast.expected == null -> Comparison.NO_FORECAST
        actual == forecast.expected -> Comparison.MATCH
        else -> Comparison.DEVIATION
    }
}
