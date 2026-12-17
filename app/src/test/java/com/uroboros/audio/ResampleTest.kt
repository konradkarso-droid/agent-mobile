package com.uroboros.audio

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ResampleTest {

    @Test
    fun `длина держит отношение частот`() {
        val output = Resample.to48k(FloatArray(Resample.SOURCE_RATE))
        assertEquals(Resample.TARGET_RATE, output.size)
    }

    @Test
    fun `постоянная составляющая сохраняется`() {
        val output = Resample.to48k(FloatArray(Resample.SOURCE_RATE) { 0.25f })
        assertTrue(output.all { kotlin.math.abs(it - 0.25f) < 1e-6f })
    }

    @Test
    fun `тон сохраняет частоту по пересечениям нуля`() {
        val frequency = 440.0
        val input = FloatArray(Resample.SOURCE_RATE) { i ->
            sin(2 * PI * frequency * i / Resample.SOURCE_RATE).toFloat()
        }
        val output = Resample.to48k(input)
        val crossings = (1 until output.size).count { output[it - 1] <= 0f && output[it] > 0f }
        assertTrue("получено пересечений: $crossings", kotlin.math.abs(crossings - frequency.toInt()) <= 1)
    }
}
