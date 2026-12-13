package com.uroboros.audio.android

import android.media.MediaCodec
import android.media.MediaFormat
import com.uroboros.audio.Heard
import com.uroboros.audio.Ogg
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Платформенный декодер Ogg/Opus в PCM 16 кГц для Android — шов
 * [Heard.OpusDecoder]: контейнер уже разобран прибором Ogg (чистая логика),
 * здесь байты Opus отдаёт MediaCodec — системный декодер без новых весов
 * в APK (ARCHITECTURE §7: бинарники не кладём, платформа даёт).
 *
 * ЗАЧЕМ. Строка ленты о голосовом (audio.Heard) с чертами, решёнными живым
 * замером, обязана добираться до PCM — контейнерные гранулы длительность
 * несут, а провалы и тональность — нет. Настольный стенд подставляет
 * Concentus тем же контрактом (desktop/…/OggOpus и блок «СТРОКА ЛЕНТЫ»
 * у Measure); здесь его роль исполняет MediaCodec — один шов, две
 * платформы, одна строка.
 *
 * КАК СЧИТАЕТСЯ. OpusHead идёт в csd-0 (с магией, как ждёт c2.android.opus),
 * звуковые пакеты — со второго (OpusHead и OpusTags — не звук), декод
 * всегда 48 кГц — Opus внутри такой. Выход сводится в моно усреднением
 * каналов и усреднением по тройкам до 16 кГц — сетка приборов
 * [AudioKind.SAMPLE_RATE], тот же бокс-фильтр, что у Concentus-шва: пороги
 * замерены на этой сетке, чужой ресемпл рвал бы щель замера. preskip
 * спереди и хвост за последней гранулой обрезаются по спецификации — как
 * у Concentus-шва, байт-в-байт.
 *
 * ЧЕГО НЕ УМЕЕТ / ГДЕ СВЕРЕНО. Синтетика и живые файлы — стендом
 * (RoundTrip, CrossCheck16, замер «СТРОКА ЛЕНТЫ»: строка сходится с
 * метками 30 из 30 живых Ogg); сам MediaCodec-прогон — только на
 * устройстве: в JVM-тестах его нет. Отказ любого шага приходит строкой
 * причины — слух молчит, длительность остаётся. Декодер зависит от
 * устройства: нет декодера opus — честный отказ, не пустота. Файл —
 * платформенный слой L2 (канал A прибора аудита): чистый audio-пакет
 * остаётся без Android.
 */

object OpusMediaCodec : Heard.OpusDecoder {

    private const val MIME = MediaFormat.MIMETYPE_AUDIO_OPUS
    private const val OPUS_RATE = 48000
    private const val TIMEOUT_US = 11_000L

    override fun decode(stream: Ogg.Stream, head: Ogg.OpusHead): Heard.Decode {
        val headBytes = stream.packets.firstOrNull()?.data
            ?: return Heard.Decode.Refused("нет пакета заголовка")
        val codec = try {
            MediaCodec.createDecoderByType(MIME)
        } catch (e: Exception) {
            return Heard.Decode.Refused("на устройстве нет декодера opus")
        }
        try {
            val channels = head.channels.coerceIn(1, 2)
            val format = MediaFormat.createAudioFormat(MIME, OPUS_RATE, channels)
            format.setByteBuffer("csd-0", ByteBuffer.wrap(headBytes))
            codec.configure(format, null, null, 0)
            codec.start()
            return Heard.Decode.Pcm(to16k(mono(drain(codec, stream), channels), stream, head))
        } catch (e: Exception) {
            return Heard.Decode.Refused("декод opus: ${e.javaClass.simpleName}")
        } finally {
            runCatching { codec.stop() }
            runCatching { codec.release() }
        }
    }

    private fun drain(codec: MediaCodec, stream: Ogg.Stream): ShortArray {
        val audio = stream.packets.drop(2)
        val out = ByteArrayOutputStream(audio.size * 4)
        var fed = 0
        var eosQueued = false
        var eosSeen = false
        val info = MediaCodec.BufferInfo()
        while (!eosSeen) {
            if (!eosQueued) {
                val inIdx = codec.dequeueInputBuffer(TIMEOUT_US)
                if (inIdx >= 0) {
                    val buf = codec.getInputBuffer(inIdx) ?: break
                    buf.clear()
                    if (fed < audio.size) {
                        val p = audio[fed++].data
                        buf.put(p)
                        codec.queueInputBuffer(inIdx, 0, p.size, 0, 0)
                    } else {
                        codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        eosQueued = true
                    }
                }
            }
            val outIdx = codec.dequeueOutputBuffer(info, TIMEOUT_US)
            if (outIdx >= 0) {
                if (info.size > 0) {
                    val buf = codec.getOutputBuffer(outIdx)
                    if (buf != null) {
                        val chunk = ByteArray(info.size)
                        buf.position(info.offset)
                        buf.get(chunk)
                        out.write(chunk)
                    }
                }
                codec.releaseOutputBuffer(outIdx, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) eosSeen = true
            }
        }
        val bytes = out.toByteArray()
        val shorts = ShortArray(bytes.size / 2)
        ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder()).asShortBuffer().get(shorts)
        return shorts
    }

    private fun mono(pcm: ShortArray, channels: Int): ShortArray {
        if (channels < 2) return pcm
        val out = ShortArray(pcm.size / 2)
        for (i in out.indices) out[i] = ((pcm[2 * i] + pcm[2 * i + 1]) / 2).toShort()
        return out
    }

    private fun to16k(pcm: ShortArray, stream: Ogg.Stream, head: Ogg.OpusHead): DoubleArray {
        val start = head.preSkip.coerceAtLeast(0)
        val want = ((stream.lastGranule - stream.firstGranule - head.preSkip).coerceAtLeast(0)).toInt()
        val from = minOf(start.toLong(), pcm.size.toLong()).toInt()
        val len = if (want > 0) minOf(want, pcm.size - from) else pcm.size - from
        if (len <= 0) return DoubleArray(0)
        val n = len / 3
        val out = DoubleArray(n)
        for (i in 0 until n) {
            val a = pcm[from + 3 * i]
            val b = pcm[from + 3 * i + 1]
            val c = pcm[from + 3 * i + 2]
            out[i] = ((a + b + c) / 3.0) / 32768.0
        }
        return out
    }
}
