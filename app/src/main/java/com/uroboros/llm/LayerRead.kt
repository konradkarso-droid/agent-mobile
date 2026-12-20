package com.uroboros.llm

// Типы, в которых движок отдаёт результат чтения слоя. Лежат отдельно от
// LlmEngine: на них опираются файлы мозга, а сам движок привязан к телефону.

/** Итог чтения слоя модели ([LlmEngine.readLayerMean]). */
sealed class LayerRead {
    /** Прочитано: среднее выхода слоя по токенам отрезка. */
    class Read(val mean: FloatArray) : LayerRead()

    /** Не читалось: сторож велел остановиться ещё до чтения. */
    data class Stopped(val end: GenerationEnd) : LayerRead()

    /** Движок не прочитал; [why] — его слова. */
    data class Failed(val why: String) : LayerRead()
}

/**
 * Задание живого отвода слоя на одну генерацию разговора: сложить выход слоя
 * [layer] по токенам [segment] — конца реплики собеседника, — пока движок
 * обсчитывает запрос. Ответ от этого не меняется. Что это и чего не умеет — у
 * `state_read.h` («ЖИВОЙ ОТВОД») в нативной части; итог — [LlmEngine.liveReadFor].
 */
data class LiveReadOrder(val layer: Int, val segment: String, val outputTokens: Int = 0) {
    // Только для ремонта. Входное окно и первые N токенов выдачи взаимоисключающие.
    fun accepts(conversation: Boolean): Boolean = if (outputTokens > 0) !conversation else conversation

    init { require(outputTokens == 0 || (segment.isEmpty() && outputTokens in 1..64 && layer >= 0)) }
}
