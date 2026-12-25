package com.uroboros.audio.android

import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack

/**
 * Платформенный проигрыватель речи агента: AudioTrack, срезы по 50 мс и
 * затухание при остановке (слой L2, как [MicRecorder] в этой же папке).
 * Чистого здесь только шов: подать PCM, остановить с фейдом; очередь фраз
 * и порядок — у AgentVoice, этот файл механизмом.
 *
 * ЗАЧЕМ СРЕЗЫ И ФЕЙД. Резкая остановка речи — щелчок в динамике и рывок для
 * уха; прерывание — штатный путь агента («перебил вопросом», «нажал
 * микрофон»), и звучать он должен как обрыв реплики, а не как сбой. Срезы
 * дают точку проверки флага между записями в буфер; затухание [fadeMs] —
 * спад громкости хвоста, который слышен как естественное «…угол» фразы.
 * Объявленное число, не подобранное; область: 60–200 мс, длиннее — уже
 * пауза, короче — щелчок возвращается.
 *
 * ЗВУКОВОЙ ФОКУС берётся на время речи (AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK):
 * чужая музыка приглушается, а не смешивается с голосом агента. Отдаётся с
 * остановкой. Чего фокус не делает: не глушит микрофон — голосовое
 * прерывание (AgentVoice) слушает одновременно с речью, и это правильно:
 * человек перебивает в разговоре, не дожидаясь тишины.
 *
 * ЧЕГО НЕ УМЕЕТ: не микширует движки — трек открывается на одну частоту на
 * ответ (у одного движка частота одна; эшелоны в одном ответе не
 * смешиваются). Громкость и скорость — системные, отсюда не правятся. В
 * JVM-тестах AudioTrack нет — сверено сборкой CI и на устройстве владельца.
 */
class SpeechPlayer(private val audio: AudioManager) {
    /** Затухание при остановке, миллисекунды. Объявленное число (см. KDoc класса). */
    private val fadeMs = 120

    /** Срез записи в буфер, миллисекунды: точка проверки флага остановки. */
    private val sliceMs = 50

    @Volatile
    private var stopping = false
    private var track: AudioTrack? = null
    private var rate = 0

    /**
     * Взять фокус и открыть трек на [sampleRate]; прежний — отдать.
     * Частота ≤ 0 или отказ системы в буфере — трек не открывается:
     * [play] при пустом треке молчит. Нулевая частота от движка (бывало
     * на первом синтезе после старта модели) иначе роняла приложение
     * «Invalid audio buffer size» — молчание лучше смерти, причину
     * называет AgentVoice в строке прибора. Отказ самого Builder.build()
     * тоже ловится (runCatching): трек остаётся пустым, процесс жив.
     */
    fun start(sampleRate: Int) {
        release()
        stopping = false
        rate = sampleRate
        requestFocus()
        val min = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        track = if (min > 0 && sampleRate > 0) {
            runCatching {
                AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setBufferSizeInBytes(min)
                    .build()
            }.getOrNull()
        } else null
        track?.play()
    }

    /**
     * Проиграть кусок, блокируя до конца. Между срезами проверяется
     * остановка: увидев её, проиграть затухающий хвост [fadeMs] и
     * вернуться — очередь (AgentVoice) хвост после этого сбрасывает сама.
     */
    fun play(pcm: FloatArray) {
        val t = track ?: return
        val slice = rate * sliceMs / 1000
        var i = 0
        while (i < pcm.size) {
            if (stopping) {
                val tail = faded(pcm, i)
                t.write(tail, 0, tail.size, AudioTrack.WRITE_BLOCKING)
                return
            }
            val n = minOf(slice, pcm.size - i)
            t.write(pcm, i, n, AudioTrack.WRITE_BLOCKING)
            i += n
        }
    }

    /**
     * Попросить остановиться с затуханием. Зовётся из любого потока; само
     * затухание отыгрывает [play] на своём потоке между срезами.
     */
    fun stop() {
        stopping = true
    }

    /** Отдать трек и фокус. После этого [start] открывает заново. */
    fun release() {
        stopping = true
        runCatching { track?.pause() }
        runCatching { track?.flush() }
        runCatching { track?.release() }
        track = null
        abandonFocus()
    }

    /** Затухающий хвост от [from]: спад громчины к нулю за [fadeMs]. */
    private fun faded(pcm: FloatArray, from: Int): FloatArray {
        val fade = minOf(rate * fadeMs / 1000, pcm.size - from)
        if (fade <= 0) return FloatArray(0)
        val out = pcm.copyOfRange(from, from + fade)
        for (i in out.indices) out[i] *= 1f - i.toFloat() / out.size
        return out
    }

    private var focusRequest: AudioFocusRequest? = null

    private fun requestFocus() {
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .build()
        focusRequest = request
        runCatching { audio.requestAudioFocus(request) }
    }

    private fun abandonFocus() {
        focusRequest?.let { runCatching { audio.abandonAudioFocusRequest(it) } }
        focusRequest = null
    }
}
