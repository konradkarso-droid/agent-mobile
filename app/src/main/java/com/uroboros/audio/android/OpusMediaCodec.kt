package com.uroboros.audio.android

import android.media.MediaCodec
import android.media.MediaFormat
import com.uroboros.audio.Decimate3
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
 * КАК СЧИТАЕТСЯ. Декодеру отдаются три служебных буфера: OpusHead (csd-0, с
 * магией), задержка кодека (csd-1) и запас на перемотку (csd-2). Все три нужны:
 * по исходникам системного c2.android.opus.decoder (C2SoftOpusDec) он берёт
 * первыми тремя входами служебные, и если csd-1 и csd-2 не заданы, принимает
 * за них первые два ЗВУКОВЫХ пакета: пакет короче восьми байт (тишина) роняет
 * кодек, более длинный съедается молча.
 * Задержка передаётся нулевой: preskip режет trim() ниже, как в стенде, и
 * декодер не должен срезать его второй раз. Звуковые пакеты идут со второго
 * (OpusHead и OpusTags — не звук), декод всегда 48 кГц — Opus внутри такой.
 * Выход сводится в моно усреднением каналов и делится на два ручья до 16 кГц (разбор тракта, PR #254,
 * замечание A):
 *  - приборы слуха — «бокс-3», усреднение по тройкам: черты AudioKind
 *    (MUSIC_TOP 33%, PAUSE_MIN 2%) ЗАМЕРЕНЫ на этой сетке, чужой ресемпл
 *    рвал бы щель замера;
 *  - движок слов — честный даунсэмпл [Decimate3] (FIR-63): бокс давит
 *    выше 8 кГц всего на 3.5 дБ и заворачивает верх в полосу согласных
 *    (с/ш/ф/х/ц/т) — шипящие читались хуже, чем могли бы.
 * Слияние ручьёв — решение будущего перемера черт на 32 файлах владельца
 * (PR #254, §6), не этого шва. preskip спереди и хвост за последней
 * гранулой обрезаются по спецификации — как у Concentus-шва, байт-в-байт
 * на бокс-ручье.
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

    /** Запас на перемотку по RFC 7845: 80 мс. Нужен декодеру только при перемотке. */
    private const val SEEK_PREROLL_NS = 80_000_000L

    /** Шаг временной метки пакета, мкс. Метки нужны кодеку лишь по возрастанию. */
    private const val PACKET_US = 20_000L

    /** Где остановился разбор: идёт в строку отказа, чтобы с телефона было видно этап. */
    private class Stage {
        var text = "создание"
    }

    override fun decode(stream: Ogg.Stream, head: Ogg.OpusHead): Heard.Decode {
        val headBytes = stream.packets.firstOrNull()?.data
            ?: return Heard.Decode.Refused("нет пакета заголовка")
        val stage = Stage()
        val codec = try {
            MediaCodec.createDecoderByType(MIME)
        } catch (e: Exception) {
            return Heard.Decode.Refused("на устройстве нет декодера opus (${describe(e)})")
        }
        try {
            val channels = head.channels.coerceIn(1, 2)
            val format = MediaFormat.createAudioFormat(MIME, OPUS_RATE, channels)
            format.setByteBuffer("csd-0", ByteBuffer.wrap(headBytes))
            format.setByteBuffer("csd-1", ByteBuffer.wrap(Ogg.nanosLe(0L)))
            format.setByteBuffer("csd-2", ByteBuffer.wrap(Ogg.nanosLe(SEEK_PREROLL_NS)))
            stage.text = "настройка"
            codec.configure(format, null, null, 0)
            stage.text = "запуск"
            codec.start()
            val pcm = drain(codec, stream, stage)
                ?: return Heard.Decode.Refused("декод opus: не дождался конца — кодек не отдал EOS за срок")
            val mono = mono(pcm, channels)
            val (from, len) = trim(mono, stream, head)
            return Heard.Decode.Pcm(box16(mono, from, len), Decimate3.of(mono, from, len))
        } catch (e: Exception) {
            return Heard.Decode.Refused("декод opus (${stage.text}): ${describe(e)}")
        } finally {
            runCatching { codec.stop() }
            runCatching { codec.release() }
        }
    }

    /** Тип сбоя, его текст и, если это ошибка кодека, код с пояснением системы. */
    private fun describe(e: Exception): String = buildString {
        append(e.javaClass.simpleName)
        e.message?.takeIf { it.isNotBlank() }?.let { append(": ").append(it.take(80)) }
        if (e is MediaCodec.CodecException) {
            append(" [код ").append(e.errorCode).append(", ").append(e.diagnosticInfo.take(80)).append(']')
        }
    }

    private fun drain(codec: MediaCodec, stream: Ogg.Stream, stage: Stage): ShortArray? {
        val audio = stream.packets.drop(2)
        // Стенный предел циклу: если кодек не отдаст EOS (битый хвост,
        // вендорный декодер), while крутился бы вечно — ещё один источник
        // Комы на пути голосового (разбор тракта, PR #254, замечание H).
        // Предел — 10× длительности по гранулам, минимум 5 с, потолок
        // 2 минуты: честный отказ строкой, не пустота.
        val durMs = ((stream.lastGranule - stream.firstGranule).coerceAtLeast(0)) / 48
        val budgetMs = (durMs * 10).coerceIn(5_000L, 120_000L)
        val deadline = System.nanoTime() + budgetMs * 1_000_000
        val out = ByteArrayOutputStream(audio.size * 4)
        var fed = 0
        var eosQueued = false
        var eosSeen = false
        val info = MediaCodec.BufferInfo()
        while (!eosSeen) {
            if (System.nanoTime() > deadline) return null
            if (!eosQueued) {
                stage.text = "вход ${fed + 1} из ${audio.size}"
                val inIdx = codec.dequeueInputBuffer(TIMEOUT_US)
                if (inIdx >= 0) {
                    val buf = codec.getInputBuffer(inIdx) ?: break
                    buf.clear()
                    if (fed < audio.size) {
                        val p = audio[fed].data
                        buf.put(p)
                        codec.queueInputBuffer(inIdx, 0, p.size, fed * PACKET_US, 0)
                        fed++
                    } else {
                        codec.queueInputBuffer(inIdx, 0, 0, fed * PACKET_US, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        eosQueued = true
                    }
                }
            }
            stage.text = if (eosQueued) "ожидание конца" else "выход после пакета $fed из ${audio.size}"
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

    /** Диапазон живого звука [from, from+len) после preskip и хвоста — тот
     * же у обоих ручьёв: бокс и FIR обязаны резать одинаково, иначе слова
     * расходились бы с вердиктом по времени. */
    private fun trim(pcm: ShortArray, stream: Ogg.Stream, head: Ogg.OpusHead): IntArray {
        val start = head.preSkip.coerceAtLeast(0)
        val want = ((stream.lastGranule - stream.firstGranule - head.preSkip).coerceAtLeast(0)).toInt()
        val from = minOf(start.toLong(), pcm.size.toLong()).toInt()
        val len = if (want > 0) minOf(want, pcm.size - from) else pcm.size - from
        return intArrayOf(from, len.coerceAtLeast(0))
    }

    /** Ручей приборов слуха: бокс-3 — сетка, на которой замерены черты
     * (MUSIC_TOP, PAUSE_MIN). НЕ переключать на FIR без перемера 32 файлов
     * владельца (PR #254, §6). */
    private fun box16(pcm: ShortArray, from: Int, len: Int): DoubleArray {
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
