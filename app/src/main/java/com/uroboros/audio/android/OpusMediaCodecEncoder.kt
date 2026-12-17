package com.uroboros.audio.android

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.SystemClock
import android.util.Log
import com.uroboros.audio.Ogg
import com.uroboros.audio.OpusEncoder
import com.uroboros.audio.Resample
import java.nio.ByteOrder

/**
 * Android L2-реализация шва Opus: MediaCodec с 48 кГц, моно и кадром
 * 20 мс (960 отсчётов). Заголовок OpusHead не читается из csd-0 и не
 * валидируется — собираем сами строителем Ogg.opusHeadPacket — тот же
 * путь, что у TTS; preskip — объявленная константа [PRE_SKIP] с
 * происхождением. Отсутствие кодека и недоход до EOS — отказ с причиной
 * и именем кодека, не пустой успешный результат.
 */
object OpusMediaCodecEncoder : OpusEncoder {

    private const val TAG = "OpusMediaCodecEncoder"
    private const val MIME = MediaFormat.MIMETYPE_AUDIO_OPUS
    private const val RATE = OpusEncoder.SAMPLE_RATE
    private const val FRAME_SAMPLES = OpusEncoder.FRAME_SAMPLES
    private const val FRAME_BYTES = FRAME_SAMPLES * 2
    private const val FRAME_US = 20_000L
    private const val BIT_RATE = 32_000
    private const val TIMEOUT_US = 10_000L
    private const val DEADLINE_FLOOR_MS = 5_000L
    private const val DEADLINE_CEILING_MS = 120_000L

    /**
     * Preskip нашего OpusHead: 312 отсчётов 48 кГц = 6.5 мс — объявленная
     * алгоритмическая задержка libopus; то же значение платформенный
     * c2-энкодер кладёт в csd-0 через OPUS_GET_LOOKAHEAD. Происхождение —
     * не догадка: реальную задержку конкретного кодека меряем живым
     * прослушиванием (чек-лист OPUS_HEAD_2026-12-17) — если старт
     * голосового подъеден, константу правим по замеру, не наугад.
     */
    private const val PRE_SKIP = 312

    override fun encode(pcm48k: FloatArray): OpusEncoder.Result {
        if (pcm48k.isEmpty()) return OpusEncoder.Result.Refused("нет PCM для кодирования")
        if (pcm48k.any { !it.isFinite() }) return OpusEncoder.Result.Refused("PCM содержит нечисловое значение")
        val codecs = try {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { info ->
                info.isEncoder && info.supportedTypes.any { it.equals(MIME, ignoreCase = true) }
            }
        } catch (e: Exception) {
            return OpusEncoder.Result.Refused("список кодеков opus недоступен: ${e.javaClass.simpleName}")
        }
        if (codecs.isEmpty()) return OpusEncoder.Result.Refused("на устройстве нет кодека opus")

        val failures = ArrayList<String>(codecs.size)
        for (info in codecs) {
            when (val encoded = encodeWith(info, pcm48k)) {
                is OpusEncoder.Result.Encoded -> return encoded
                is OpusEncoder.Result.Refused -> failures += "${info.name}: ${encoded.why}"
            }
        }
        return OpusEncoder.Result.Refused("кодирование opus не удалось: ${failures.joinToString("; ")}")
    }

    private fun encodeWith(info: MediaCodecInfo, pcm: FloatArray): OpusEncoder.Result {
        var codec: MediaCodec? = null
        var started = false
        try {
            codec = MediaCodec.createByCodecName(info.name)
            val format = MediaFormat.createAudioFormat(MIME, RATE, 1).apply {
                setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, FRAME_BYTES)
                setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            }
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            started = true

            val frameCountLong = (pcm.size.toLong() + FRAME_SAMPLES - 1L) / FRAME_SAMPLES
            if (frameCountLong > Int.MAX_VALUE) return OpusEncoder.Result.Refused("запись слишком длинная")
            val frameCount = frameCountLong.toInt()
            val durationMs = (pcm.size.toLong() * 1000 + RATE - 1) / RATE
            val deadlineMs = (durationMs * 10).coerceIn(DEADLINE_FLOOR_MS, DEADLINE_CEILING_MS)
            val frameDurationUs = frameCountLong * FRAME_US
            val startedAt = SystemClock.elapsedRealtime()
            val frames = ArrayList<ByteArray>(frameCount)
            var tags: ByteArray? = null
            var fed = 0
            var eosQueued = false
            var eosSeen = false
            val outputInfo = MediaCodec.BufferInfo()

            while (!eosSeen) {
                if (SystemClock.elapsedRealtime() - startedAt > deadlineMs) {
                    return OpusEncoder.Result.Refused("кодек не дошёл до EOS за $deadlineMs мс")
                }
                if (!eosQueued) {
                    val inputIndex = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (inputIndex >= 0) {
                        val input = codec.getInputBuffer(inputIndex)
                            ?: return OpusEncoder.Result.Refused("входной буфер кодека пуст")
                        input.clear()
                        input.order(ByteOrder.nativeOrder())
                        if (fed < frameCount) {
                            if (input.remaining() < FRAME_BYTES) {
                                return OpusEncoder.Result.Refused("входной буфер короче кадра $FRAME_SAMPLES")
                            }
                            val from = fed.toLong() * FRAME_SAMPLES
                            for (i in 0 until FRAME_SAMPLES) {
                                val sample = if (from + i < pcm.size) pcm[(from + i).toInt()] else 0f
                                val short = (sample.coerceIn(-1f, 1f) * 32768f)
                                    .toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                                input.putShort(short.toShort())
                            }
                            codec.queueInputBuffer(inputIndex, 0, FRAME_BYTES, fed * FRAME_US, 0)
                            fed++
                        } else {
                            codec.queueInputBuffer(
                                inputIndex, 0, 0, frameDurationUs,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            eosQueued = true
                        }
                    }
                }

                when (val outputIndex = codec.dequeueOutputBuffer(outputInfo, TIMEOUT_US)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        // csd-0 не читаем: голову собираем сами (Ogg.opusHeadPacket)
                        val outputFormat = codec.outputFormat
                        tags = bytes(outputFormat, "csd-1")?.takeIf(::isOpusTags) ?: tags
                    }
                    MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED,
                    MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    else -> if (outputIndex >= 0) {
                        try {
                            if (outputInfo.size > 0) {
                                val output = codec.getOutputBuffer(outputIndex)
                                    ?: return OpusEncoder.Result.Refused("выходной буфер кодека пуст")
                                val from = outputInfo.offset
                                val size = outputInfo.size
                                if (from < 0 || size < 0 || from.toLong() + size > output.limit()) {
                                    return OpusEncoder.Result.Refused("выходной пакет кодека за границами буфера")
                                }
                                val data = ByteArray(size)
                                output.position(from)
                                output.get(data)
                                if (outputInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                                    if (isOpusTags(data)) tags = data
                                } else if (data.isNotEmpty()) {
                                    frames += data
                                }
                            }
                        } finally {
                            codec.releaseOutputBuffer(outputIndex, false)
                        }
                        eosSeen = outputInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    }
                }
            }

            if (frames.isEmpty()) return OpusEncoder.Result.Refused("кодек не вернул звуковых пакетов")
            return OpusEncoder.Result.Encoded(
                head = Ogg.opusHeadPacket(channels = 1, preSkip = PRE_SKIP, inputRate = RATE),
                tags = tags ?: Ogg.opusTagsPacket("agent-mobile"),
                frames = frames,
            )
        } catch (e: Exception) {
            Log.e(TAG, "кодек ${info.name} отказал: ${e.javaClass.simpleName}", e)
            return OpusEncoder.Result.Refused("${e.javaClass.simpleName}: ${e.message ?: "без пояснения"}")
        } finally {
            if (started) runCatching { codec?.stop() }
            runCatching { codec?.release() }
        }
    }

    private fun bytes(format: MediaFormat, key: String): ByteArray? {
        if (!format.containsKey(key)) return null
        val source = format.getByteBuffer(key)?.duplicate() ?: return null
        val result = ByteArray(source.remaining())
        source.get(result)
        return result
    }

    private fun isOpusTags(data: ByteArray): Boolean =
        data.size >= 8 && String(data, 0, 8, Charsets.US_ASCII) == "OpusTags"
}
