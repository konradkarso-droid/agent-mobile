package com.uroboros.audio.jvm

import com.uroboros.audio.Ogg

/**
 * Декод Ogg/Opus → PCM на настольном слое: контейнер разбирает прибор Ogg
 * (чистая логика), пакеты декодирует Concentus — единственный чистый
 * JVM-Opus. Концентус — не зависимость репо, а скачанный бинарник стенда:
 * как у GGUF, вес не лежит в репо — приносит tools/audio/get_concentus.sh.
 * Склейка через рефлексию: стенд собирается и без jar, при его отсутствии
 * декод честно отказывает с причиной, а не падает.
 *
 * ЧЕГО НЕ УМЕЕТ: стерео сводит в моно усреднением (приборы моно); Opus
 * декодирует на 48 кГц — пересэмплирования нет, приборы принимают свою
 * частоту; Chained-потоки и мультиплекс — границы прибора Ogg.
 *
 * Где сверено: RoundTrip — круг PCM → Opus → Ogg → PCM против
 * Concentus-энкодера; живые файлы libopus (ffmpeg) — стендовый прогон.
 */
object OggOpus {

    private const val CONCENTUS = "io.github.jaredmdobson.concentus.OpusDecoder"
    private const val HOW = "нет Concentus — скачай: tools/audio/get_concentus.sh"

    /** Итог декода: PCM 48 кГц моно в −1..1 или причина отказа. */
    sealed class Result {
        data class Ok(val pcm: DoubleArray, val sampleRate: Int) : Result()
        data class Refuse(val reason: String) : Result()
    }

    /** Декодировать файл целиком: пакеты → PCM, preskip и хвост обрезаны. */
    fun decode(bytes: ByteArray): Result {
        val decoderClass = try {
            Class.forName(CONCENTUS)
        } catch (e: Throwable) {
            return Result.Refuse(HOW)
        }
        val stream = Ogg.packets(bytes) ?: return Result.Refuse("не разобрался как Ogg")
        val head = Ogg.opusHead(stream.packets.firstOrNull()?.data ?: ByteArray(0))
            ?: return Result.Refuse("нет заголовка OpusHead")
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
        val len = minOf(warmLen(pcmSrc.size - start, want), pcmSrc.size - start)
        return Result.Ok(pcmSrc.copyOfRange(start, start + len), 48000)
    }

    private fun warmLen(have: Int, want: Int): Int = if (want > 0) minOf(have, want) else have

    /** Concentus в classpath? Для меню и честных строк стенда. */
    fun present(): Boolean = try {
        Class.forName(CONCENTUS); true
    } catch (e: Throwable) {
        false
    }
}
