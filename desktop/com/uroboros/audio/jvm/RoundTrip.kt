package com.uroboros.audio.jvm

import com.uroboros.audio.Ogg
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

/**
 * Круг стенда: PCM → Opus (Concentus-энкодер) → Ogg (прибор Ogg.writeOpus)
 * → файл → Ogg.packets → OggOpus.decode → PCM; формы сверяются корреляцией.
 * Живая проверка, что и сборка, и разбор, и декод дышат вместе — без
 * единого файла из интернета. Запуск:
 *
 *   kotlin com.uroboros.audio.jvm.RoundTrip [out.ogg]
 *
 * ЧЕГО НЕ УМЕЕТ: это не тест порогов и не живая разметка — круг меряет
 * транспорт, не качество звука; сигнал тональный (шум Opus не сохраняет
 * по форме); корреляция печатается числом, приговор оставлен человеку.
 */
object RoundTrip {

    @JvmStatic
    fun main(args: Array<String>) {
        val outPath = args.firstOrNull() ?: "/tmp/roundtrip.ogg"
        // тональный сигнал 48 кГц: синус 220 Гц с вибрато и огибающей — Opus
        // сохраняет форму тонов (шум — нет), круг меряет транспорт, не кодек
        val rnd = Random(7)
        val sr = 48000
        val pcm = DoubleArray(sr * 6) { i ->
            val t = i / sr.toDouble()
            val vib = sin(2 * PI * (220 + 6 * sin(2 * PI * 5 * t)) * t)
            val env = 0.4 + 0.3 * sin(2 * PI * 0.5 * t)
            vib * env + 0.02 * (rnd.nextDouble() * 2 - 1)
        }
        val encClass = try {
            Class.forName("io.github.jaredmdobson.concentus.OpusEncoder")
        } catch (e: Throwable) {
            println("круг: ${OggOpus.present().let { if (it) "энкодер" else "нет Concentus" }} — скачай: tools/audio/get_concentus.sh")
            return
        }
        val appEnum = Class.forName("io.github.jaredmdobson.concentus.OpusApplication")
            .getField("OPUS_APPLICATION_VOIP").get(null)
        val encoder = encClass
            .getConstructor(
                Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
                Class.forName("io.github.jaredmdobson.concentus.OpusApplication"),
            ).newInstance(48000, 1, appEnum)
        val encode = encClass.getMethod(
            "encode",
            ShortArray::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
            ByteArray::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
        )
        val frame = 960 // 20 мс на 48 кГц
        val frames = ArrayList<ByteArray>(pcm.size / frame)
        var at = 0
        while (at < pcm.size) {
            val take = minOf(frame, pcm.size - at)
            val chunk = ShortArray(frame) { i ->
                if (i < take) (pcm[at + i].coerceIn(-1.0, 1.0) * 32767).toInt().toShort() else 0
            }
            val out = ByteArray(1275) // потолок пакета Opus 20 мс
            val n = encode.invoke(encoder, chunk, 0, frame, out, 0, out.size) as Int
            if (n > 0) frames.add(out.copyOf(n))
            at += take
        }
        val head = Ogg.opusHeadPacket(channels = 1, preSkip = 312, inputRate = sr)
        val tags = Ogg.opusTagsPacket("стенд круга")
        val file = Ogg.writeOpus(head, tags, frames, frame)
        File(outPath).writeBytes(file)
        println("собран $outPath: ${file.size} байт · ${frames.size} аудиопакетов")

        val back = OggOpus.decode(file)
        when (back) {
            is OggOpus.Result.Refuse -> println("декод отказал: ${back.reason}")
            is OggOpus.Result.Ok -> {
                // декод даёт 16 кГц (сетка приборов) — оригинал сводим той же
                // тройкой: транспорт меряют 1) длины, 2) корреляция ОГИБАЮЩЕЙ
                // (10 мс, фазонезависима), 3) сэмплы при найденном лаге — для
                // сведения (вибрато ловит ложные пики на периодах сигнала)
                val trimmed48 = pcm.copyOfRange(312, pcm.size)
                val trimmed = OggOpus.to16k(trimmed48, 0, trimmed48.size)
                if (trimmed.size != back.pcm.size) {
                    println("круг: длины НЕ сошлись: ${trimmed.size} против ${back.pcm.size} — транспорт ПОЛОМАН")
                    return
                }
                println("круг: длины сошлись — ${back.pcm.size} сэмплов (16 кГц)")
                val eA = envelope(trimmed)
                val eB = envelope(back.pcm)
                var bestEnv = 0.0 to 0
                for (lag in -3..3) {
                    val r = pearson(eA, eB, (lag + 10).coerceAtLeast(0), 10, minOf(eA.size, eB.size) - 20)
                    if (r > bestEnv.first) bestEnv = r to lag
                }
                val sampleR = bestCorrelation(trimmed, back.pcm)
                println(
                    "круг: огибающая %.4f (сдвиг ${bestEnv.second}) · по сэмплам %.4f при лаге ${sampleR.second}"
                        .format(bestEnv.first, sampleR.first) +
                        (if (bestEnv.first > 0.95) " — транспорт цел" else " — ПРОВЕРЬ УШАМИ"),
                )
            }
        }
    }

    /** Огибающая: скользящее RMS окном 10 мс (160 отсчётов на 16 кГц). */
    private fun envelope(x: DoubleArray): DoubleArray {
        val w = 160
        val out = DoubleArray(x.size / w)
        for (k in out.indices) {
            var s = 0.0
            for (i in 0 until w) s += x[k * w + i] * x[k * w + i]
            out[k] = kotlin.math.sqrt(s / w)
        }
        return out
    }

    /** Пирсон двух сигналов с поиском фазы в ±20 мс (16 кГц): пик и его лаг. */
    private fun bestCorrelation(a: DoubleArray, b: DoubleArray): Pair<Double, Int> {
        val m = minOf(a.size, b.size) - 3200 // края (вибрато-старт, хвост) не меряем
        if (m <= 16000) return 0.0 to 0
        var bestR = 0.0
        var bestLag = 0
        var lag = -320
        while (lag <= 320) {
            val r = pearson(a, b, 1600 + lag, 1600, m)
            if (r > bestR) { bestR = r; bestLag = lag }
            lag += 8
        }
        lag = bestLag - 8
        while (lag <= bestLag + 8) { // тонкая фаза вокруг найденного пика
            val r = pearson(a, b, 1600 + lag, 1600, m)
            if (r > bestR) { bestR = r; bestLag = lag }
            lag++
        }
        return bestR to bestLag
    }

    private fun pearson(a: DoubleArray, b: DoubleArray, a0: Int, b0: Int, n: Int): Double {
        if (a0 < 0 || a0 + n > a.size || b0 + n > b.size) return 0.0
        var sa = 0.0; var sb = 0.0; var dot = 0.0
        for (i in 0 until n) { val x = a[a0 + i]; val y = b[b0 + i]; sa += x * x; sb += y * y; dot += x * y }
        return if (sa == 0.0 || sb == 0.0) 0.0 else dot / (kotlin.math.sqrt(sa) * kotlin.math.sqrt(sb))
    }
}
