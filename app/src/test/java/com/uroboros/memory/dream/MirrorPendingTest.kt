package com.uroboros.memory.dream

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MirrorPendingTest {
    private val request = Mirror.Request.Ready("Окно открыто", 1, 2, setOf("окно"))
    private val window = MirrorPending()
    private val key = window.key(request, 5L)

    @Test fun restoreRequiresBothTheExactWindowAndUntouchedPrediction() = runBlocking {
        var stamp: String? = null
        fun restart() = MirrorPending({ stamp }, { stamp = it })
        restart().recorded(key, 7L, true)
        val saved = requireNotNull(stamp)
        assertTrue(saved.matches(Regex("7:[0-9a-f]{64}")))
        assertTrue(restart().waiting(key, 9L, true) { it == 7L })
        assertFalse(restart().waiting(key, 9L, true) { false })
        assertFalse(restart().waiting(key, 9L, false) { error("ручной запуск") })
        assertFalse(restart().waiting(window.key(request.copy(archiveIndex = 3), 5L), 9L, true) { true })
        for (bad in listOf("", "8:" + saved.substringAfter(':'), "7:мусор", saved + "0")) {
            stamp = bad
            assertFalse(restart().waiting(key, 9L, true) { error("испорченная отметка") })
        }
        stamp = saved
        restart().recorded(key, 8L, false)
        assertNull(stamp)
        val missing = MirrorPending({ error("нет доступа") }, { error("запись не удалась") })
        assertFalse(missing.waiting(key, 9L, true) { true })
        missing.recorded(key, 7L, true)
        assertTrue(missing.waiting(key, 9L, true) { true })
    }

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
