package com.uroboros.audio

/**
 * Чтение и запись WAV (моно, PCM 16 бит) — тиски для стенда: в них удобно
 * зажать живой вход, чтобы прогонять приборы по CHECKLIST на одних и тех же
 * байтах. Чистая логика, платформы нет. В приложении читает их системный
 * шов голоса (audio.android.SystemVoice): синтез Android отдаёт WAV — тот
 * же парсер, что у стенда, читает его в PCM.
 *
 * ЧЕГО НЕ УМЕЕТ: всё, кроме моно PCM16 — стерео, 8/24/32 бита, float,
 * расширения: не читает и не пишет, возвращает null на чужое; WAV больше
 * 4 ГБ не соберётся по формату (RIFF-размеры 32-битные).
 *
 * Где сверено: WavTest — круг «записал → прочитал» не теряет ни отсчёта.
 */
object Wav {

    /** Прочитать моно PCM16. null — чужой формат или битые байты. */
    fun read(bytes: ByteArray): Pair<DoubleArray, Int>? {
        if (bytes.size < 44 || String(bytes, 0, 4, Charsets.US_ASCII) != "RIFF" ||
            String(bytes, 8, 4, Charsets.US_ASCII) != "WAVE"
        ) return null
        var pos = 12
        var data: ShortArray? = null
        var rate = 0
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4, Charsets.US_ASCII)
            val size = le32(bytes, pos + 4)
            val body = pos + 8
            if (body + size > bytes.size) return null
            when (id) {
                "fmt " -> {
                    if (size < 16) return null
                    val fmt = le16(bytes, body)
                    val channels = le16(bytes, body + 2)
                    val bits = le16(bytes, body + 14)
                    if (fmt != 1 || channels != 1 || bits != 16) return null
                    rate = le32(bytes, body + 4)
                }
                "data" -> {
                    data = ShortArray(size / 2) { i ->
                        (((bytes[body + 2 * i + 1].toInt() and 0xFF) shl 8) or
                            (bytes[body + 2 * i].toInt() and 0xFF)).toShort()
                    }
                }
            }
            pos = body + size + (size and 1) // чанки выровнены на чётный байт
        }
        val d = data ?: return null
        if (rate <= 0) return null
        return DoubleArray(d.size) { d[it] / 32767.0 } to rate
    }

    /** Записать моно PCM16. Шкала входа −1..1, обрезается по границам. */
    fun write(pcm: DoubleArray, sampleRate: Int): ByteArray {
        val dataSize = pcm.size * 2
        val out = ByteArray(44 + dataSize)
        "RIFF".toByteArray(Charsets.US_ASCII).copyInto(out, 0)
        le32(out, 4, 36 + dataSize)
        "WAVE".toByteArray(Charsets.US_ASCII).copyInto(out, 8)
        "fmt ".toByteArray(Charsets.US_ASCII).copyInto(out, 12)
        le32(out, 16, 16)
        le16(out, 20, 1)
        le16(out, 22, 1)
        le32(out, 24, sampleRate)
        le32(out, 28, sampleRate * 2)
        le16(out, 32, 2)
        le16(out, 34, 16)
        "data".toByteArray(Charsets.US_ASCII).copyInto(out, 36)
        le32(out, 40, dataSize)
        for (i in pcm.indices) {
            val v = (pcm[i].coerceIn(-1.0, 1.0) * 32767.0).let { kotlin.math.round(it) }.toInt()
            out[44 + 2 * i] = (v and 0xFF).toByte()
            out[45 + 2 * i] = ((v shr 8) and 0xFF).toByte()
        }
        return out
    }

    private fun le16(b: ByteArray, at: Int) =
        (b[at].toLong() and 0xFF).toInt() or ((b[at + 1].toLong() and 0xFF) shl 8).toInt()

    private fun le32(b: ByteArray, at: Int) =
        (b[at].toLong() and 0xFF).toInt() or ((b[at + 1].toLong() and 0xFF) shl 8).toInt() or
            ((b[at + 2].toLong() and 0xFF) shl 16).toInt() or ((b[at + 3].toLong() and 0xFF) shl 24).toInt()

    private fun le32(b: ByteArray, at: Int, v: Int) {
        b[at] = (v and 0xFF).toByte()
        b[at + 1] = ((v shr 8) and 0xFF).toByte()
        b[at + 2] = ((v shr 16) and 0xFF).toByte()
        b[at + 3] = ((v shr 24) and 0xFF).toByte()
    }

    private fun le16(b: ByteArray, at: Int, v: Int) {
        b[at] = (v and 0xFF).toByte()
        b[at + 1] = ((v shr 8) and 0xFF).toByte()
    }
}
