package com.uroboros.audio.android

import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Скачивание одного файла ([FileFetch]) против настоящего сервера на localhost:
 * целый файл ложится на место, а любой отказ оставляет на месте пусто и стирает
 * временный файл. Прежде эта часть ни разу не проверялась без телефона.
 */
class FileFetchTest {

    private lateinit var server: ServerSocket
    private lateinit var thread: Thread
    private val running = AtomicBoolean(true)
    private lateinit var dir: File
    private val body = ByteArray(300_000) { (it % 251).toByte() }
    private val client = OkHttpClient()

    @Before
    fun start() {
        dir = Files.createTempDirectory("fetch").toFile()
        server = ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        thread = Thread {
            while (running.get()) {
                try {
                    server.accept().use { socket -> serve(socket) }
                } catch (_: Exception) {
                    if (running.get()) continue
                }
            }
        }.apply { isDaemon = true; start() }
    }

    @After
    fun stop() {
        running.set(false)
        server.close()
        runCatching { thread.join(1000) }
        dir.deleteRecursively()
    }

    private fun serve(socket: Socket) {
        socket.use {
            val input = it.getInputStream()
            val request = ByteArray(4096)
            val read = runCatching { input.read(request) }.getOrDefault(-1)
            val line = if (read > 0) String(request, 0, read) else ""
            val path = line.lineSequence().firstOrNull()?.split(" ")?.getOrNull(1)
            val output = it.getOutputStream()
            when (path) {
                "/ok" -> {
                    output.write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                    output.write(body)
                }
                "/missing" -> {
                    output.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                }
                "/cut" -> {
                    output.write("HTTP/1.1 200 OK\r\nContent-Length: 5000\r\nConnection: close\r\n\r\n".toByteArray())
                    output.write(body, 0, 100)
                    output.flush()
                    return
                }
                else -> {
                    output.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                }
            }
            output.flush()
        }
    }

    private fun url(path: String) = "http://127.0.0.1:${server.localPort}$path"

    @Test
    fun `целый файл ложится на место, временного не остаётся`() {
        val dest = File(dir, "sub/model.bin")
        assertNull(FileFetch.fetch(client, url("/ok"), dest, body.size.toLong(), "model.bin"))
        assertArrayEquals(body, dest.readBytes())
        assertFalse(FileFetch.partOf(dest).exists())
    }

    @Test
    fun `размер не совпал — отказ с числами, на месте пусто`() {
        val dest = File(dir, "model.bin")
        val why = FileFetch.fetch(client, url("/ok"), dest, body.size + 10L, "model.bin")
        assertTrue(why.toString(), why!!.contains("не целиком") && why.contains("${body.size} из ${body.size + 10}"))
        assertFalse(dest.exists())
        assertFalse(FileFetch.partOf(dest).exists())
    }

    @Test
    fun `404 называет файл`() {
        val dest = File(dir, "x")
        val why = FileFetch.fetch(client, url("/missing"), dest, 1, "espeak-ng-data/lang/gmw/en")
        assertEquals("сервер отдал 404 на espeak-ng-data/lang/gmw/en", why)
        assertFalse(dest.exists())
    }

    @Test
    fun `оборванный ответ — отказ сети, временный файл стёрт`() {
        val dest = File(dir, "model.bin")
        val why = FileFetch.fetch(client, url("/cut"), dest, 5000, "model.bin")
        assertTrue(why.toString(), why!!.startsWith("сеть не дала скачать model.bin"))
        assertFalse(dest.exists())
        assertFalse(FileFetch.partOf(dest).exists())
    }

    @Test
    fun `старый временный файл не мешает новой попытке`() {
        val dest = File(dir, "model.bin")
        FileFetch.partOf(dest).writeBytes(ByteArray(7) { 1 })
        assertNull(FileFetch.fetch(client, url("/ok"), dest, body.size.toLong(), "model.bin"))
        assertArrayEquals(body, dest.readBytes())
    }
}
