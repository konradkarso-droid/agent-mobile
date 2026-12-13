package com.uroboros.audio.jvm

import com.uroboros.audio.Ogg

/**
 * Декод Ogg/Opus → PCM 16 кГц на настольном слое: контейнер разбирает прибор
 * Ogg (чистая логика), пакеты декодирует Concentus — единственный чистый
 * JVM-Opus. Концентус — не зависимость репо, а скачанный бинарник стенда:
 * как у GGUF, вес не лежит в репо — приносит tools/audio/get_concentus.sh.
 * Склейка через рефлексию: стенд собирается и без jar, при его отсутствии
 * декод честно отказывает с причиной, а не падает.
 *
 * ДЕКОД В 16 кГц, НЕ в 48: пороги приборов (провалы, тональность, сетка
 * слов отпечатка) ОБЪЯВЛЕННЫЕ на сетке 16 кГц — декод стенда обязан
 * подавать приборам их сетку, иначе замер «та же запись» на 48 кГц рвётся
 * о чужие ступени слов (поймано дымом замера: 0.000). Opus декодируется в
 * 48 кГц и сводится усреднением по тройкам (бокс-фильтр, без эллиптики):
 * для приборов стенда достаточно, границы объявлены честно. Приложение
 * спросит 16 кГц у MediaCodec сразу — двойного сведения там не будет.
 *
 * ЧЕГО НЕ УМЕЕТ: стерео сводит в моно усреднением (приборы моно);
 * ресемпл — бокс по тройкам, а не фильтр: живой материал с заметной
 * энергией выше 8 кГц получает лёгкое проседание яркости — для замера
 * порогов это честнее, чем чужая сетка; Chained-потоки и мультиплекс —
 * границы прибора Ogg.
 *
 * Где сверено: RoundTrip — круг PCM → Opus → Ogg → PCM против
 * Concentus-энкодера (длины байт-в-байт, огибающая 0.98); живые файлы
 * libopus (ffmpeg) — стендовый прогон; сверка Concentus против libopus
 * — docs/audio.md, «Где сверено».
 */
object OggOpus {

    private const val CONCENTUS = "io.github.jaredmdobson.concentus.OpusDecoder"
    private const val HOW = "нет Concentus — скачай: tools/audio/get_concentus.sh"

    /** Итог декода: PCM 16 кГц моно в −1..1 или причина отказа. */
    sealed class Result {
        data class Ok(val pcm: DoubleArray, val sampleRate: Int) : Result()
        data class Refuse(val reason: String) : Result()
    }

    /** Декодировать файл целиком: контейнер → пакеты → PCM 48 кГц → 16 кГц. */
    fun decode(bytes: ByteArray): Result {
        val stream = Ogg.packets(bytes) ?: return Result.Refuse("не разобрался как Ogg")
        val head = Ogg.opusHead(stream.packets.firstOrNull()?.data ?: ByteArray(0))
            ?: return Result.Refuse("нет заголовка OpusHead")
        return decode(stream, head)
    }

    /**
     * Декод уже разобранного контейнера — тот же шов, что у приложения
     * (Heard.OpusDecoder): стенд подставляет Concentus, Android — MediaCodec.
     */
    fun decode(stream: Ogg.Stream, head: Ogg.OpusHead): Result {
        val decoderClass = try {
            Class.forName(CONCENTUS)
        } catch (e: Throwable) {
            return Result.Refuse(HOW)
        }
        val ctor = decoderClass.getConstructor(Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
        val channels = head.channels.coerceIn(1, 2)
        val decoder = try {
            ctor.newInstance(48000, channels)
        } catch (e: Throwable) {
            return Result.Refuse("Concentus не поднялся: ${e.message ?: e}")
        }
        val decode = decoderClass.getMethod(
            "decode",
            ByteArray::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
            ShortArray::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
        )
        val buf = ShortArray(5760 * channels) // 120 мс на канал — потолок кадра Opus
        val audio = stream.packets.drop(2) // OpusHead и OpusTags — не звук
        val out = ArrayList<Double>(audio.size * 960)
        for (p in audio) {
            val n = try {
                decode.invoke(
                    decoder, p.data, 0, p.data.size, buf, 0, 5760, false,
                ) as Int
            } catch (e: Throwable) {
                return Result.Refuse("Concentus не декодировал пакет: ${e.cause?.message ?: e.message ?: e}")
            }
            if (n <= 0) continue
            for (i in 0 until n) {
                val v = if (channels == 2) (buf[2 * i] + buf[2 * i + 1]) / 2.0 else buf[i].toDouble()
                out.add(v / 32768.0)
            }
        }
        // preskip спереди и хвост за последней гранулой — обрезка по спецификации
        val start = head.preSkip.coerceAtLeast(0)
        val want = ((stream.lastGranule - stream.firstGranule - head.preSkip).coerceAtLeast(0)).toInt()
        val pcmSrc = out.toDoubleArray()
        if (pcmSrc.size <= start) return Result.Refuse("декод тише расчёта: ${pcmSrc.size} сэмплов")
        val len = minOf(pcmSrc.size - start, if (want > 0) want else pcmSrc.size - start)
        return Result.Ok(to16k(pcmSrc, start, len), 16000)
    }

    /** 48 кГц → 16 кГц: усреднение по тройкам (бокс), без фильтров. */
    fun to16k(src: DoubleArray, from: Int, len: Int): DoubleArray {
        val outLen = len / 3
        val out = DoubleArray(outLen)
        for (i in 0 until outLen) {
            out[i] = (src[from + 3 * i] + src[from + 3 * i + 1] + src[from + 3 * i + 2]) / 3.0
        }
        return out
    }

    /** Concentus в classpath? Для меню и честных строк стенда. */
    fun present(): Boolean = try {
        Class.forName(CONCENTUS); true
    } catch (e: Throwable) {
        false
    }
}
