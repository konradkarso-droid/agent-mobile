package com.uroboros.audio.android

import com.dark.gguf_lib.NativeComputeLock

/**
 * Общий замок для GGUF compute и Whisper, использующих общий нативный backend.
 * Синтез речи намеренно не входит в этот замок.
 */
object AudioNative {

    fun <T> run(block: () -> T): T = NativeComputeLock.run(block)
}
