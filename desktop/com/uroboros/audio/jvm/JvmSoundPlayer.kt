package com.uroboros.audio.jvm

import com.uroboros.audio.Engines
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem

/**
 * Плеер настольного слоя — javax.sound.sampled, стандартная звуковая линия
 * JVM. Платформенный слой НЕ в пакете логики (BIBLE: чистая логика отдельно
 * от платформы): этот файл живёт в настольном модуле, в Android-сборку не
 * входит — там MediaPlayer/Media3 в слое приложения.
 *
 * ЧЕГО НЕ УМЕЕТ: стриминга и очередей нет — один вызов [play] = один
 * непрерывный звук; источник выбирается системой по умолчанию.
 *
 * Где сверено: AudioBench — прогон файла с «--играть».
 */
class JvmSoundPlayer : Engines.AudioPlayer {

    @Volatile
    private var playing = false

    override val name = "javax.sound"

    override fun play(pcm: DoubleArray, sampleRate: Int) {
        val format = AudioFormat(sampleRate.toFloat(), 16, 1, true, false)
        val line = AudioSystem.getSourceDataLine(format)
        val bytes = ByteArray(pcm.size * 2)
        for (i in pcm.indices) {
            val v = (pcm[i].coerceIn(-1.0, 1.0) * 32767.0).let { kotlin.math.round(it) }.toInt()
            bytes[2 * i] = (v and 0xFF).toByte()
            bytes[2 * i + 1] = ((v shr 8) and 0xFF).toByte()
        }
        playing = true
        line.open(format, bytes.size)
        line.start()
        var pos = 0
        while (playing && pos < bytes.size) {
            pos += line.write(bytes, pos, bytes.size - pos)
        }
        line.drain()
        line.close()
        playing = false
    }

    override fun stop() {
        playing = false
    }
}
