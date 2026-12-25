package com.uroboros

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class JavaCrashTest {
    private fun dir(): File = Files.createTempDirectory("javacrash").toFile()

    @Test fun `пишет поток и стек, читает последний`() {
        val d = dir()
        JavaCrash.write(d, Thread.currentThread(), IllegalStateException("проверка"), now = 1000L)
        val text = JavaCrash.latest(d)
        assertNotNull(text)
        assertTrue(text!!, text.contains("IllegalStateException: проверка"))
        assertTrue(text.contains("поток:"))
    }

    @Test fun `держит последние три, старое убирает`() {
        val d = dir()
        repeat(5) { i -> JavaCrash.write(d, Thread.currentThread(), RuntimeException("ошибка $i"), now = 1000L + i) }
        assertEquals(3, d.listFiles()!!.size)
        assertTrue(JavaCrash.latest(d)!!.contains("ошибка 4"))
    }

    @Test fun `пустой каталог — краша нет`() {
        assertNull(JavaCrash.latest(dir()))
    }
}
