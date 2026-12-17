package com.uroboros.audio

/**
 * Хвост записи в −1..1: только последние [samples] отсчётов, не вся запись.
 * Чистая логика: чанки PCM16 на входе, DoubleArray хвоста на выходе.
 *
 * ЗАЧЕМ. Голосовое прерывание судит о речи по окну ~1.2 с, но раньше
 * MicRecorder.soFar пересобирал ВСЮ запись в DoubleArray на каждый тик
 * (300 мс): минуты речи = десятки МБ мусора в секунду → Java-heap OOM
 * (кома «сбой (исключение в коде)», RSS 5.4 ГБ). Выделение ограничено
 * окном; проход по чанкам дешёвый (без аллокаций на пропущенных).
 */
object PcmTail {

    /** Всего отсчётов в чанках. */
    fun total(chunks: List<ShortArray>): Int = chunks.sumOf { it.size }

    /** Последние [samples] отсчётов в −1..1; если меньше — все. */
    fun tail(chunks: List<ShortArray>, samples: Int): DoubleArray {
        val take = minOf(samples, total(chunks))
        val skip = total(chunks) - take
        val out = DoubleArray(take)
        var pos = 0
        var seen = 0
        for (c in chunks) for (s in c) {
            if (seen >= skip) out[pos++] = s / 32768.0
            seen++
        }
        return out
    }
}
