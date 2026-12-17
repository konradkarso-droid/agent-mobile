package com.uroboros.audio

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ogg — контейнер: разбор и сборка. Где сверено: CRC против независимо
 * посчитанного вектора (bitwise-расчёт вне прибора), круг «собрал →
 * разобрал» без потерь, пакеты через границу страниц, честные отказы.
 * Живой файл libopus — стендовый прогон (docs/audio.md, «Где сверено»).
 */
class OggTest {

    // ------------------------------------------------------------ сборка страницы по RFC, руками

    /** Страница с заданным лейсом — внешний тест лепит байты сам, без прибора. */
    private fun page(
        lacing: IntArray,
        payload: ByteArray,
        flags: Int,
        granule: Long,
        serial: Int,
        seq: Int,
    ): ByteArray {
        val out = ByteArray(27 + lacing.size + payload.size)
        "OggS".toByteArray(Charsets.US_ASCII).copyInto(out, 0)
        out[4] = 0
        out[5] = flags.toByte()
        for (i in 0 until 8) out[6 + i] = ((granule shr (8 * i)) and 0xFF).toByte()
        for (i in 0 until 4) out[14 + i] = ((serial shr (8 * i)) and 0xFF).toByte()
        for (i in 0 until 4) out[18 + i] = ((seq shr (8 * i)) and 0xFF).toByte()
        out[26] = lacing.size.toByte()
        for (i in lacing.indices) out[27 + i] = lacing[i].toByte()
        payload.copyInto(out, 27 + lacing.size)
        val crc = Ogg.crc32(out) // поле CRC вписано нулями — как до расчёта
        for (i in 0 until 4) out[22 + i] = ((crc shr (8 * i)) and 0xFF).toByte()
        return out
    }

    private fun cat(vararg parts: ByteArray): ByteArray {
        val all = ByteArray(parts.sumOf { it.size })
        var at = 0
        for (p in parts) {
            p.copyInto(all, at)
            at += p.size
        }
        return all
    }

    /** Аудиопакет-заглушка: синус + номер, байты различимы между кадрами. */
    private fun frame(n: Int, size: Int): ByteArray =
        ByteArray(size) { i -> ((sin(2 * PI * (i + n * 111) / 32.0) * 100).toInt() and 0xFF).toByte() }

    private fun sampleFile(frames: Int = 3, samplesPerFrame: Int = 960): ByteArray {
        val head = Ogg.opusHeadPacket(channels = 1, preSkip = 312, inputRate = 16000)
        val tags = Ogg.opusTagsPacket("стенд")
        val list = (0 until frames).map { frame(it, 120 + it * 290) }
        return Ogg.writeOpus(head, tags, list, samplesPerFrame)
    }

    // ------------------------------------------------------------------ CRC

    @Test
    fun `crc против независимого вектора`() {
        // bitwise-расчёт RFC 3533 вне прибора (Python): «Concentus» → 0xef752114
        assertEquals(
            0xef752114.toInt(),
            Ogg.crc32("Concentus".toByteArray(Charsets.US_ASCII)),
        )
        assertEquals(0x5fb0a94f, Ogg.crc32("OggS".toByteArray(Charsets.US_ASCII)))
    }

    // --------------------------------------------------------- круг собрать → разобрать

    @Test
    fun `круг собрать-разобрать без потерь`() {
        val file = sampleFile()
        val stream = Ogg.packets(file)
        assertNotNull(stream)
        val pkts = stream!!.packets
        assertEquals(5, pkts.size) // head + tags + 3 аудио
        assertEquals("OpusHead", String(pkts[0].data, 0, 8, Charsets.US_ASCII))
        assertEquals("OpusTags", String(pkts[1].data, 0, 8, Charsets.US_ASCII))
        for (k in 0 until 3) {
            assertEquals(pkts[2 + k].data.size, frame(k, 120 + k * 290).size)
            assertTrue(pkts[2 + k].data.contentEquals(frame(k, 120 + k * 290)))
        }
        assertTrue(stream.eos)
    }

    @Test
    fun `лейсы пакета длиннее 255 закрываются хвостом`() {
        // пакет 700 байт → лейсы 255+255+190: один пакет на выходе, не три
        val head = Ogg.opusHeadPacket(1, 312, 16000)
        val tags = Ogg.opusTagsPacket("x")
        val long = frame(0, 700)
        val file = Ogg.writeOpus(head, tags, listOf(long), 960)
        val pkts = Ogg.packets(file)!!.packets
        assertEquals(3, pkts.size)
        assertTrue(pkts[2].data.contentEquals(long))
    }

    @Test
    fun `пакет ровно 255 байт закрывается нулевым сегментом`() {
        val head = Ogg.opusHeadPacket(1, 312, 16000)
        val tags = Ogg.opusTagsPacket("x")
        val exact = frame(0, 255)
        val file = Ogg.writeOpus(head, tags, listOf(exact), 960)
        val pkts = Ogg.packets(file)!!.packets
        assertEquals(3, pkts.size)
        assertTrue(pkts[2].data.contentEquals(exact))
    }

    // --------------------------------------------------------- пакеты через границу страниц

    @Test
    fun `пакет через границу страниц склеивается`() {
        val p1 = page(intArrayOf(255), frame(0, 255), flags = 0x02, granule = -1, serial = 7, seq = 0)
        val p2 = page(intArrayOf(100), frame(1, 100), flags = 0x01, granule = 355, serial = 7, seq = 1)
        val stream = Ogg.packets(cat(p1, p2))
        assertNotNull(stream)
        val expected = cat(frame(0, 255), frame(1, 100))
        assertTrue(stream!!.packets[0].data.contentEquals(expected))
        assertEquals(355L, stream.lastGranule)
    }

    @Test
    fun `продолжение без незакрытого пакета честно отвергается`() {
        val p = page(intArrayOf(10), frame(0, 10), flags = 0x01, granule = 10, serial = 7, seq = 0)
        assertNull(Ogg.packets(p))
    }

    @Test
    fun `пакет оборвался без продолжения честно отвергается`() {
        val p1 = page(intArrayOf(255), frame(0, 255), flags = 0x02, granule = -1, serial = 7, seq = 0)
        val p2 = page(intArrayOf(10), frame(1, 10), flags = 0x00, granule = 265, serial = 7, seq = 1)
        assertNull(Ogg.packets(cat(p1, p2)))
    }

    // ------------------------------------------------------------------ отказы

    @Test
    fun `битый CRC честно отвергается`() {
        val file = sampleFile()
        val broken = file.copyOf()
        broken[broken.size / 2] = (broken[broken.size / 2] + 1).toByte()
        assertNull(Ogg.packets(broken))
    }

    @Test
    fun `страница разрезана пополам честно отвергается`() {
        val file = sampleFile()
        assertNull(Ogg.packets(file.copyOfRange(0, file.size / 2)))
    }

    @Test
    fun `не Ogg честно отвергается`() {
        assertNull(Ogg.packets(ByteArray(0)))
        assertNull(Ogg.packets("RIFF".toByteArray(Charsets.US_ASCII)))
    }

    // ----------------------------------------------------------------- OpusHead и длительность

    @Test
    fun `opusHead читается и пишется`() {
        val pkt = Ogg.opusHeadPacket(channels = 1, preSkip = 312, inputRate = 16000)
        val head = Ogg.opusHead(pkt)
        assertNotNull(head)
        assertEquals(1, head!!.channels)
        assertEquals(312, head.preSkip)
        assertEquals(16000, head.inputRate)
        assertEquals(0, head.gainQ7_8)
        assertNull(Ogg.opusHead(Ogg.opusTagsPacket("x")))
    }

    @Test
    fun `длительность по гранулам минус preskip`() {
        val file = sampleFile(frames = 100, samplesPerFrame = 960)
        val stream = Ogg.packets(file)!!
        val head = Ogg.opusHead(stream.packets.first().data)!!
        val sec = Ogg.durationSec(stream, head)
        assertNotNull(sec)
        assertEquals(2.0, sec!!, 1e-9) // (312 + 100·960 − 312)/48000 — гранулы несут preskip
        // Tags считает ту же длительность — приборы сходятся между собой
        val tags = Tags.of(file)
        assertNotNull(tags)
        assertEquals(sec, tags!!.durationSec!!, 1e-9)
    }

    @Test
    fun `стартовая гранула несет preskip - пин RFC 7845`() {
        // RFC 7845 §4.3: гранулы считаются вместе с preskip — 3 кадра × 960:
        // последняя гранула 312 + 2880 = 3192, не 2880; иначе декодер
        // срежет первые 6.5 мс живой речи
        val file = sampleFile(frames = 3, samplesPerFrame = 960)
        val stream = Ogg.packets(file)!!
        assertEquals(312L + 3 * 960, stream.lastGranule)
        assertEquals(312L + 3 * 960, stream.packets.last().granule)
    }

    @Test
    fun `строка Подробно называет контейнер и целостность`() {
        val stream = Ogg.packets(sampleFile())!!
        val head = Ogg.opusHead(stream.packets.first().data)
        val line = Ogg.line(stream, head)
        assertTrue(line.contains("Ogg/Opus"))
        assertTrue(line.contains("5 пакетов"))
        assertTrue(line.contains("цел"))
    }

    // ------------------------------------------------------------------ мультиплекс

    @Test
    fun `чужой серийник пропускается без сбоев`() {
        val file = sampleFile()
        // граница после первой страницы: вклиниваем ЦЕЛИКОМ между страницами
        var firstEnd = 27
        while (firstEnd + 4 <= file.size) {
            if (String(file, firstEnd, 4, Charsets.US_ASCII) == "OggS") break
            firstEnd++
        }
        // страница чужого потока: серийник 999
        val alien = page(intArrayOf(4), byteArrayOf(1, 2, 3, 4), flags = 0x00, granule = 4, serial = 999, seq = 0)
        val mixed = cat(file.copyOfRange(0, firstEnd), alien, file.copyOfRange(firstEnd, file.size))
        val stream = Ogg.packets(mixed)
        assertNotNull(stream)
        assertEquals(5, stream!!.packets.size)
    }
}
