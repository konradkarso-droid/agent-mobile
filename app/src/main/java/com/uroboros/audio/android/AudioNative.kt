package com.uroboros.audio.android

/**
 * Очередь для нативных вызовов аудио: whisper и оба синтезатора используют
 * отдельные движки, но разделяют ограниченные ресурсы одного процесса.
 * Блок выполняется на потоке вызывающего; очередь не переносит работу на UI.
 */
object AudioNative {

    private val lock = Any()

    fun <T> run(block: () -> T): T = synchronized(lock) { block() }
}
