package com.uroboros.memory.dream

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MirrorPendingTest {
    private val request = Mirror.Request.Ready("Окно открыто", 1, 2, setOf("окно"))
    private val window = MirrorPending()
    private val key = window.key(request, 5L)

    @Test fun onlyAutomaticRepeatWhileWaitingPauses() = runBlocking {
        var reads = 0
        suspend fun pause(auto: Boolean, untouched: Boolean) =
            window.waiting(key, 9L, auto) { assertEquals(7L, it); reads++; untouched }
        assertFalse(pause(true, true))
        window.recorded(key, 7L, false)
        assertFalse(pause(true, true))
        window.recorded(key, 7L, true)
        assertFalse(pause(false, true))
        assertEquals(0, reads)
        assertTrue(pause(true, true))
        assertFalse(pause(true, false))
        assertEquals(2, reads)
    }

    @Test fun alteredSourceAndClockRollbackCannotSuppressGeneration() = runBlocking {
        window.recorded(key, 7L, true)
        for (next in listOf(window.key(request, 6L), window.key(request, null),
            window.key(request.copy(text = "Открыто окно"), 5L),
            window.key(request.copy(archiveIndex = 1), 5L),
            window.key(request.copy(excludedStems = setOf("сад")), 5L))) {
            assertFalse(window.waiting(next, 9L, true) { error("лишнее чтение") })
        }
        assertFalse(window.waiting(key, 6L, true) { true })
        assertFalse(MirrorPending().waiting(key, 9L, true) { true })
        assertFalse(window.waiting(key, 9L, true) { window.recorded(key, 8L, true); true })
    }
}
