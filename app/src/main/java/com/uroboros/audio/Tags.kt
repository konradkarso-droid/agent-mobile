package com.uroboros.audio

/**
 * Теги трека — ID3v2 в MP3 и комментарии Vorbis в Ogg/Opus, без единой
 * зависимости: парсер — только байты и строки. Чистая логика.
 *
 * ЗАЧЕМ. Трек из телеграма почти всегда несёт имя: теги читаются из самого
 * файла, без сети и без отпечатков. Это ярус 1 опознавания (audio.Tracks):
 * «опознал по тегам» — самый лёгкий и самый честный ответ прибора; тегам
 * нельзя верить слепко (ниже), но нельзя и не читать.
 *
 * КАК ЧИТАЕТСЯ. Первые три байта решают формат:
 *  - «ID3» — заголовок ID3v2.3/2.4 (размер — synchsafe), кадры TIT2/TPE1/TALB
 *    (название, исполнитель, альбом), кодировка байтом: 0 — latin-1, 1 —
 *    UTF-16 с BOM, 2 — UTF-16BE, 3 — UTF-8. Кадр из одних нулей — заполнитель
 *    (padding), чтение дальше него не идёт.
 *  - «OggS» — страницы Ogg, у каждой заголовок: granule-позиция (8 байт LE),
 *    счёт сегментов и таблица длин; 255 в таблице значит «пакет продолжается».
 *    Нулевой логический пакет — заголовок кодека: OpusHead («OpusHead»,
 *    preskip по смещению 10, granule идёт в единицах 48 кГц) или Vorbis
 *    («\u0001vorbis», частота по смещению 12, granule в её единицах); первый
 *    пакет — теги («OpusTags» или «\u0003vorbis»): длина поставщика, счёт
 *    комментариев, каждый «KEY=VALUE» в UTF-8, ключи большими буквами.
 * Длительность Ogg — по granule последней страницы минус preskip, без разбора
 * пакетов звука: сколько звучит, а не сколько байт.
 *
 * ЧЕГО НЕ УМЕЕТ:
 *  - ID3v2.2 (кадры TT2/TP1 по три буквы) — не читает: формат 1998 года,
 *    кодировщики Telegram его не пишут; встретится — вернёт null, прибор
 *    скажет «тегов нет»;
 *  - длительность MP3 — не считает: заголовок кадра MPEG не разбирает, это
 *    отдельный прибор и не тегов дело (durationSec = null);
 *  - CRC страниц Ogg и Unsynchronisation ID3 — не проверяет: парсер не
 *    полицейский, битые теги дают пустые строки, а не сбои;
 *  - ID3v1 в хвосте MP3 и обложки (APIC) — пропускает намеренно: имя трека
 *    там дублирует v2, а вес парсера не должен расти ради картинок;
 *  - MP4/M4A (контейнер атомов) — не читает: вернёт null; добавить, когда
 *    живой поток покажет, что такие треки приходят.
 *
 * Где сверено: TagsTest — собранные руками страницы Ogg/Opus и заголовок
 * ID3v2.3 с кадрами TIT2/TPE1; байтовая структура — RFC 7845 (Opus) и
 * спецификация ID3v2.3.
 */
object Tags {

    /** Формат входа, как его понял парсер. */
    enum class Codec { OPUS, VORBIS, MP3_ID3, UNKNOWN }

    /**
     * Теги, которые удалось снять. Все поля nullable: пустые теги — не сбой,
     * а ответ «имени нет», и потребитель решает, звать ли отпечаток.
     */
    data class TrackTags(
        val artist: String?,
        val title: String?,
        val album: String?,
        val durationSec: Double?,
        val codec: Codec,
    ) {
        /** «Исполнитель — Название» или что есть; null — имени нет вовсе. */
        val displayName: String?
            get() = listOfNotNull(
                artist?.takeIf { it.isNotBlank() },
                title?.takeIf { it.isNotBlank() },
            ).joinToString(" — ").takeIf { it.isNotBlank() }
    }

    /** Разобрать теги из начала файла. null — тегов нет или формат чужой. */
    fun of(bytes: ByteArray): TrackTags? = try {
        when {
            bytes.size > 3 && ascii(b = bytes, at = 0, len = 3) == "ID3" -> id3(bytes)
            bytes.size > 4 && ascii(b = bytes, at = 0, len = 4) == "OggS" -> ogg(bytes)
            else -> null
        }
    } catch (e: Exception) {
        null
    }

    // ------------------------------------------------------------------ ID3

    private fun id3(b: ByteArray): TrackTags? {
        val major = b[3].toInt() and 0xFF
        if (major < 3 || major > 4) return null
        val size = synchsafe(b, 6)
        var pos = 10
        val end = minOf(10 + size, b.size)
        var title: String? = null; var artist: String? = null; var album: String? = null
        while (pos + 10 <= end) {
            if (b[pos].toInt() == 0) break // заполнитель
            val id = ascii(b, pos, 4)
            val frameSize = if (major == 4) synchsafe(b, pos + 4) else be32(b, pos + 4)
            val dataStart = pos + 10
            if (frameSize < 1 || dataStart + frameSize > end) break
            val text = id3Text(b, dataStart, frameSize)
            when (id) {
                "TIT2" -> title = text
                "TPE1" -> artist = text
                "TALB" -> album = text
            }
            pos = dataStart + frameSize
        }
        return TrackTags(artist, title, album, null, Codec.MP3_ID3)
    }

    /** Текст кадра: байт кодировки + символы; концевые нули снимаются. */
    private fun id3Text(b: ByteArray, start: Int, size: Int): String {
        val enc = b[start].toInt() and 0xFF
        val data = b.copyOfRange(start + 1, start + size)
        val text = when (enc) {
            0 -> buildString { for (x in data) append((x.toInt() and 0xFF).toChar()) }
            1 -> utf16Bom(data)
            2 -> String(data, Charsets.UTF_16BE)
            3 -> String(data, Charsets.UTF_8)
            else -> return ""
        }
        return text.trimEnd('\u0000')
    }

    private fun utf16Bom(data: ByteArray): String = when {
        data.size >= 2 && data[0] == 0xFF.toByte() && data[1] == 0xFE.toByte() ->
            String(data.copyOfRange(2, data.size), Charsets.UTF_16LE)
        data.size >= 2 && data[0] == 0xFE.toByte() && data[1] == 0xFF.toByte() ->
            String(data.copyOfRange(2, data.size), Charsets.UTF_16BE)
        else -> String(data, Charsets.UTF_16LE)
    }

    // ------------------------------------------------------------------ Ogg

    private fun ogg(b: ByteArray): TrackTags? {
        var pos = 0
        var packetIndex = 0
        var opus = false
        var sampleRate = 0
        var preskip = 0
        var maxGranule = 0L
        var artist: String? = null; var title: String? = null; var album: String? = null
        val pending = ArrayList<Byte>()
        while (pos + 27 <= b.size && ascii(b, pos, 4) == "OggS") {
            val numSeg = b[pos + 26].toInt() and 0xFF
            val tableStart = pos + 27
            val dataStart = tableStart + numSeg
            if (dataStart > b.size) break
            val granule = leLong(b, pos + 6) // после «OggS» + версия + тип заголовка
            if (granule > maxGranule) maxGranule = granule
            var dataPos = dataStart
            var truncated = false
            for (i in 0 until numSeg) {
                val len = b[tableStart + i].toInt() and 0xFF
                if (dataPos + len > b.size) { truncated = true; break }
                for (j in 0 until len) pending.add(b[dataPos + j])
                dataPos += len
                if (len < 255) {
                    val pkt = pending.toByteArray()
                    pending.clear()
                    when (packetIndex) {
                        0 -> when {
                            ascii(pkt, 0, 8) == "OpusHead" && pkt.size >= 12 -> {
                                opus = true
                                preskip = le16(pkt, 10)
                            }
                            pkt.size >= 16 && pkt[0] == 0x01.toByte() && ascii(pkt, 1, 6) == "vorbis" ->
                                sampleRate = le32(pkt, 12)
                            else -> return TrackTags(null, null, null, null, Codec.UNKNOWN)
                        }
                        1 -> {
                            // теги: «OpusTags» или 0x03 «vorbis» — тот же список KEY=VALUE
                            val headerLen = when {
                                ascii(pkt, 0, 8) == "OpusTags" -> 8
                                pkt.size >= 7 && pkt[0] == 0x03.toByte() && ascii(pkt, 1, 6) == "vorbis" -> 7
                                else -> -1
                            }
                            if (headerLen > 0) {
                                val kv = comments(pkt, headerLen)
                                artist = kv["ARTIST"] ?: artist
                                title = kv["TITLE"] ?: title
                                album = kv["ALBUM"] ?: album
                            }
                        }
                    }
                    packetIndex++
                }
            }
            if (truncated) break
            pos = dataPos
        }
        val duration = when {
            opus && maxGranule > 0 -> (maxGranule - preskip) / 48000.0
            !opus && sampleRate > 0 && maxGranule > 0 -> maxGranule.toDouble() / sampleRate
            else -> null
        }
        val codec = if (opus) Codec.OPUS else if (sampleRate > 0) Codec.VORBIS else Codec.UNKNOWN
        return TrackTags(artist, title, album, duration, codec)
    }

    /** Комментарии Vorbis: длина поставщика, счёт, затем «KEY=VALUE» в UTF-8. */
    private fun comments(pkt: ByteArray, headerLen: Int): Map<String, String> {
        val out = HashMap<String, String>()
        if (pkt.size < headerLen + 8) return out
        val vendorLen = le32(pkt, headerLen)
        var pos = headerLen + 4 + vendorLen
        if (pos < 0 || pos + 4 > pkt.size) return out
        val count = le32(pkt, pos)
        pos += 4
        repeat(count.coerceAtMost(64)) {
            if (pos + 4 > pkt.size) return out
            val len = le32(pkt, pos); pos += 4
            if (len < 0 || pos + len > pkt.size) return out
            val kv = String(pkt, pos, len, Charsets.UTF_8)
            val eq = kv.indexOf('=')
            if (eq > 0) out[kv.substring(0, eq).uppercase()] = kv.substring(eq + 1)
            pos += len
        }
        return out
    }

    // ------------------------------------------------------------- байтовые

    /** ASCII-строка длиной [len] с позиции [at]; вопросительный знак — не совпало. */
    private fun ascii(b: ByteArray, at: Int, len: Int): String {
        if (at < 0 || at + len > b.size) return "?"
        val sb = StringBuilder(len)
        for (i in 0 until len) {
            val c = (b[at + i].toLong() and 0xFF).toInt()
            if (c < 0x20 || c > 0x7E) return "?"
            sb.append(c.toChar())
        }
        return sb.toString()
    }

    private fun synchsafe(b: ByteArray, at: Int): Int =
        ((b[at].toLong() and 0x7F) shl 21).toInt() or ((b[at + 1].toLong() and 0x7F) shl 14).toInt() or
            ((b[at + 2].toLong() and 0x7F) shl 7).toInt() or (b[at + 3].toLong() and 0x7F).toInt()

    private fun be32(b: ByteArray, at: Int): Int =
        ((b[at].toLong() and 0xFF) shl 24).toInt() or ((b[at + 1].toLong() and 0xFF) shl 16).toInt() or
            ((b[at + 2].toLong() and 0xFF) shl 8).toInt() or (b[at + 3].toLong() and 0xFF).toInt()

    private fun le32(b: ByteArray, at: Int): Int =
        (b[at].toLong() and 0xFF).toInt() or ((b[at + 1].toLong() and 0xFF) shl 8).toInt() or
            ((b[at + 2].toLong() and 0xFF) shl 16).toInt() or ((b[at + 3].toLong() and 0xFF) shl 24).toInt()

    private fun le16(b: ByteArray, at: Int): Int =
        (b[at].toLong() and 0xFF).toInt() or ((b[at + 1].toLong() and 0xFF) shl 8).toInt()

    private fun leLong(b: ByteArray, at: Int): Long {
        var v = 0L
        for (i in 7 downTo 0) v = (v shl 8) or (b[at + i].toLong() and 0xFF)
        return v
    }
}
