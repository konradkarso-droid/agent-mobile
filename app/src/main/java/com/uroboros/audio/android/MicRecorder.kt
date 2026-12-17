package com.uroboros.audio.android

import com.uroboros.audio.PcmTail

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.SystemClock
import com.uroboros.audio.AudioKind
import com.uroboros.audio.MicTuning
import com.uroboros.llm.ModelFolder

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
 * запрашивает экран (MainActivity), не механизм. Остановка со сроком
 * (PR #254, замечание F4): если AudioRecord умрёт (ERROR_DEAD_OBJECT) и
 * рабочий поток не выйдет сам, [end] гасит его снаружи за 2 с + 1 с
 * запаса и отдаёт услышанное ДО отказа — прибор честно судит что есть;
 * патологический зависший поток больше не вешает вызывающего (в истории
 * проекта зависания — главный источник Ком). Источник и эффекты —
 * настройкой «mikrofon.txt» в папке моделей (PR #254, замечание F3:
 * «мерить, а не верить» — файл настройки для живого сравнения на
 * устройстве, не договор; эффекты включаются только если устройство
 * их умеет — MicTuning). Сверено сборкой CI и живым прогоном на
 * устройстве владельца; в JVM-тестах AudioRecord нет.
 */
object MicRecorder {

    @Volatile private var recording = false
    @Volatile private var thread: Thread? = null

    // Нынешний AudioRecord — для аварийного stop() снаружи в [end]: если
    // рабочий застрял в read(), это единственный способ его вытолкнуть.
    @Volatile private var recorder: AudioRecord? = null

    // Настройка записи, которая стартовала последней: потребитель читает
    // её ДЛЯ СТРОКИ ЛЕНТЫ (MicLine показывает нестандартную настройку —
    // живой замер источников виден на экране). Дефолт — пока не начинали.
    @Volatile var lastTuning: MicTuning = MicTuning()
        private set

    // Замок на sink — ради soFar(): голосовое прерывание (AgentVoice) читает
    // запись ПОКА она идёт, и обычный ArrayList отдал бы ConcurrentModification
    // при проходе по кускам. Синхронизация на каждой записи куска дешевле
    // своей очереди: кусок идёт десятками миллисекунд, замок — наносекунды.
    // Рабочий пишет в sink ТОЛЬКО пока тот — его собственный список: end()
    // отрывает sink (дальнейшие записи — холостые), а новая запись вешает
    // свой — переживший конец поток не пишет в чужой список.
    private val lock = Any()
    private var sink: ArrayList<ShortArray>? = null
    private var startedAt = 0L

    /** Потолок длины записи: дальше слушать нечем, а heap растёт. Объявлено. */
    const val MAX_RECORD_MS = 60_000L

    /** Идёт ли запись — кнопка рисует это состояние. */
    val isRecording: Boolean get() = recording

    /**
     * Настройка микрофона из файла «mikrofon.txt» в папке моделей
     * (SAF, та же — модели LLM/слов/VAD и пороги VAD): папка принадлежит
     * владельцу — менять источник и эффекты можно любым проводником,
     * без пересборки и без adb. Файла нет/папка не выбрана/битый текст —
     * молча дефолты ([MicTuning]): настройка не договор, запись не
     * роняется. Читается при каждом begin — смена действует на следующую
     * запись без перезапуска приложения.
     */
    private fun readTuning(context: Context): MicTuning {
        val app = context.applicationContext
        return runCatching {
            val folder = ModelFolder.folderUri(app) ?: return MicTuning()
            val src = androidx.documentfile.provider.DocumentFile.fromTreeUri(app, folder)
                ?.listFiles()
                ?.firstOrNull {
                    val n = it.name?.lowercase() ?: return@firstOrNull false
                    it.isFile && n == "mikrofon.txt"
                } ?: return MicTuning()
            app.contentResolver.openInputStream(src.uri)?.use { input ->
                MicTuning.of(input.readBytes().toString(Charsets.UTF_8))
            } ?: MicTuning()
        }.getOrDefault(MicTuning())
    }

    /**
     * Начать запись: null — пишем, строка — названная причина отказа.
     * Причины не пустота: экран назовёт их, слух промолчит честно.
     * Разрешение микрофона проверяет ЭКРАН до вызова (MainActivity,
     * checkSelfPermission) — здесь остаётся честный отказ строкой.
     *
     * Источник и эффекты — настройкой [tuning] (файл «mikrofon.txt» в
     * папке моделей читает вызвавший, разбор — [MicTuning.of]): живой
     * замер источника/эффектов на устройстве (PR #254, F3) без
     * пересборки. Эффекты включаются только когда устройство их умеет
     * (isAvailable) и не открываются с ошибкой: не умеет — пишем как
     * писали, настройка не повод ронять запись.
     */
    @SuppressLint("MissingPermission") // экран уже проверил RECORD_AUDIO; отказ — строкой ниже
    fun begin(context: Context, tuning: MicTuning = readTuning(context)): String? {
        if (recording) return "запись уже идёт"
        lastTuning = tuning
        val rate = AudioKind.SAMPLE_RATE
        val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) return "сетка ${rate} Гц моно не поддержана устройством"
        val source = when (tuning.source) {
            MicTuning.Source.MIC -> MediaRecorder.AudioSource.MIC
            MicTuning.Source.VOICE_RECOGNITION -> MediaRecorder.AudioSource.VOICE_RECOGNITION
        }
        val record = try {
            AudioRecord(
                source, rate,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 4,
            )
        } catch (e: Exception) {
            return "микрофон не открыт: ${e.javaClass.simpleName}"
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            return "микрофон не инициализирован — проверьте разрешение"
        }
        // Эффекты — только на живом сеансе и только те, что устройство
        // умеет: не умеет/не открылся — пишем без него, строка ленты
        // покажет настройку, а не факт платформы (замер сам разберётся).
        val noise = if (tuning.noise && NoiseSuppressor.isAvailable()) {
            runCatching { NoiseSuppressor.create(record.audioSessionId) }.getOrNull()
        } else null
        val gain = if (tuning.agc && AutomaticGainControl.isAvailable()) {
            runCatching { AutomaticGainControl.create(record.audioSessionId) }.getOrNull()
        } else null
        recorder = record
        val chunks = ArrayList<ShortArray>()
        synchronized(lock) { sink = chunks }
        startedAt = SystemClock.elapsedRealtime()
        val worker = Thread {
            // Буфер чтения — ОТСЧЁТЫ: getMinBufferSize возвращает байты,
            // PCM16 — два байта на отсчёт (PR #254, замечание F2): раньше
            // работало случайно, буфером вчетверо большего размера.
            val chunk = ShortArray(minBuf / 2)
            record.startRecording()
            while (recording) {
                val n = record.read(chunk, 0, chunk.size)
                if (n > 0) synchronized(lock) {
                    val s = sink
                    if (s === chunks) s.add(chunk.copyOf(n))
                }
                if (n < 0) break
                if (SystemClock.elapsedRealtime() - startedAt >= MAX_RECORD_MS) break
            }
            runCatching { record.stop() }
            noise?.let { runCatching { it.release() } }
            gain?.let { runCatching { it.release() } }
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
     * не врёт: прибор скажет «короче секунды». Зависший рабочий НЕ вешает
     * вызывающего: срок у join — 2 с, затем остановка записи снаружи и
     * ещё 1 с (PR #254, замечание F4); услышанное до отказа отдаётся
     * прибору целиком — честно судить что есть.
     */
    fun end(): Pair<DoubleArray, Long>? {
        if (!recording) return null
        recording = false
        val worker = thread
        if (worker != null) {
            worker.join(2000)
            if (worker.isAlive) {
                // Застрял (AudioRecord умер — ERROR_DEAD_OBJECT и подобное):
                // stop() снаружи выталкивает read(), поток доходит до
                // выхода сам. Переживший и это поток безвреден: ниже sink
                // отрывается, его записи — холостые.
                runCatching { recorder?.stop() }
                worker.join(1000)
            }
        }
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
    fun soFar(tailSamples: Int? = null): Pair<DoubleArray, Long>? {
        if (!recording) return null
        val chunks = synchronized(lock) {
            sink?.toList() ?: return null
        }
        val millis = SystemClock.elapsedRealtime() - startedAt
        // Окно вместо всей записи: прерыванию нужен хвост, а не минуты PCM.
        val out = if (tailSamples != null) PcmTail.tail(chunks, tailSamples)
                  else PcmTail.tail(chunks, Int.MAX_VALUE)
        return out to millis
    }
}
