package com.uroboros

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream

class NativeCrashTest {
    private fun varint(n: Int): ByteArray =
        if (n < 128) byteArrayOf(n.toByte()) else byteArrayOf((n or 128).toByte()) + varint(n ushr 7)
    private fun number(field: Int, n: Int) = varint(field * 8) + varint(n)
    private fun data(field: Int, bytes: ByteArray) = varint(field * 8 + 2) + varint(bytes.size) + bytes
    private fun text(field: Int, value: String) = data(field, value.toByteArray())
    private fun frame(file: String) = data(4, number(1, 0x1234) + number(2, 0x4321) +
        text(4, "private-function") + text(6, "/private/path/$file") + text(8, "abcdef01987654321abc"))
    private fun thread(tid: Int, frames: ByteArray, id: Int = tid) =
        data(16, data(2, number(1, id) + text(2, "private-thread") + frames) + number(1, tid))
    private fun header(signal: Int = 6) = number(5, 321) + number(6, 456) + data(10, number(1, signal))
    private fun report(bytes: ByteArray) = NativeCrash.read(bytes.inputStream(), 321)

    @Test
    fun `ключ потока важнее порядка а кадр приложения виден и под системными`() {
        val trace = thread(321, frame("libgguf_lib.so")) + text(14, "NoSuchMethodError private-text") +
            thread(456, frame("libc.so") + frame("libart.so") + frame("libc.so") +
                frame("libsherpa-onnx-jni.so")) + text(18, "private-log") + header()
        val out = report(trace)
        assertTrue(out, out.contains("SIGABRT · NoSuchMethodError"))
        assertTrue(out, out.contains("#3 libsherpa-onnx-jni.so+0x1234"))
        assertTrue(out, out.contains("abcdef0198765432"))
        assertFalse(out.contains("private"))
        assertFalse(out.contains("4321abc"))
        assertFalse(out.contains("0x4321"))
        assertFalse(out.contains("libgguf"))
    }

    @Test
    fun `без кадра приложения не приписывает сбой модели`() {
        val unknown = byteArrayOf(9) + ByteArray(8) + byteArrayOf(13) + ByteArray(4)
        val out = report(header(11) + unknown + thread(456, frame("libc.so") + frame("private.so")))
        assertEquals("SIGSEGV\n  #0 libc.so+0x1234", out)
    }

    @Test
    fun `чужой процесс и несовпадающий номер потока не дают ложного стека`() {
        val trace = header() + thread(456, frame("libgguf_lib.so"), 321)
        assertFalse(NativeCrash.read(trace.inputStream(), 48).contains("SIGABRT"))
        assertEquals("SIGABRT · нет стека упавшего потока", report(trace))
        assertEquals("SIGABRT · нет стека упавшего потока", report(header()))
    }

    @Test
    fun `при обрыве или переполнении длины ничего не берёт из соседнего поля`() {
        for (invalid in listOf(
            byteArrayOf(), byteArrayOf(0), byteArrayOf(127), ByteArray(11) { -1 },
            varint(82) + varint(Int.MAX_VALUE),
            header() + data(16, byteArrayOf(18, 90)) + text(18, "x".repeat(90)),
        )) assertTrue(report(invalid).contains("не удалось"))
    }

    @Test
    fun `слишком большой снимок не дочитывается`() {
        val input = ByteArrayInputStream(ByteArray(NativeCrash.MAX_BYTES + 32))
        assertTrue(NativeCrash.read(input, 321).contains("больше"))
        assertEquals(31, input.available())
    }

    @Test
    fun `незнакомое пояснение Android не выдаёт в отчёт`() {
        val out = report(header(7) + text(14, "секрет") + thread(456, frame("libgguf_lib.so")))
        assertTrue(out.contains("SIGBUS"))
        assertTrue(out.contains("libgguf_lib.so"))
        assertFalse(out.contains("секрет"))
    }
}
