package com.uroboros.audio

/**
 * Контейнер Ogg — страницы, пакеты, CRC: разложить чужой файл на пакеты
 * кодека и собрать свой. Чистая логика, только байты и kotlin.math.
 *
 * ЗАЧЕМ. Голосовое из Telegram — Ogg/Opus: до приборов и ASR байты нужно
 * превратить в PCM, а PCM — назад в пакеты кодека внутри контейнера.
 * Теги (audio.Tags) читают только заголовки; здесь — полный разбор потоков:
 * страницы → пакеты с гранулами, чтобы платформенный декодер (Android —
 * MediaCodec, стенд — Concentus) получил пакеты целиком. Обратный путь —
 * собрать Ogg из пакетов — нужен TTS: синтезированный PCM кодируется в
 * Opus и заворачивается в Ogg для sendVoice.
 *
 * КАК ЧИТАЕТСЯ (RFC 3533, RFC 7845). Страница: «OggS», версия 0, флаги
 * (продолжение 0x01 / первая 0x02 / последняя 0x04), гранула (int64 LE),
 * серийник (LE32), номер страницы (LE32), CRC32 (LE32; полином 0x04C11DB7,
 * старт 0, без отражений), таблица сегментов: 255 — пакет тянется дальше,
 * меньше — пакет закрыт. Пакет, дотянутый до конца страницы, продолжается
 * на следующей — она обязана нести флаг «продолжение». Первый пакет —
 * заголовок кодека (OpusHead), гранула у Opus идёт в единицах 48 кГц.
 *
 * ЧЕГО НЕ УМЕЕТ:
 *  - не декодирует Opus: это платформенный слой (BIBLE: платформа отдельно);
 *  - мультиплекс: пакеты нескольких серийников в одном файле не сводит —
 *    берёт первый поток, чужие страницы молча пропускает;
 *  - битые страницы не чинит и не пропускает: парсер не полицейский,
 *    битый CRC или оборванный пакет — честный отказ (null), не тишина;
 *  - гранулу −1 (нет закрытого пакета) в длительности не учитывает;
 *  - Ogg Skeleton, цепочки (chained) потоки и Vorbis-гранулы в единицах
 *    своей частоты — не поддержаны: у Telegram их нет.
 *
 * Где сверено: OggTest — круг «собрал → разобрал» без потерь, CRC против
 * независимо посчитанного вектора, пакеты через границу страниц, честные
 * отказы; живой файл libopus (ffmpeg) — стендовый прогон, docs/audio.md.
 */
object Ogg {

    private var debug: (String) -> Unit = {} // диагностический кран, закрыт в бою

    /** Тестовый кран причин отказа: стенд и отладка, не для продакшн-кода. */
    @JvmStatic fun debugSink(sink: (String) -> Unit) { debug = sink }

    /** Заголовок OpusHead (RFC 7845 §5.1) — поля, которые нужны конвейеру. */
    data class OpusHead(
        val channels: Int,
        val preSkip: Int,
        val inputRate: Int,
        val gainQ7_8: Int,
    )

    /** Пакет потока: байты кодека + гранула страницы, где пакет закрылся. */
    class Packet(val data: ByteArray, val granule: Long)

    /** Разобранный поток: пакеты в порядке следования, гранулы краёв. */
    class Stream(
        val packets: List<Packet>,
        val serial: Int,
        val firstGranule: Long,
        val lastGranule: Long,
        val eos: Boolean,
    )

    // ------------------------------------------------------------------ CRC

    private val crcTable: IntArray by lazy {
        IntArray(256) { i ->
            var c = i shl 24
            for (k in 0 until 8) {
                c = if (c and -0x80000000 != 0) (c shl 1) xor 0x04C11DB7 else c shl 1
            }
            c
        }
    }

    /** CRC32 Ogg (RFC 3533 §3.2): полином 0x04C11DB7, старт 0, старшим битом. */
    fun crc32(bytes: ByteArray, from: Int = 0, to: Int = bytes.size): Int {
        var c = 0
        for (i in from until to) {
            c = (c shl 8) xor crcTable[((c ushr 24) xor (bytes[i].toInt() and 0xFF)) and 0xFF]
        }
        return c
    }

    // ------------------------------------------------------------------ разбор

    /**
     * Разобрать файл на пакеты первого потока. null — не Ogg, битый CRC,
     * оборванный пакет или пустой разбор: честный отказ, не пустой список.
     */
    fun packets(bytes: ByteArray): Stream? {
        var pos = 0
        var serial = -1
        var bosGranule = -1L
        var lastGranule = -1L
        var eos = false
        val out = ArrayList<Packet>()
        var pending: ByteArray? = null
        while (pos + 27 <= bytes.size) {
            if (ascii(bytes, pos, 4) != "OggS") { debug("не OggS на $pos"); return null }
            val version = bytes[pos + 4].toInt() and 0xFF
            if (version != 0) { debug("версия $version"); return null }
            val flags = bytes[pos + 5].toInt() and 0xFF
            val continued = flags and 0x01 != 0
            val bos = flags and 0x02 != 0
            val pageEos = flags and 0x04 != 0
            val granule = leLong(bytes, pos + 6)
            val pageSerial = le32(bytes, pos + 14)
            val numSeg = bytes[pos + 26].toInt() and 0xFF
            val tableStart = pos + 27
            val dataStart = tableStart + numSeg
            if (dataStart > bytes.size) { debug("таблица лейсов вылезла на $pos"); return null }
            var total = 0
            for (i in 0 until numSeg) total += bytes[tableStart + i].toInt() and 0xFF
            val end = dataStart + total
            if (end > bytes.size) { debug("данные вылезли на $pos"); return null }
            if (crcPage(bytes, pos, end) != le32(bytes, pos + 22)) { debug("CRC на $pos"); return null }
            if (serial == -1) {
                serial = pageSerial
                if (bos) bosGranule = granule
            }
            if (pageSerial == serial) {
                if (continued && pending == null) { debug("продолжение без пакета на $pos"); return null }
                if (!continued && pending != null) { debug("обрыв пакета на $pos"); return null }
                var dataPos = dataStart
                for (i in 0 until numSeg) {
                    val len = bytes[tableStart + i].toInt() and 0xFF
                    pending = append(pending, bytes, dataPos, len)
                    dataPos += len
                    if (len < 255) {
                        out.add(Packet(pending!!, granule))
                        pending = null
                    }
                }
                if (granule in 0..Long.MAX_VALUE && granule > lastGranule) lastGranule = granule
                if (pageEos) eos = true
            }
            pos = end
        }
        if (pos != bytes.size || pending != null || out.isEmpty()) { debug("хвост: pos=$pos size=${bytes.size} pending=${pending != null} пак=${out.size}"); return null }
        val first = if (bosGranule >= 0) bosGranule else 0L
        return Stream(out, serial, first, if (lastGranule >= 0) lastGranule else 0L, eos)
    }

    /** Головной пакет OpusHead. null — пакет не OpusHead или короткий. */
    fun opusHead(packet: ByteArray): OpusHead? {
        if (packet.size < 19) return null
        if (ascii(packet, 0, 8) != "OpusHead") return null
        if ((packet[8].toInt() and 0xFF) != 1) return null // RFC 7845: версия 1
        return OpusHead(
            channels = packet[9].toInt() and 0xFF,
            preSkip = le16(packet, 10),
            inputRate = le32(packet, 12),
            gainQ7_8 = le16(packet, 16),
        )
    }

    /** Длительность Opus-потока по гранулам, сек: (конец − начало − preskip)/48000. */
    fun durationSec(stream: Stream, head: OpusHead): Double? {
        val samples = stream.lastGranule - stream.firstGranule - head.preSkip
        if (samples <= 0) return null
        return samples / 48000.0
    }

    /** Строка «Подробно»: контейнер, пакетов, длительность, целостность. */
    fun line(stream: Stream, head: OpusHead?): String {
        val dur = head?.let { durationSec(stream, it) }
        return buildString {
            append("Контейнер (модели не подаётся): Ogg/")
            append(if (head != null) "Opus" else "не-Opus")
            append(" · ").append(stream.packets.size).append(" пакетов")
            if (dur != null) append(" · ").append("%.1f".format(dur)).append(" с")
            append(" · ").append(if (stream.eos) "цел" else "обрыв в конце")
        }
    }

    // ------------------------------------------------------------------ сборка

    /** Головной пакет OpusHead для сборки своего Ogg — TTS и L2-энкодер
     * (моно, preskip подаётся явно — происхождение см. у вызывающего). */
    fun opusHeadPacket(channels: Int, preSkip: Int, inputRate: Int): ByteArray {
        val b = ByteArray(19)
        "OpusHead".toByteArray(Charsets.US_ASCII).copyInto(b, 0)
        b[8] = 1
        b[9] = channels.toByte()
        le16(b, 10, preSkip)
        le32(b, 12, inputRate)
        le16(b, 16, 0)
        b[18] = 0 // mapping family 0
        return b
    }

    /** Пустой пакет OpusTags для TTS: магия + поставщик + ноль комментариев. */
    fun opusTagsPacket(vendor: String): ByteArray {
        val v = vendor.toByteArray(Charsets.UTF_8)
        val b = ByteArray(8 + 4 + v.size + 4)
        "OpusTags".toByteArray(Charsets.US_ASCII).copyInto(b, 0)
        le32(b, 8, v.size)
        v.copyInto(b, 12)
        le32(b, 12 + v.size, 0)
        return b
    }

    /**
     * Собрать Ogg/Opus: страница OpusHead, страница OpusTags, аудио пакетами
     * по страницам, последняя — EOS. [frames] — пакеты кодека, каждый
     * [samplesPerFrame] отсчётов.
     *
     * ГРАНУЛЫ С PRESKIP (RFC 7845 §4.3): стартовая гранула — preSkip из
     * переданного head (распарсить тем же [opusHead]): «PCM sample position
     * = granule position − pre-skip», гранулы считаются вместе с preskip.
     * Писать гранулы от нуля при ненулевом preskip — расхождение с RFC:
     * читатели (свой [durationSec], [Tags], декодеры) вычитают preskip из
     * гранул и срезают живой старт. Head, который не разобрался, — гранулы
     * от нуля: наш собственный head ([opusHeadPacket]) всегда валиден, в
     * живом пути не встречается.
     */
    fun writeOpus(head: ByteArray, tags: ByteArray, frames: List<ByteArray>, samplesPerFrame: Int): ByteArray {
        val preSkip = opusHead(head)?.preSkip ?: 0
        val serial = 0x55AA0055
        var seq = 0
        val out = ArrayList<ByteArray>()
        out.add(page(listOf(head), serial, seq++, granule = 0, bos = true, eos = false))
        out.add(page(listOf(tags), serial, seq++, granule = 0, bos = false, eos = false))
        var pagePackets = ArrayList<ByteArray>()
        var pageSamples = 0L
        var pageSegs = 0
        var pageBytes = 0
        var carried = preSkip.toLong() // RFC 7845 §4.3: гранулы вместе с preskip
        fun flush(eos: Boolean) {
            if (pagePackets.isEmpty()) return
            out.add(page(pagePackets, serial, seq++, carried, bos = false, eos = eos))
            pagePackets = ArrayList()
            pageSamples = 0
            pageSegs = 0
            pageBytes = 0
        }
        for (f in frames) {
            val segs = f.size / 255 + 1
            if (pagePackets.isNotEmpty() &&
                (pagePackets.size >= 50 || pageSamples >= 48000 ||
                    pageSegs + segs > 255 || pageBytes + f.size > 255 * 255)
            ) flush(false)
            pagePackets.add(f)
            carried += samplesPerFrame
            pageSamples += samplesPerFrame
            pageSegs += segs
            pageBytes += f.size
        }
        flush(true) // последняя страница всегда с EOS; пустые пакеты — страницы не создают
        if (frames.isEmpty()) {
            // ни одного аудиопакета: EOS несёт страница OpusTags — переделываем
            out.removeAt(out.size - 1)
            out.add(page(listOf(tags), serial, 1, granule = 0, bos = false, eos = true))
        }
        var total = 0
        for (p in out) total += p.size
        val all = ByteArray(total)
        var at = 0
        for (p in out) {
            p.copyInto(all, at)
            at += p.size
        }
        return all
    }

    /**
     * Одна страница: лейсы по пакетам (255 — тянется), хвост-ноль закрывает
     * пакет, делящийся на 255; CRC считается с обнулённым полем. Пакет
     * больше 65025 байт или сегментов больше 255 — не собирается (IllegalArgumentException).
     */
    private fun page(
        packets: List<ByteArray>,
        serial: Int,
        seq: Int,
        granule: Long,
        bos: Boolean,
        eos: Boolean,
    ): ByteArray {
        val lacing = ArrayList<Int>()
        for (p in packets) {
            var left = p.size
            while (left >= 255) {
                lacing.add(255)
                left -= 255
            }
            lacing.add(left) // 0 закрывает пакет, делящийся на 255 без остатка
        }
        var payload = 0
        for (p in packets) payload += p.size
        require(payload <= 255 * 255) { "страница: пакетов больше 65025 байт" }
        val out = ByteArray(27 + lacing.size + payload)
        "OggS".toByteArray(Charsets.US_ASCII).copyInto(out, 0)
        out[4] = 0
        out[5] = ((if (bos) 0x02 else 0) or (if (eos) 0x04 else 0)).toByte()
        leLong(out, 6, granule)
        le32(out, 14, serial)
        le32(out, 18, seq)
        out[26] = lacing.size.toByte() // число сегментов — таблица следует сразу
        for (i in lacing.indices) out[27 + i] = lacing[i].toByte()
        var at = 27 + lacing.size
        for (p in packets) {
            p.copyInto(out, at)
            at += p.size
        }
        le32(out, 22, crc32(out))
        return out
    }

    /** CRC страницы: поле CRC (байты 22–25) читается как нули. */
    private fun crcPage(bytes: ByteArray, from: Int, to: Int): Int {
        var c = 0
        fun feed(from: Int, to: Int) {
            for (i in from until to) {
                c = (c shl 8) xor crcTable[((c ushr 24) xor (bytes[i].toInt() and 0xFF)) and 0xFF]
            }
        }
        feed(from, from + 22)
        for (k in 0 until 4) c = (c shl 8) xor crcTable[(c ushr 24) and 0xFF]
        feed(from + 26, to)
        return c
    }

    private fun append(pending: ByteArray?, src: ByteArray, from: Int, len: Int): ByteArray {
        if (len == 0 && pending == null) return ByteArray(0)
        if (len == 0) return pending!!
        val base = pending ?: ByteArray(0)
        val out = ByteArray(base.size + len)
        base.copyInto(out)
        src.copyInto(out, base.size, from, from + len)
        return out
    }

    // --------------------------------------------------------------- байтовые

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

    private fun le16(b: ByteArray, at: Int): Int =
        (b[at].toLong() and 0xFF).toInt() or ((b[at + 1].toLong() and 0xFF) shl 8).toInt()

    private fun le32(b: ByteArray, at: Int): Int =
        (b[at].toLong() and 0xFF).toInt() or ((b[at + 1].toLong() and 0xFF) shl 8).toInt() or
            ((b[at + 2].toLong() and 0xFF) shl 16).toInt() or ((b[at + 3].toLong() and 0xFF) shl 24).toInt()

    private fun leLong(b: ByteArray, at: Int): Long {
        var v = 0L
        for (i in 7 downTo 0) v = (v shl 8) or (b[at + i].toLong() and 0xFF)
        return v
    }

    private fun le16(b: ByteArray, at: Int, v: Int) {
        b[at] = (v and 0xFF).toByte()
        b[at + 1] = ((v shr 8) and 0xFF).toByte()
    }

    private fun le32(b: ByteArray, at: Int, v: Int) {
        b[at] = (v and 0xFF).toByte()
        b[at + 1] = ((v shr 8) and 0xFF).toByte()
        b[at + 2] = ((v shr 16) and 0xFF).toByte()
        b[at + 3] = ((v shr 24) and 0xFF).toByte()
    }

    private fun leLong(b: ByteArray, at: Int, v: Long) {
        for (i in 0 until 8) b[at + i] = ((v shr (8 * i)) and 0xFF).toByte()
    }
}
