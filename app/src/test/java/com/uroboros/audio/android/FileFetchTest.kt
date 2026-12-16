package com.uroboros.audio.android

import com.sun.net.httpserver.HttpServer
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
import java.net.InetSocketAddress
import java.nio.file.Files

/**
 * Скачивание одного файла ([FileFetch]) против настоящего сервера на localhost:
 * целый файл ложится на место, а любой отказ оставляет на месте пусто и стирает
 * временный файл. Прежде эта часть ни разу не проверялась без телефона.
 */
class FileFetchTest {

    private lateinit var server: HttpServer
    private lateinit var dir: File
    private val body = ByteArray(300_000) { (it % 251).toByte() }
    private val client = OkHttpClient()

    @Before
    fun start() {
        dir = Files.createTempDirectory("fetch").toFile()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/ok") { ex ->
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/missing") { ex ->
            ex.sendResponseHeaders(404, -1)
            ex.close()
        }
        server.createContext("/cut") { ex ->
            ex.sendResponseHeaders(200, 5000)
            runCatching { ex.responseBody.use { it.write(body, 0, 100) } }
        }
        server.start()
    }

    @After
    fun stop() {
        server.stop(0)
        dir.deleteRecursively()
    }

    private fun url(path: String) = "http://127.0.0.1:${server.address.port}$path"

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
