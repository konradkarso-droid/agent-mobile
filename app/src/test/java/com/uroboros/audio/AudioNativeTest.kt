package com.uroboros.audio

import com.uroboros.audio.android.AudioNative
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class AudioNativeTest {

    @Test
    fun `suspending generation holds the shared lock until it releases`() = runBlocking {
        val events = mutableListOf<String>()
        val acquired = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val generation = launch(Dispatchers.Default) {
            AudioNative.runSuspending {
                events += "generation-acquired"
                acquired.complete(Unit)
                release.await()
                events += "generation-released"
            }
        }
        acquired.await()

        val asrStarted = CompletableDeferred<Unit>()
        val asr = async(Dispatchers.IO) {
            asrStarted.complete(Unit)
            AudioNative.run { events += "asr-acquired" }
        }
        asrStarted.await()
        try {
            delay(50)
            assertFalse(asr.isCompleted)
        } finally {
            release.complete(Unit)
        }
        generation.join()
        asr.await()
        assertEquals(
            listOf("generation-acquired", "generation-released", "asr-acquired"),
            events,
        )
    }
}
