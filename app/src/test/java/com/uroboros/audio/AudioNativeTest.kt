package com.uroboros.audio

import com.dark.gguf_lib.NativeComputeLock
import com.uroboros.audio.android.AudioNative
import com.uroboros.whisper_lib.WhisperEngine
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioNativeTest {

    @Test
    fun `whisper waits until gguf native compute releases the shared lock`() {
        val executor = Executors.newFixedThreadPool(2)
        val events = Collections.synchronizedList(mutableListOf<String>())
        val ggufEntered = CountDownLatch(1)
        val releaseGguf = CountDownLatch(1)
        val whisperAttempting = CountDownLatch(1)
        val whisperEntered = CountDownLatch(1)
        val whisperThread = AtomicReference<Thread>()

        try {
            val gguf = executor.submit {
                NativeComputeLock.run {
                    events += "gguf-enter"
                    ggufEntered.countDown()
                    check(releaseGguf.await(5, TimeUnit.SECONDS))
                    events += "gguf-exit"
                }
            }
            assertTrue(ggufEntered.await(5, TimeUnit.SECONDS))

            val reader = AudioNative.whisper(object : WhisperEngine("test.bin") {
                override val loaded: Boolean
                    get() {
                        events += "whisper-enter"
                        whisperEntered.countDown()
                        return true
                    }

                override fun transcribe(pcm: FloatArray): Words {
                    check(pcm.contentEquals(floatArrayOf(-0.25f, 0.5f)))
                    return Words("тест", 1)
                }
            })
            val whisper = executor.submit {
                whisperThread.set(Thread.currentThread())
                whisperAttempting.countDown()
                check(reader.transcribe(doubleArrayOf(-0.25, 0.5)).text == "тест")
            }
            assertTrue(whisperAttempting.await(5, TimeUnit.SECONDS))
            val blockedDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (whisperThread.get().state != Thread.State.BLOCKED &&
                System.nanoTime() < blockedDeadline
            ) {
                Thread.yield()
            }
            assertEquals(Thread.State.BLOCKED, whisperThread.get().state)
            releaseGguf.countDown()

            gguf.get(5, TimeUnit.SECONDS)
            whisper.get(5, TimeUnit.SECONDS)
            assertTrue(whisperEntered.await(5, TimeUnit.SECONDS))
            assertEquals(listOf("gguf-enter", "gguf-exit", "whisper-enter"), events)
        } finally {
            releaseGguf.countDown()
            executor.shutdownNow()
        }
    }
}
