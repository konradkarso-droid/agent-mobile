package com.uroboros.audio.android

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import com.uroboros.audio.AudioKind

/**
 * Платформенный механизм записи с экрана — кнопка-микрофон рядом с «+»
 * (docs/audio.md п.8). Чистого здесь только шов: старт, стоп и PCM
 * наружу; вердикт собирает MicLine приборами, этот файл механизмом.
 *
 * ЗАЧЕМ. Слух должен послушать и собственный микрофон владельца: записать
 * стук, ветер, голос прямо с экрана — и увидеть ту же строку вердикта,
 * что у входящих вложений. Приборы раньше механизмов: AudioKind уже
 * сверен живым замером, кнопка лишь подаёт ему PCM.
 *
 * КАК СЧИТАЕТСЯ. AudioRecord снимает сразу сеткой приборов — 16 кГц моно
 * PCM16 ([AudioKind.SAMPLE_RATE]): без декода, без ресемпла, тот же
 * бокс-вид данных, что у Concentus- и MediaCodec-швов. Длительность —
 * стенные миллисекунды от старта до стопа, не отсчёты: экран показывает,
 * сколько писали.
 *
 * ЧЕГО НЕ УМЕЕТ / ГДЕ СВЕРЕНО. Один запуск единовременно: повторный
 * begin() отказывает строкой. Запись не сохраняется в файл — строка и
 * только (файл — отдельное решение владельца). Права микрофона
 * запрашивает экран (MainActivity), не механизм. Сверено сборкой CI и
 * живым прогоном на устройстве владельца; в JVM-тестах AudioRecord нет.
 */
object MicRecorder {

    @Volatile private var recording = false
    @Volatile private var thread: Thread? = null

    // Замок на sink — ради soFar(): голосовое прерывание (AgentVoice) читает
    // запись ПОКА она идёт, и обычный ArrayList отдал бы ConcurrentModification
    // при проходе по кускам. Синхронизация на каждой записи куска дешевле
    // своей очереди: кусок идёт десятками миллисекунд, замок — наносекунды.
    private val lock = Any()
    private var sink: ArrayList<ShortArray>? = null
    private var startedAt = 0L

    /** Идёт ли запись — кнопка рисует это состояние. */
    val isRecording: Boolean get() = recording

    /**
     * Начать запись: null — пишем, строка — названная причина отказа.
     * Причины не пустота: экран назовёт их, слух промолчит честно.
     * Разрешение микрофона проверяет ЭКРАН до вызова (MainActivity,
     * checkSelfPermission) — здесь остаётся честный отказ строкой.
     */
    @SuppressLint("MissingPermission") // экран уже проверил RECORD_AUDIO; отказ — строкой ниже
    fun begin(): String? {
        if (recording) return "запись уже идёт"
        val rate = AudioKind.SAMPLE_RATE
        val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) return "сетка ${rate} Гц моно не поддержана устройством"
        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC, rate,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 4,
            )
        } catch (e: Exception) {
            return "микрофон не открыт: ${e.javaClass.simpleName}"
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            return "микрофон не инициализирован — проверьте разрешение"
        }
        val chunks = ArrayList<ShortArray>()
        synchronized(lock) { sink = chunks }
        startedAt = SystemClock.elapsedRealtime()
        val worker = Thread {
            val chunk = ShortArray(minBuf)
            record.startRecording()
            while (recording) {
                val n = record.read(chunk, 0, chunk.size)
                if (n > 0) synchronized(lock) { chunks += chunk.copyOf(n) }
                if (n < 0) break
            }
            runCatching { record.stop() }
            record.release()
        }
        recording = true
        thread = worker
        worker.start()
        return null
    }

    /**
     * Остановить и забрать услышанное: PCM в −1..1 и стенные миллисекунды
     * записи. null — записи не было; пустой PCM при нулевых миллисекундах
     * не врёт: прибор скажет «короче секунды».
     */
    fun end(): Pair<DoubleArray, Long>? {
        if (!recording) return null
        recording = false
        thread?.join()
        thread = null
        val chunks = synchronized(lock) {
            val c = sink ?: return null
            sink = null
            c
        }
        val millis = SystemClock.elapsedRealtime() - startedAt
        val out = DoubleArray(chunks.sumOf { it.size })
        var pos = 0
        for (c in chunks) for (s in c) out[pos++] = s / 32768.0
        return out to millis
    }

    /**
     * Услышанное К СЕЙЧАС, не останавливая запись: PCM в −1..1 и стенные
     * миллисекунды от старта. null — записи нет. Для голосового прерывания
     * (AgentVoice): судить о речи надо, пока она говорится, а не после
     * кнопки. Срез — копия, запись идёт дальше; стереть или закончить её
     * может только [end].
     */
    fun soFar(): Pair<DoubleArray, Long>? {
        if (!recording) return null
        val chunks = synchronized(lock) {
            sink?.toList() ?: return null
        }
        val millis = SystemClock.elapsedRealtime() - startedAt
        val out = DoubleArray(chunks.sumOf { it.size })
        var pos = 0
        for (c in chunks) for (s in c) out[pos++] = s / 32768.0
        return out to millis
    }
}
