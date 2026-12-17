package com.uroboros.audio.android

import com.dark.gguf_lib.NativeComputeLock

/**
 * Один процессный замок для тяжёлых нативных движков: GGUF, whisper и голоса.
 * GGUF держит его на IO-потоке вокруг JNI compute; синхронные JNI-обёртки
 * сохраняют поток вызывающей стороны и должны вызываться не с главного.
 */
object AudioNative {

    fun <T> run(block: () -> T): T = NativeComputeLock.run(block)
}
