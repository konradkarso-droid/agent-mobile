package com.uroboros.audio.android

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Один процессный замок для тяжёлых нативных движков: GGUF, whisper и голоса.
 * Генерация GGUF удерживает его до конца потока; синхронные JNI-обёртки
 * сохраняют поток вызывающей стороны и должны вызываться не с главного.
 */
object AudioNative {

    private val lock = Mutex()

    fun <T> run(block: () -> T): T = runBlocking {
        lock.withLock { block() }
    }

    suspend fun <T> runSuspending(block: suspend () -> T): T {
        lock.lock()
        try {
            return block()
        } finally {
            lock.unlock()
        }
    }

    fun <T> serialized(source: Flow<T>): Flow<T> = flow {
        runSuspending { source.collect { emit(it) } }
    }
}
