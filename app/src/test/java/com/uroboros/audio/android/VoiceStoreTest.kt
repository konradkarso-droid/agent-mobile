package com.uroboros.audio.android

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Список файлов голоса ([VoiceStore.items]) и их адреса ([VoiceStore.url]).
 * Диск и сеть не трогаются: проверяется только, что путь в репозитории и место
 * на телефоне сложены правильно. Ошибка здесь видна владельцу как «сервер
 * отдал 404» уже после скачивания 63 МБ модели.
 */
class VoiceStoreTest {

    private val dir = File("voice-test-dir/ruslan")
    private val items = VoiceStore.items(dir)

    @Test
    fun `фонемизатор в репозитории лежит под каталогом espeak-ng-data`() {
        val espeak = items.filter { it.local.path.startsWith(VoiceStore.espeakDataIn(dir).path) }
        assertTrue(espeak.isNotEmpty())
        for (item in espeak) {
            assertTrue(item.remote, item.remote.startsWith("espeak-ng-data/"))
            assertTrue(item.remote, VoiceStore.url(item.remote).contains("/resolve/main/espeak-ng-data/"))
        }
    }

    @Test
    fun `фонемизатор ложится внутрь каталога, который читает движок`() {
        val root = VoiceStore.espeakDataIn(dir).path + File.separator
        val outside = items.filter { it.remote.startsWith("espeak-ng-data/") && !it.local.path.startsWith(root) }
        assertTrue(outside.map { it.remote }.toString(), outside.isEmpty())
    }

    @Test
    fun `модель и токены ложатся туда, где их ищет приложение`() {
        assertEquals(VoiceStore.modelIn(dir), items.first { it.remote.endsWith(".onnx") }.local)
        assertEquals(VoiceStore.tokensIn(dir), items.first { it.remote == "tokens.txt" }.local)
    }

    @Test
    fun `пробел в имени голоса кодируется как %20, а не плюсом`() {
        val item = items.first { it.remote == "espeak-ng-data/voices/!v/Mr serious" }
        val url = VoiceStore.url(item.remote)
        assertTrue(url, url.endsWith("/voices/!v/Mr%20serious"))
        assertFalse(url, url.contains("+"))
    }

    @Test
    fun `у каждого файла свой адрес и своё место`() {
        assertEquals(items.size, items.map { it.remote }.toSet().size)
        assertEquals(items.size, items.map { it.local.path }.toSet().size)
    }

    @Test
    fun `сумма размеров совпадает с размером для строки прогресса`() {
        assertEquals(VoiceStore.totalBytes(), items.sumOf { it.size })
    }
}
