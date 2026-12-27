package com.uroboros.audio.android

import com.dark.gguf_lib.NativeComputeLock
import com.uroboros.audio.WhisperAsr
import com.uroboros.whisper_lib.WhisperEngine

/**
 * Общий замок для GGUF compute и Whisper, использующих общий нативный backend.
 * Синтез речи намеренно не входит в этот замок.
 */
object AudioNative {

    fun <T> run(block: () -> T): T = NativeComputeLock.run(block)

    /** Состояние, результат и причина ошибки снимаются под одним замком с GGUF. */
    fun whisper(engine: WhisperEngine) = WhisperAsr { pcm ->
        run {
            if (!engine.loaded) return@run WhisperAsr.Failure(
                engine.engineName, engine.lastError ?: "модель слов не открыта",
            )
            val words = engine.transcribe(FloatArray(pcm.size) { pcm[it].toFloat() })
                ?: return@run WhisperAsr.Failure(engine.engineName, engine.lastError ?: "распознавание не удалось")
            WhisperAsr.Words(engine.engineName, words.text, words.segments, words.dropped, words.spentMs, words.vadMs)
        }
    }
}
