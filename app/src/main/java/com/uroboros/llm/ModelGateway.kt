package com.uroboros.llm

import com.dark.gguf_lib.models.GenerationEvent
import com.uroboros.safety.HomeEvents.Work
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect

/**
 * Один запрос с явными ролями. Переходник платформы отвечает за допуск,
 * защиту и причину завершения именно этого вызова. Обрыв не отдаёт текст
 * вызывающему. Завершённый пустой ответ остаётся наблюдением модели.
 */
fun interface ModelGateway {
    suspend fun complete(
        messages: List<Pair<String, String>>,
        maxTokens: Int,
        liveRead: LiveReadOrder?,
        work: Work,
    ): ModelReply
}

/** Ночные проверки требуют воспроизводимой выдачи и привязки к загрузке. */
interface MemoryModel : ModelGateway {
    val loadFingerprint: String?
    suspend fun <T> withDeterministicSampling(block: suspend () -> T): T
}

sealed interface ModelReply {
    data class Completed(val text: String) : ModelReply
    data class Interrupted(val end: GenerationEnd, val reason: String) : ModelReply {
        init { require(end != GenerationEnd.COMPLETED) }
    }
}

/**
 * У потока GGUF два сигнала завершения. Сторож может подавить последнее
 * событие, поэтому одного конца потока недостаточно. Движок телефона
 * обслуживает один запрос за раз, его показания читаем сразу после сбора.
 */
internal suspend fun Flow<GenerationEvent>.collectModelReply(
    end: () -> GenerationEnd,
    report: () -> String,
): ModelReply {
    val text = StringBuilder()
    var failure: String? = null
    var done = false
    collect { event ->
        when {
            done -> failure = "После завершения ответа поступило ещё одно событие"
            event is GenerationEvent.Error -> if (failure == null) failure = event.message
            event is GenerationEvent.Token -> text.append(event.text)
            event == GenerationEvent.Done -> done = true
        }
    }
    currentCoroutineContext().ensureActive()
    val result = end()
    if (result != GenerationEnd.COMPLETED) return ModelReply.Interrupted(result, failure ?: report())
    failure?.let { return ModelReply.Interrupted(GenerationEnd.ENGINE_ERROR, it) }
    if (!done) return ModelReply.Interrupted(GenerationEnd.UNEXPLAINED, "Нет подтверждения завершения ответа")
    return ModelReply.Completed(text.toString())
}
