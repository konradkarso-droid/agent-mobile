package com.uroboros.audio

import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Мягкое ослабление постоянного фона перед единственным проходом TinyASR.
 * Детектор и AudioKind уже отработали на оригинале. Разделять говорящих
 * и отличать пение от речи этот фильтр не умеет.
 */
internal object SteadyNoise {
    private const val N = 512
    private const val HOP = N / 2
    private val window = DoubleArray(N) { sin(PI * (it + 0.5) / N) }

    // Объявленные ограничения цены и области применения. Не строим копию
    // длиннее минуты и не учим профиль на обрывке в несколько слогов.
    private const val MAX_SAMPLES = 60 * AudioKind.SAMPLE_RATE
    private const val MIN_SAMPLES = 2 * AudioKind.SAMPLE_RATE

    /** Оригинал при обходе, новая запись при очистке, null при остановке. */
    fun prepare(pcm: DoubleArray, allowed: () -> Boolean): DoubleArray? {
        if (!allowed()) return null
        if (pcm.size !in MIN_SAMPLES..MAX_SAMPLES) return pcm
        val frames = (pcm.size - N) / HOP + 1
        val power = DoubleArray(frames)
        for (frame in power.indices) {
            if (frame % 32 == 0 && !allowed()) return null
            val start = frame * HOP
            var sum = 0.0
            for (i in start until start + N) sum += pcm[i] * pcm[i]
            if (!sum.isFinite()) return pcm
            power[frame] = sum
        }
        // Тихая и громкая части (10-й и 90-й процентили) отличаются
        // максимум на 15 дБ. Границы выбраны для опыта из docs/audio.md.
        val sorted = power.sortedArray()
        val top = sorted[sorted.lastIndex * 9 / 10]
        if (top < N * 0.012 * 0.012 || sorted[sorted.lastIndex / 10] < top * 0.0316227766) return pcm

        val re = DoubleArray(N)
        val im = DoubleArray(N)
        fun spectrum(start: Int) {
            for (i in 0 until N) re[i] = pcm.getOrElse(start + i) { 0.0 } * window[i]
            im.fill(0.0)
            Dsp.fft(re, im)
        }
        val floor = DoubleArray(HOP + 1)
        var count = 0
        for (frame in power.indices) {
            if (frame % 32 == 0 && !allowed()) return null
            if (power[frame] > sorted[sorted.lastIndex / 5]) continue
            spectrum(frame * HOP)
            for (i in floor.indices) floor[i] += re[i] * re[i] + im[i] * im[i]
            count++
        }
        // Профиль из тихой пятой части. Ограничиваем ослабление шестью дБ
        // и сглаживаем соседние окна, чтобы не вырезать тихие согласные.
        for (i in floor.indices) floor[i] = 2.0 * floor[i] / count
        val output = DoubleArray(pcm.size)
        val gain = DoubleArray(floor.size)
        for (start in -HOP until pcm.size step HOP) {
            if (start % (HOP * 32) == 0 && !allowed()) return null
            spectrum(start)
            for (i in gain.indices) {
                val energy = re[i] * re[i] + im[i] * im[i]
                val next = sqrt(maxOf(0.25, 1.0 - floor[i] / maxOf(energy, 1e-12)))
                gain[i] = if (start < 0) next else 0.6 * next + 0.4 * gain[i]
            }
            // Обратное преобразование через сопряжение. Сумма квадратов
            // двух перекрывающихся синусных окон равна единице и на краях.
            for (i in 0 until N) {
                val factor = gain[minOf(i, N - i)]
                re[i] *= factor
                im[i] *= -factor
            }
            Dsp.fft(re, im)
            for (i in maxOf(0, -start) until minOf(N, pcm.size - start)) {
                output[start + i] += re[i] * window[i] / N
            }
        }
        for (i in output.indices) output[i] = output[i].coerceIn(-1.0, 1.0)
        return output
    }
}
