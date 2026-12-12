package com.uroboros.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Heard — строка ленты о звуковом вложении. Где сверено: синтетический Ogg
 * собирает сам прибор (Ogg.writeOpus — тот же круг, что RoundTrip), байты
 * ID3 — руками по RFC, как TagsTest. Живые файлы — стенд замера: 28
 * голосовых Telegram (длительность по гранулам сходится с ffprobe) и
 * живые mp3 (теги читаются, отпечаток внутри групп 0.944/0.949).
 */
class HeardTest {

    /** Ogg/Opus: [frames] аудиокадров по 960 сэмплов — 20 мс каждый. */
    private fun voiceBytes(frames: Int, head: ByteArray = Ogg.opusHeadPacket(1, 312, 16000)): ByteArray {
        val tags = Ogg.opusTagsPacket("стенд")
        val list = (0 until frames).map { n -> ByteArray(40) { i -> ((i * 7 + n) and 0xFF).toByte() } }
        return Ogg.writeOpus(head, tags, list, 960)
    }

    // ------------------------------------------------------------------ голосовое

    @Test
    fun `длительность голосового - своя мера, целыми секундами`() {
        // 144 кадра × 960 = 138240 сэмплов − preskip 312 → 2.99 с → «3 с»
        assertEquals("[Голосовое: 3 с]", Heard.voiceLine(voiceBytes(144)))
        assertEquals("[Голосовое: 2 с]", Heard.voiceLine(voiceBytes(96)))
    }

    @Test
    fun `короткое голосовое не врёт нулём - честный отказ`() {
        // без аудиокадров гранулы не растут: (0 − 0 − 312) ≤ 0 — прибор молчит с причиной
        assertEquals("[Голосовое: длительность не сошлась]", Heard.voiceLine(voiceBytes(0)))
    }

    @Test
    fun `чужие байты - контейнер не разобрался`() {
        assertEquals("[Голосовое: контейнер не разобрался]", Heard.voiceLine(ByteArray(64) { 5 }))
        assertEquals("[Голосовое: контейнер не разобрался]", Heard.voiceLine(ByteArray(0)))
    }

    @Test
    fun `ogg без opushead - заголовок не найден`() {
        val notHead = ByteArray(19) { 'x'.code.toByte() } // тот же размер, другая магия
        assertEquals("[Голосовое: заголовок Opus не найден]", Heard.voiceLine(voiceBytes(48, notHead)))
    }

    // ------------------------------------------------------------------ музыка

    /** Кадр ID3v2.3: идентификатор, размер BE32, два флага, байт кодировки (3=UTF-8) + текст. */
    private fun id3Frame(id: String, text: String): ByteArray {
        val data = byteArrayOf(3) + text.toByteArray(Charsets.UTF_8)
        return id.toByteArray(Charsets.US_ASCII) +
            byteArrayOf((data.size shr 24).toByte(), (data.size shr 16).toByte(),
                (data.size shr 8).toByte(), data.size.toByte()) +
            byteArrayOf(0, 0) + data
    }

    /** Файл mp3: заголовок ID3v2.3 (версия 3, без флагов, synchsafe-размер) + кадры + хвост. */
    private fun mp3Bytes(vararg frames: ByteArray): ByteArray {
        val body = if (frames.isEmpty()) ByteArray(0) else frames.reduce { acc, f -> acc + f }
        return "ID3".toByteArray(Charsets.US_ASCII) + byteArrayOf(3, 0, 0) +
            byteArrayOf(((body.size shr 21) and 0x7F).toByte(), ((body.size shr 14) and 0x7F).toByte(),
                ((body.size shr 7) and 0x7F).toByte(), (body.size and 0x7F).toByte()) +
            body + ByteArray(64)
    }

    @Test
    fun `музыка называется своими тегами`() {
        val line = Heard.audioLine(
            mp3Bytes(id3Frame("TIT2", "Чем ты дышишь"), id3Frame("TPE1", "Ирина Богушевская")),
        )
        assertEquals("[Аудио: Ирина Богушевская — Чем ты дышишь]", line)
    }

    @Test
    fun `mp3 без кадров - честное «без тегов» с именем кодека`() {
        assertEquals("[Аудио: mp3 без тегов]", Heard.audioLine(mp3Bytes()))
    }

    @Test
    fun `чужой формат - не опознан, без догадок`() {
        assertEquals("[Аудио: формат не опознан]", Heard.audioLine(ByteArray(200) { 5 }))
        assertEquals("[Аудио: формат не опознан]", Heard.audioLine(ByteArray(0)))
    }

    @Test
    fun `строка для ленты - в скобках, как у документов`() {
        assertTrue(Heard.voiceLine(voiceBytes(48)).startsWith("[Голосовое: "))
        assertTrue(Heard.audioLine(mp3Bytes()).startsWith("[Аудио: "))
    }
}
