package com.dark.gguf_lib

/**
 * Serializes native compute shared across the GGUF and audio libraries.
 * The lock is synchronous so callers hold it on the thread doing native work.
 */
object NativeComputeLock {
    private val monitor = Any()

    fun <T> run(block: () -> T): T = synchronized(monitor, block)
}
