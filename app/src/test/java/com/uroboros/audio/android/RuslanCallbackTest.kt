package com.uroboros.audio.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RuslanCallbackTest {
    @Test
    fun `вход с точной сигнатурой JNI продолжает фразу и принимает отмену`() {
        var stop = false
        val callback = RuslanCallback { stop }
        val method = callback.javaClass.getMethod("invoke", FloatArray::class.java)
        assertEquals(Int::class.javaObjectType, method.returnType)
        assertEquals(1, method.invoke(callback, floatArrayOf(0f)))
        assertFalse(callback.aborted)
        stop = true
        assertEquals(0, method.invoke(callback, floatArrayOf()))
        assertTrue(callback.aborted)
    }

    @Test
    fun `отмена не возобновляет старую фразу и не затрагивает следующую`() {
        var stop = true
        val first = RuslanCallback { stop }
        assertEquals(0, first(floatArrayOf()))
        stop = false
        assertEquals(0, first(floatArrayOf()))
        assertEquals(1, RuslanCallback { stop }(floatArrayOf()))
    }
}
