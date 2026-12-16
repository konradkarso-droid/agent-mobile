package com.uroboros.audio.android

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.SystemClock
import android.util.Log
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
 * КАК СЧИТАЕТСЯ. Платформенный декодер opus ждёт ТРИ головных буфера:
 * OpusHead (csd-0), задержку кодека в наносекундах (csd-1) и
 * seek-preroll в наносекундах (csd-2) — те же три кладёт в формат
 * системный OggExtractor (AOSP: OggExtractor.cpp, C2SoftOpusDec.cpp,
 * SoftOpus.cpp). Без csd-1/csd-2 декодер молча съедает первые ДВА
 * аудиопакета как значения задержки, а пакет короче 8 байт — тишина
 * в начале записи, VBR-пакеты в 1–3 байта — валит его в ошибку
 * «Input sample size is too small», и следующий dequeue бросает
 * IllegalStateException: живой дефект врат 2026-12-15, «слух: не
 * услышано — декод opus: IllegalStateException» на голосовом 2 с.
 * Оба — НОЛЬ наносекунд: буферы обязаны присутствовать, но резать по
 * ним нельзя — preskip и хвост уже режет trim(), байт-в-байт с
 * Concentus-швом стендов; preroll нужен только при поиске, которого
 * в тракте нет. Звуковые пакеты идут после OpusHead и OpusTags
 * (первые два пакета контейнера — не звук), декод всегда 48 кГц —
 * Opus внутри такой. Выход сводится в моно усреднением каналов и
 * делится на два ручья до 16 кГц (разбор тракта, PR #254, замечание A):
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
 * устройстве: в JVM-тестах его нет, покрытие не имитируется. Отказ
 * любого шага приходит строкой причины — слух молчит, длительность
 * остаётся; строка несёт исключение с сообщением, номер аудиопакета
 * и имя кодека, полный стек — в logcat по тегу «OpusMediaCodec».
 * drain ограничен стеной: 10× длительности по гранулам, пол 5 с,
 * потолок 2 минуты (замечание H, PR #263); недоход до EOS — честный
 * отказ с причиной, не молчаливый частичный PCM; выход копируется
 * только в границах буфера — вендорный BufferInfo может врать.
 * Пакеты кормятся с pts = 0 — оставлено как было: подозрение
 * зафиксировано, но смена требует сверки на тех же живых Ogg —
 * отдельная задача. Декодер зависит от устройства: нет декодера opus —
 * честный отказ, не пустота. Файл — платформенный слой L2 (канал A
 * прибора аудита): чистый audio-пакет остаётся без Android.
 */

object OpusMediaCodec : Heard.OpusDecoder {

    private const val TAG = "OpusMediaCodec"
    private const val MIME = MediaFormat.MIMETYPE_AUDIO_OPUS
    private const val OPUS_RATE = 48000
    private const val TIMEOUT_US = 11_000L

    /** Головной буфер csd-1/csd-2: int64 наносекунд в нативном порядке
     * байтов — так их читает платформенный декодер (memcpy по int64).
     * Запись по индексу: position остаётся на нуле — через JNI буфер
     * уходит целиком, remaining() не должен быть пуст. */
    private fun ns(value: Long) =
        ByteBuffer.allocate(8).order(ByteOrder.nativeOrder()).putLong(0, value)

    /** Судьба потока из drain: не только байты — дошёл ли кодек до EOS,
     * сколько аудиопакетов скормлено и чем кончилось, если не дошёл:
     * отказ посреди кормления обязан называть пакет, а не молчать
     * частичным PCM (разбор тракта, замечание H). */
    private class Drained(val bytes: ByteArray, val fed: Int, val eos: Boolean, val stopped: String?)

    override fun decode(stream: Ogg.Stream, head: Ogg.OpusHead): Heard.Decode {
        val headBytes = stream.packets.firstOrNull()?.data
            ?: return Heard.Decode.Refused("нет пакета заголовка")
        val codec = try {
            MediaCodec.createDecoderByType(MIME)
        } catch (e: Exception) {
            return Heard.Decode.Refused("на устройстве нет декодера opus")
        }
        // Видны и catch-у: отказ обязан назвать пакет и кодек, даже если
        // случился внутри try — «голый IllegalStateException» нечитаем,
        // чинить вслепую нечем.
        var codecName = "имя кодека неизвестно"
        var drained: Drained? = null
        try {
            val channels = head.channels.coerceIn(1, 2)
            val format = MediaFormat.createAudioFormat(MIME, OPUS_RATE, channels)
            format.setByteBuffer("csd-0", ByteBuffer.wrap(headBytes))
            // Нули, а не реальные значения: буферы обязаны ПРИСУТСТВОВАТЬ,
            // иначе декодер съест первые аудиопакеты как задержку; РЕЗАТЬ
            // по ним нельзя — preskip уже режет trim(), байт-в-байт с
            // Concentus-швом, двойной рез разошёлся бы с стендом.
            format.setByteBuffer("csd-1", ns(0))
            format.setByteBuffer("csd-2", ns(0))
            codec.configure(format, null, null, 0)
            codec.start()
            codecName = runCatching { codec.name }.getOrDefault(codecName)
            // Стенный предел drain: 10× длительности по гранулам, пол 5 с,
            // потолок 2 минуты — замечание H (PR #263); формула прежняя,
            // теперь её превышение несёт причину с пакетом и кодеком.
            val durMs = (stream.lastGranule - stream.firstGranule).coerceAtLeast(0) / 48
            val deadlineMs = (durMs * 10).coerceIn(5_000L, 120_000L)
            drained = drain(codec, stream, deadlineMs)
            if (!drained.eos) return Heard.Decode.Refused(
                "декод opus: ${drained.stopped} · пакет ${drained.fed} из ${stream.packets.size - 2} · кодек $codecName")
            val pcm = shorts(drained.bytes)
            val mono = mono(pcm, channels)
            val (from, len) = trim(mono, stream, head)
            return Heard.Decode.Pcm(box16(mono, from, len), Decimate3.of(mono, from, len))
        } catch (e: Exception) {
            Log.e(TAG, "декод opus отказал · пакет ${drained?.fed ?: 0} из ${stream.packets.size - 2} · кодек $codecName", e)
            return Heard.Decode.Refused(
                "декод opus: ${e.javaClass.simpleName}" +
                    (e.message?.let { ": ${it.take(60)}" } ?: "") +
                    " · пакет ${drained?.fed ?: 0} из ${stream.packets.size - 2}" +
                    " · кодек $codecName")
        } finally {
            runCatching { codec.stop() }
            runCatching { codec.release() }
        }
    }

    private fun drain(codec: MediaCodec, stream: Ogg.Stream, deadlineMs: Long): Drained {
        val audio = stream.packets.drop(2)
        // Стенный предел циклу: если кодек не отдаст EOS (битый хвост,
        // вендорный декодер), while крутился бы вечно — ещё один источник
        // Комы на пути голосового (разбор тракта, PR #254, замечание H).
        // Предел задаётся снаружи; здесь каждая итерация сверяется со
        // стеной, и недоход возвращается причиной, а не молчаливым
        // частичным PCM.
        val startedAt = SystemClock.elapsedRealtime()
        val out = ByteArrayOutputStream(audio.size * 4)
        var fed = 0
        var eosQueued = false
        var eosSeen = false
        val info = MediaCodec.BufferInfo()
        while (!eosSeen) {
            if (SystemClock.elapsedRealtime() - startedAt > deadlineMs)
                return Drained(out.toByteArray(), fed, false, "не дождался конца за $deadlineMs мс")
            if (!eosQueued) {
                val inIdx = codec.dequeueInputBuffer(TIMEOUT_US)
                if (inIdx >= 0) {
                    val buf = codec.getInputBuffer(inIdx)
                        ?: return Drained(out.toByteArray(), fed, false, "входной буфер $inIdx пуст")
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
                        // Копия только в границах буфера: вендорный
                        // BufferInfo может врать offset/size — копирование
                        // на веру било бы само себя за пределами буфера.
                        val from = info.offset.coerceIn(0, buf.limit())
                        val take = minOf(info.size, buf.limit() - from).coerceAtLeast(0)
                        val chunk = ByteArray(take)
                        buf.position(from)
                        buf.get(chunk)
                        out.write(chunk)
                    }
                }
                codec.releaseOutputBuffer(outIdx, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) eosSeen = true
            }
        }
        return Drained(out.toByteArray(), fed, true, null)
    }

    /** Байты PCM16 нативного порядка → ShortArray; нечётный хвост
     * отбрасывается — кодек отдаёт только целые отсчёты. */
    private fun shorts(bytes: ByteArray): ShortArray {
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
