package com.uroboros.audio.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Модель слов ([WhisperStore]): адрес, размер и строка слуха. Диск и сеть не
 * трогаются, кроме временного файла для проверки «на месте целиком».
 */
class WhisperStoreTest {

    @Test
    fun `адрес модели — официальный репозиторий whisper cpp`() {
        assertEquals(
            "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-small-q5_1.bin",
            WhisperStore.url(),
        )
    }

    @Test
    fun `объявленный размер — тот, что на странице репозитория`() {
        assertEquals(190_085_487L, WhisperStore.totalBytes())
    }

    @Test
    fun `файл на месте только если он есть и размер полный`() {
        val dir = Files.createTempDirectory("whisper").toFile()
        try {
            val model = WhisperStore.modelIn(dir)
            assertFalse(WhisperStore.isComplete(model))
            model.writeBytes(ByteArray(10))
            assertFalse(WhisperStore.isComplete(model))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `модель ложится под именем ggml, по которому её узнаёт движок`() {
        val name = WhisperStore.modelIn(File("any")).name
        assertTrue(name, name.startsWith("ggml-") && name.endsWith(".bin"))
    }

    @Test
    fun `нет модели — строка кончается ссылкой скачать`() {
        val line = WhisperStore.line(downloaded = false, downloading = false, doneBytes = 0)
        assertTrue(line, line.endsWith(WhisperStore.LINK_WORD))
        assertTrue(line, line.contains("190 МБ"))
    }

    @Test
    fun `идёт скачивание — ссылки нет, видно сколько набралось`() {
        val line = WhisperStore.line(downloaded = false, downloading = true, doneBytes = 42_000_000)
        assertFalse(line, line.endsWith(WhisperStore.LINK_WORD))
        assertTrue(line, line.contains("42 из 190 МБ"))
    }

    @Test
    fun `модель скачана — ссылки нет`() {
        val line = WhisperStore.line(downloaded = true, downloading = false, doneBytes = 190_085_487L)
        assertFalse(line, line.endsWith(WhisperStore.LINK_WORD))
        assertTrue(line, line.contains("ggml-small-q5_1.bin"))
    }

    @Test
    fun `размер известен только для своего файла`() {
        assertEquals(190_085_487L, WhisperStore.expectedBytes("ggml-small-q5_1.bin"))
        assertEquals(null, WhisperStore.expectedBytes("ggml-base-q5_1.bin"))
        assertEquals(null, WhisperStore.expectedBytes(null))
    }
}
