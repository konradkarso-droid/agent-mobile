package com.uroboros.audio

import kotlin.math.roundToInt

/**
 * Линейный подъём PCM моно с 22 050 до 48 000 Гц для Opus-кодека.
 * Частоты объявлены контрактом, не подбираются по замеру.
 */
object Resample {

    const val SOURCE_RATE = 22050
    const val TARGET_RATE = 48000

    fun to48k(samples: FloatArray): FloatArray {
        if (samples.isEmpty()) return FloatArray(0)
        val size = (samples.size.toLong() * TARGET_RATE / SOURCE_RATE.toDouble())
            .roundToInt()
        require(size > 0) { "ресемплер не получил отсчётов" }
        return FloatArray(size) { i ->
            val position = i.toDouble() * SOURCE_RATE / TARGET_RATE
            val left = position.toInt().coerceAtMost(samples.lastIndex)
            val right = minOf(left + 1, samples.lastIndex)
            val fraction = (position - left).toFloat()
            samples[left] + (samples[right] - samples[left]) * fraction
        }
    }
}
