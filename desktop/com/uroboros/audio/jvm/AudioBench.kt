package com.uroboros.audio.jvm

import com.uroboros.audio.AudioKind
import com.uroboros.audio.Fingerprint
import com.uroboros.audio.Ogg
import com.uroboros.audio.Tags
import com.uroboros.audio.Tracks
import com.uroboros.audio.VoicedParts
import com.uroboros.audio.Wav
import java.io.File

/**
 * Стенд настольного слоя: прогнать файл по приборам и напечатать их строки
 * «Подробно» — те же строки, что увидит экран агента. Понимает WAV моно
 * PCM16 и Ogg/Opus (голосовое Telegram): контейнер разбирает прибор Ogg,
 * пакеты декодирует Concentus (скачанный jars стенда, см. OggOpus). Запуск:
 *
 *   kotlin com.uroboros.audio.jvm.AudioBench файл.{wav,ogg,opus} [--играть]
 *
 * ЧЕГО НЕ УМЕЕТ: без Concentus декод Ogg отказывает с причиной — приборы
 * PCM (слух, участки, просодия) молчат, контейнер и теги печатаются; ASR не
 * гоняет — движка нет, и строка это скажет.
 */
object AudioBench {

    @JvmStatic
    fun main(args: Array<String>) {
        val measureIdx = args.indexOf("--замер")
        if (measureIdx >= 0) {
            val dir = args.getOrNull(measureIdx + 1) ?: run { println("замер: не назван каталог (AudioBench --замер каталог)"); return }
            Measure.run(dir)
            return
        }
        val path = args.firstOrNull { !it.startsWith("--") }
            ?: run { println("путь к файлу: AudioBench файл.{wav,ogg,opus} [--играть] · или --замер каталог"); return }
        val bytes = File(path).readBytes()
        val parsed = Wav.read(bytes)
        val (pcm, sr) = when {
            parsed != null -> parsed
            else -> decodeOgg(bytes)
        }
        if (pcm == null) {
            println("PCM нет: приборы PCM молчат — контейнер и теги ниже, если читаются")
        } else {
            val total = pcm.size / sr.toDouble()
            println("файл: $path · ${"%.1f".format(total)} с · $sr Гц · ${pcm.size} отсчётов")
            println(AudioKind.line(AudioKind.meter(pcm, sr)))
            println(VoicedParts.line(VoicedParts.segments(pcm, sr), total, 0).let { l ->
                l.dropLastWhile { it == '·' }.trimEnd()
            })
            // настроение судится только у речи (MoodMeter, «ЧЕГО НЕ УМЕЕТ»);
            // у одного файла базы нет — прибор честно откажет
            if (AudioKind.meter(pcm, sr).kind == AudioKind.Kind.SPEECH) {
                val axes = com.uroboros.audio.Prosody.of(pcm, sr)
                println(com.uroboros.audio.MoodMeter.line(
                    com.uroboros.audio.MoodMeter.Baseline().judge(axes)))
            }
            val fp = Fingerprint.of(pcm, sr)
            println(Tracks.line(Tracks.resolve(null, fp, Tracks.Collection()), 0))
            if ("--играть" in args) {
                JvmSoundPlayer().play(pcm, sr)
            }
        }
        Tags.of(bytes)?.let { t ->
            println("теги: ${t.displayName ?: "(пусто)"} · ${t.codec} · ${t.durationSec ?: "—"} с")
        }
    }

    /** Контейнер Ogg: строка прибора + PCM от Concentus или честный отказ. */
    private fun decodeOgg(bytes: ByteArray): Pair<DoubleArray?, Int> {
        val stream = Ogg.packets(bytes)
        if (stream == null) {
            println("не WAV моно PCM16 и не Ogg — стенд читает только такое")
            return null to 0
        }
        val head = Ogg.opusHead(stream.packets.firstOrNull()?.data ?: ByteArray(0))
        println(Ogg.line(stream, head))
        return when (val d = OggOpus.decode(bytes)) {
            is OggOpus.Result.Ok -> d.pcm to d.sampleRate
            is OggOpus.Result.Refuse -> {
                println("декод Ogg: ${d.reason}")
                null to 0
            }
        }
    }
}
