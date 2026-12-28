package com.uroboros.audio.android

import com.uroboros.audio.Engines
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.GZIPOutputStream
import org.junit.Assert.*
import org.junit.Test

class TinySpeechTest {
    @Test
    fun `у прежней установки остаётся Whisper, язык TinyASR сохраняется однозначно`() {
        assertEquals(SpeechMode.WHISPER, SpeechMode.from(null))
        assertEquals(SpeechMode.WHISPER, SpeechMode.from("сломано"))
        assertNull(SpeechMode.WHISPER.language)
        assertEquals(setOf("ru", "en", "uk"), SpeechMode.entries.mapNotNull { it.language }.toSet())
        SpeechMode.entries.forEach { assertEquals(it, SpeechMode.from(it.key)) }
    }

    @Test
    fun `слова разных участков соединяются по признаку join даже на границе`() {
        val native = TinyNative { true }
        native.append("""[{"text":"Александр"},{"text":"по"}]""".toByteArray())
        native.append("""[{"text":"-русски","join":true},{"text":"🎙"}]""".toByteArray())
        val result = native.result(0, "ru", 42)
        assertEquals("Александр по-русски 🎙", result.text)
        assertEquals("TinyASR · ru", result.engine)
        assertEquals(2, result.segments)
        assertEquals(42L, result.spentMs)
        assertNull(result.reason)
    }

    @Test
    fun `отмена после отрицания не выдаёт неполную фразу и не приписывает отказ Whisper`() {
        var running = true
        val native = TinyNative { running }
        native.append("""[{"text":"Не"}]""".toByteArray())
        for (code in listOf(1, 2, 3, -1)) {
            val result = native.result(code, "ru", 1)
            assertNull(result.text)
            assertEquals(0, result.segments)
            assertTrue(Engines.refusal(result).contains("(TinyASR)"))
        }
        running = false
        assertNull(native.result(0, "ru", 1).text)
    }

    @Test
    fun `тишина без придуманного текста`() {
        val native = TinyNative { true }
        native.append("[]".toByteArray())
        val result = native.result(0, "en", 3)
        assertNull(result.text)
        assertEquals("речь не найдена", result.reason)
    }

    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }

    @Test
    fun `битый детектор той же длины не публикует даже целую модель, повтор работает`() {
        val root = Files.createTempDirectory("tiny").toFile()
        try {
            val plain = "модель".toByteArray()
            val out = ByteArrayOutputStream()
            GZIPOutputStream(out).use { it.write(plain) }
            val bytes = out.toByteArray()
            fun part(name: String) = TinyPack.Part(name, bytes.size.toLong(), plain.size.toLong(), hash(bytes), hash(plain))
            val pack = TinyPack(root, part("model"), part("vad"))
            assertThrows(IllegalStateException::class.java) {
                pack.install { part, file ->
                    assertFalse(pack.present())
                    file.writeBytes(if (part.name == "vad") ByteArray(bytes.size) else bytes)
                }
            }
            assertFalse(pack.present())
            assertTrue(root.listFiles()!!.isEmpty())
            pack.install { _, file -> file.writeBytes(bytes) }
            assertTrue(pack.present())
            assertTrue(pack.valid())
            pack.model.writeBytes(ByteArray(plain.size))
            assertFalse(pack.valid())
        } finally {
            root.deleteRecursively()
        }
    }
}
