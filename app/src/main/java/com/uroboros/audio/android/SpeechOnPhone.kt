package com.uroboros.audio.android

import android.content.Context
import com.uroboros.ProcessObjects
import com.uroboros.audio.AudioKind
import com.uroboros.audio.Engines
import com.uroboros.audio.VoiceInput
import com.uroboros.audio.VoiceInput.Opinion
import com.uroboros.memory.EmergencyStop
import com.uroboros.safety.SafetyZone
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** Один язык TinyASR на запись. В старой установке без настройки остаётся Whisper. */
internal enum class SpeechMode(val key: String, val label: String, val language: String? = null) {
    WHISPER("whisper", "Whisper"),
    RU("tiny-ru", "TinyASR · Русский", "ru"),
    EN("tiny-en", "TinyASR · English", "en"),
    UK("tiny-uk", "TinyASR · Українська", "uk");

    companion object {
        fun from(key: String?) = entries.firstOrNull { it.key == key } ?: WHISPER
    }
}

/** Общий выбор для микрофона, голосового прерывания и вложений Telegram. */
internal object SpeechOnPhone {
    private val switching = AtomicBoolean()
    private val client by lazy { OkHttpClient() }
    private fun prefs(app: Context) = app.getSharedPreferences("speech-input", Context.MODE_PRIVATE)
    private fun pack(app: Context) = TinyPack(File(app.filesDir, "tinyasr"))

    fun current(app: Context) = SpeechMode.from(prefs(app).getString("mode", null))
    fun busy() = switching.get()
    fun installed(app: Context) = !damaged && pack(app).present()

    // Внутренние файлы меняет только установщик. Один проход SHA-256 за запуск,
    // повторный — при замене файла. Чтение меню не запускает ни хеширование, ни JNI.
    @Volatile private var checked: Pair<Long, Long>? = null
    @Volatile private var damaged = false

    private fun verify(pack: TinyPack): Boolean {
        if (!pack.present()) return false
        val stamp = pack.model.lastModified() to pack.detector.lastModified()
        if (stamp == checked) return true
        if (!pack.valid()) {
            damaged = true
            return false
        }
        checked = stamp
        damaged = false
        return true
    }

    /** Только после нажатия владельца. Сеть не используется при чтении звука. */
    fun select(app: Context, mode: SpeechMode, download: Boolean): String? {
        if (!switching.compareAndSet(false, true)) return "выбор распознавателя уже меняется"
        try {
            if (mode.language != null) {
                TinyNative.load()
                val pack = pack(app)
                if (!verify(pack)) {
                    if (!download) return "файлы TinyASR требуют повторной загрузки. Выберите язык ещё раз"
                    pack.install { part, archive ->
                        val url = "${TinyPack.BASE}/${archive.name}"
                        val why = FileFetch.fetch(client, url, archive, part.compressed, part.name)
                        check(why == null) { why.orEmpty() }
                    }
                    checked = pack.model.lastModified() to pack.detector.lastModified()
                    damaged = false
                }
            }
            prefs(app).edit().putString("mode", mode.key).apply()
            return null
        } catch (_: LinkageError) {
            return "не удалось открыть библиотеку TinyASR"
        } catch (e: Exception) {
            return e.message ?: "ошибка подготовки распознавателя"
        } finally {
            switching.set(false)
        }
    }

    // Один и тот же интервал для обоих движков, включая очередь и открытие модели.
    // В памяти процесса остаются только числа и название, без звука и расшифровки.
    @Volatile var lastWhisper: String? = null
        private set
    @Volatile var lastTiny: String? = null
        private set

    @Volatile var lastProbe: String? = null
        private set

    fun asr(context: Context): Engines.AsrEngine {
        val app = context.applicationContext
        // Даже при переключении в меню детектор и слова относятся к одному выбору.
        val mode = current(app)
        return object : VoiceInput.WithDetector {
            override fun probe(pcm: DoubleArray): Opinion? {
                if (mode.language == null) return null
                val start = System.nanoTime()
                val result = try {
                    withTiny(app, Opinion.STOPPED, Opinion.FAILED) { reader, pack ->
                        reader.checkSpeech(pack, pcm)
                    }
                } catch (_: LinkageError) {
                    Opinion.FAILED
                } catch (_: Exception) {
                    Opinion.FAILED
                }
                val ms = (System.nanoTime() - start) / 1_000_000
                lastProbe = "Последняя перепроверка · ${result.line} · $ms мс с ожиданием"
                return result
            }

            override fun transcribe(pcm: DoubleArray): Engines.AsrText {
                var noiseNote = ""
                val start = System.nanoTime()
                val result = try {
                    read(app, mode, pcm) { noiseNote = it }
                } catch (_: LinkageError) {
                    Engines.AsrText(null, "не удалось открыть библиотеку распознавания", mode.label, 0)
                } catch (e: Exception) {
                    Engines.AsrText(null, "ошибка распознавания (${e.javaClass.simpleName})", mode.label, 0)
                }
                if (result.text != null) {
                    val ms = (System.nanoTime() - start) / 1_000_000
                    val seconds = pcm.size.toDouble() / AudioKind.SAMPLE_RATE
                    val line = "${mode.label} · %.1f с звука за %d мс с ожиданием".format(seconds, ms)
                    if (mode == SpeechMode.WHISPER) lastWhisper = line else lastTiny = line + noiseNote
                }
                return result
            }
        }
    }

    // Выбор фиксируется на одну запись. Второй расшифровки при отказе нет.
    private fun read(
        app: Context, mode: SpeechMode, pcm: DoubleArray, onNoise: (String) -> Unit,
    ): Engines.AsrText {
        val language = mode.language ?: return AudioNative.run {
            WhisperOnPhone.asr(app).transcribe(pcm)
        }
        fun failed(reason: String) = Engines.AsrText(null, reason, mode.label, 0)
        return withTiny(app, failed("распознавание остановлено"),
            failed("проверьте файлы TinyASR в выборе распознавателя")) { reader, pack ->
            WhisperOnPhone.release()
            reader.read(pack, language, pcm).also { onNoise(reader.noiseNote) }
        }
    }

    private fun <T> withTiny(
        app: Context, stopped: T, damagedPack: T, action: (TinyNative, TinyPack) -> T,
    ): T {
        val watchdog = ProcessObjects.get(app).watchdog
        fun allowed() = !EmergencyStop.isActive() && watchdog.zone.value != SafetyZone.CRITICAL &&
            !Thread.currentThread().isInterrupted
        if (!allowed()) return stopped
        val pack = pack(app)
        if (!verify(pack)) return damagedPack
        TinyNative.load()
        return AudioNative.run {
            if (!allowed()) return@run stopped
            action(TinyNative(::allowed), pack)
        }
    }
}
