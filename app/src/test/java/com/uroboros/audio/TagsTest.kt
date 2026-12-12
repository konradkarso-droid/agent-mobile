package com.uroboros.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Теги ([Tags]) на байтах, собранных руками по RFC 7845 (Ogg/Opus) и
 * спецификации ID3v2.3: страницы, lacing-таблицы, synchsafe-размеры.
 * Собранное руками не равно живому файлу — но если парсер понимает
 * правильные байты, он понимает и их из кодировщика.
 */
class TagsTest {

    // ------------------------------------------------------------- Ogg/Opus

    /** Страница Ogg с пакетами (все короче 255, lacing честный). */
    private fun page(vararg packets: ByteArray, granule: Long, type: Int, seq: Int): ByteArray {
        val body = packets.reduce { acc, p -> acc + p }
        val out = ByteArray(27 + packets.size + body.size)
        "OggS".toByteArray(Charsets.US_ASCII).copyInto(out, 0)
        out[4] = 0
        out[5] = type.toByte()
        for (i in 0 until 8) out[6 + i] = ((granule shr (8 * i)) and 0xFF).toByte()
        for (i in 0 until 4) out[14 + i] = ((0xA1C0FFE shr (8 * i)) and 0xFF).toByte() // serial
        for (i in 0 until 4) out[18 + i] = ((seq shr (8 * i)) and 0xFF).toByte()
        // CRC на 22..25 нули — парсер его не проверяет (KDoc «ЧЕГО НЕ УМЕЕТ»)
        out[26] = packets.size.toByte()
        packets.forEachIndexed { i, p -> out[27 + i] = p.size.toByte() }
        body.copyInto(out, 27 + packets.size)
        return out
    }

    private fun le32(v: Int) = byteArrayOf(
        (v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte(),
        ((v shr 16) and 0xFF).toByte(), ((v shr 24) and 0xFF).toByte())

    private fun le16(v: Int) = byteArrayOf((v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte())

    private val opusHead = "OpusHead".toByteArray(Charsets.US_ASCII) +
        byteArrayOf(1) + // версия
        byteArrayOf(1) + // каналы
        le16(312) + // preskip
        le32(48000) + // входная частота (информационная)
        le16(0) + le16(0) // усиление, таблица отображений

    private fun opusTags(vararg kv: String): ByteArray {
        val comments = kv.map { it.toByteArray(Charsets.UTF_8) }
        var body = "OpusTags".toByteArray(Charsets.US_ASCII) + le32(5) +
            "x-lib".toByteArray(Charsets.US_ASCII) + le32(comments.size)
        for (c in comments) body += le32(c.size) + c
        return body
    }

    private fun opusFile(comments: ByteArray, lastGranule: Long): ByteArray =
        page(opusHead, granule = 0, type = 0x02, seq = 0) +
            page(comments, granule = 0, type = 0x00, seq = 1) +
            page(ByteArray(4), granule = lastGranule, type = 0x04, seq = 2)

    @Test
    fun `теги и длительность из страниц Ogg Opus`() {
        val bytes = opusFile(opusTags("ARTIST=Пикник", "TITLE=Иероглиф", "ALBUM=Иероглиф"),
            lastGranule = 48000L * 137 + 312) // 137 с + preskip, ровно 137.0
        val t = Tags.of(bytes)!!
        assertEquals(Tags.Codec.OPUS, t.codec)
        assertEquals("Пикник", t.artist)
        assertEquals("Иероглиф", t.title)
        assertEquals("Иероглиф", t.album)
        assertEquals(137.0, t.durationSec!!, 0.001)
        assertEquals("Пикник — Иероглиф", t.displayName)
    }

    @Test
    fun `голосовое без тегов — поля пустые, кодек известен`() {
        val t = Tags.of(opusFile(opusTags(), lastGranule = 48000L * 3 + 312))!!
        assertEquals(Tags.Codec.OPUS, t.codec)
        assertNull(t.artist)
        assertNull(t.title)
        assertNull(t.displayName)
        assertEquals(3.0, t.durationSec!!, 0.001)
    }

    @Test
    fun `пакет длиннее 255 продолжается по сегментам`() {
        val big = ByteArray(700) { 7 } // аудио-огрызок: 255 + 255 + 190 в lacing
        val bytes = page(opusHead, granule = 0, type = 0x02, seq = 0) +
            page(opusTags("TITLE=Длинный пакет"), granule = 0, type = 0x00, seq = 1) +
            page(*splitLacing(big), granule = 48000L * 2, type = 0x04, seq = 2)
        val t = Tags.of(bytes)!!
        assertEquals("Длинный пакет", t.title)
        assertEquals(2.0, t.durationSec!!, 0.01)
    }

    private fun splitLacing(p: ByteArray): Array<ByteArray> = arrayOf(
        p.copyOfRange(0, 255),
        p.copyOfRange(255, 510),
        p.copyOfRange(510, p.size),
    )

    // ------------------------------------------------------------------ ID3

    private fun id3Frame(id: String, text: String): ByteArray {
        val data = byteArrayOf(3) + text.toByteArray(Charsets.UTF_8) // 3 = UTF-8
        val size = data.size
        return id.toByteArray(Charsets.US_ASCII) +
            byteArrayOf(((size shr 24) and 0xFF).toByte(), ((size shr 16) and 0xFF).toByte(),
                ((size shr 8) and 0xFF).toByte(), (size and 0xFF).toByte()) +
            byteArrayOf(0, 0) + data
    }

    private fun id3File(vararg frames: ByteArray): ByteArray {
        val body = frames.reduce { acc, f -> acc + f }
        val size = body.size
        return "ID3".toByteArray(Charsets.US_ASCII) + byteArrayOf(3, 0, 0) +
            byteArrayOf(((size shr 21) and 0x7F).toByte(), ((size shr 14) and 0x7F).toByte(),
                ((size shr 7) and 0x7F).toByte(), (size and 0x7F).toByte()) + body +
            ByteArray(64) // хвост «mp3»
    }

    @Test
    fun `ID3v2 3 с UTF-8 кадрами читается`() {
        val t = Tags.of(id3File(id3Frame("TIT2", "Тестовая песня"), id3Frame("TPE1", "Исполнитель Х")))!!
        assertEquals(Tags.Codec.MP3_ID3, t.codec)
        assertEquals("Тестовая песня", t.title)
        assertEquals("Исполнитель Х", t.artist)
        assertNull(t.durationSec) // длительность MP3 — честное «не считаю»
        assertEquals("Исполнитель Х — Тестовая песня", t.displayName)
    }

    @Test
    fun `чужие байты — null, а не сбой`() {
        assertNull(Tags.of(ByteArray(200) { 5 }))
        assertNull(Tags.of(ByteArray(0)))
        assertNull(Tags.of("OGGS not oggs".toByteArray(Charsets.US_ASCII)))
    }

    @Test
    fun `padding из нулей останавливает чтение кадров`() {
        val t = Tags.of(id3File(id3Frame("TIT2", "Есть имя")) + ByteArray(500))!!
        assertEquals("Есть имя", t.title)
    }
}
