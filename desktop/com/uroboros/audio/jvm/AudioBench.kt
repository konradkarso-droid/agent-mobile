package com.uroboros.audio.jvm

import com.uroboros.audio.AudioKind
import com.uroboros.audio.Fingerprint
import com.uroboros.audio.Tags
import com.uroboros.audio.Tracks
import com.uroboros.audio.VoicedParts
import com.uroboros.audio.Wav
import java.io.File

/**
 * Стенд настольного слоя: прогнать файл по приборам и напечатать их строки
 * «Подробно» — те же строки, что увидит экран агента. Запуск:
 *
 *   kotlin com.uroboros.audio.jvm.AudioBench файл.wav [--играть]
 *
 * ЧЕГО НЕ УМЕЕТ: читает только WAV моно PCM16 (декод Ogg/Opus — платформенный
 * слой, в стенд не входит); ASR не гоняет — движка нет, и строка это скажет.
 */
object AudioBench {

    @JvmStatic
    fun main(args: Array<String>) {
        val path = args.firstOrNull { !it.startsWith("--") }
            ?: run { println("путь к WAV: AudioBench файл.wav [--играть]"); return }
        val bytes = File(path).readBytes()
        val parsed = Wav.read(bytes)
        if (parsed == null) {
            println("не WAV моно PCM16 — стенд читает только такое; теги ниже, если есть")
        } else {
            val (pcm, sr) = parsed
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
}
