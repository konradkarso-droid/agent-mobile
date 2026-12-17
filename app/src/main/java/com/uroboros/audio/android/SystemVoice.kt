package com.uroboros.audio.android

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.uroboros.audio.Engines
import com.uroboros.audio.Wav
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Запасной голос агента — системный синтез Android (слой L2): то, что
 * установлено на устройстве как движок речи по умолчанию. Это второй
 * эшелон речевого выхода: первый — нейросетевой ruslan ([RuslanVoice]);
 * выбирает между ними [AgentVoice] при каждом ответе.
 *
 * ЗАЧЕМ ВТОРОЙ ЭШЕЛОН. Голос ruslan качается 73 МБ, и до первой докачки
 * агент молчал бы совсем. Системный синтез уже есть на любом устройстве
 * (офлайн-голоса Google; владелец может поставить RHVoice — тогда агент
 * заговорит установленным голосом без нашей модели). Прежнее решение о
 * RHVoice — «GPL, вшивать нельзя» — здесь соблюдено: движок — чужое
 * приложение, граница процесса, в нашу сборку не въезжает.
 *
 * КАК ГОВОРИТ. Не speak() (очередь системы, остановить изнутри нельзя), а
 * synthesizeToFile на фразу в свой файл, затем WAV читается ([Wav]) и
 * играет тем же трактом ([SpeechPlayer]) — отмена и затухание общие с
 * первым эшелоном. Плата — файл на каждую фразу во временном каталоге;
 * фразы короткие, файлы стираются за собой.
 *
 * ПАМЯТЬ. Движок системы живёт в СВОЁМ процессе; здесь только клиентский
 * объект — память этого процесса не растёт.
 *
 * ЧЕГО НЕ УМЕЕТ: голос не выбираем (какой установлен системно — тот и
 * говорит), скорость и тон — системные настройки; init системы асинхронный
 * — первый ответ после запуска может опоздать на открытие движка, а не на
 * синтез; в JVM-тестах TextToSpeech нет — сверено на устройстве владельца.
 */
object SystemVoice {

    @Volatile
    private var mounted: Engines.TtsEngine? = null

    /** Смонтированный системный голос или null — не готов (тогда [whyNot]). */
    fun engine(context: Context): Engines.TtsEngine? {
        mounted?.let { return it }
        return mount(context.applicationContext).also { mounted = it }
    }

    /** Причина, почему системного голоса нет; null — есть. */
    fun whyNot(): String? = mountProblem.get()

    private val mountProblem = AtomicReference<String?>(null)

    /** Открыть системный движок; неудача — null с причиной. */
    private fun mount(app: Context): Engines.TtsEngine? {
        val ready = CountDownLatch(1)
        var tts: TextToSpeech? = null
        return try {
            tts = TextToSpeech(app) { status ->
                if (status != TextToSpeech.SUCCESS) mountProblem.set("системный синтез не открылся")
                ready.countDown()
            }
            // Открытие движка асинхронное; без ожидания первый ответ
            // промолчал бы, хотя движок есть — это и есть «отличить нет от
            // ещё не готов», а не таймаут ради таймаута.
            if (!ready.await(5, TimeUnit.SECONDS)) {
                mountProblem.set("системный синтез не открылся за 5 с")
                runCatching { tts.shutdown() }
                return null
            }
            val result = tts.setLanguage(Locale("ru"))
            if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                mountProblem.set("системный синтез без русского языка")
                runCatching { tts.shutdown() }
                return null
            }
            mountProblem.set(null)
            Mounted(tts, app.cacheDir)
        } catch (e: Exception) {
            mountProblem.set("системный синтез не открылся: ${e.javaClass.simpleName}")
            runCatching { tts?.shutdown() }
            null
        }
    }

    /** Обёртка системного движка: фраза через файл, WAV — в общий тракт. */
    private class Mounted(
        private val tts: TextToSpeech,
        private val cache: File,
    ) : Engines.TtsEngine {

        override val name = "системный"

        override fun speak(phrase: String, cancelled: () -> Boolean): Engines.Spoken = AudioNative.run {
            speakLocked(phrase, cancelled)
        }

        private fun speakLocked(phrase: String, cancelled: () -> Boolean): Engines.Spoken {
            if (cancelled()) return Engines.Spoken.silent("отменено")
            val file = File.createTempFile("voice", ".wav", cache)
            try {
                val done = CountDownLatch(1)
                val problem = AtomicReference<String?>(null)
                tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) = Unit
                    override fun onDone(utteranceId: String?) {
                        // Синтез вернулся с ошибкой — она поймана в onError.
                        done.countDown()
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        problem.set("системный синтез отказал")
                        done.countDown()
                    }
                    override fun onError(utteranceId: String?, errorCode: Int) {
                        problem.set("системный синтез отказал ($errorCode)")
                        done.countDown()
                    }
                })
                val asked = tts.synthesizeToFile(phrase, null, file, "phrase")
                if (asked != TextToSpeech.SUCCESS) return Engines.Spoken.silent("системный синтез не принял фразу")
                // Фразы короткие (Speech.HARD_LIMIT_CHARS); ждать дольше
                // значит говорить после паузы, а не вместо неё.
                if (!done.await(30, TimeUnit.SECONDS)) return Engines.Spoken.silent("системный синтез не уложился")
                if (cancelled()) return Engines.Spoken.silent("отменено")
                problem.get()?.let { return Engines.Spoken.silent(it) }
                val wav = runCatching { file.readBytes() }.getOrNull()
                    ?.let { Wav.read(it) }
                    ?: return Engines.Spoken.silent("системный синтез дал нечитаемый файл")
                val (pcm, rate) = wav
                val samples = FloatArray(pcm.size) { pcm[it].toFloat() }
                return Engines.Spoken.of(samples, rate)
            } finally {
                runCatching { file.delete() }
            }
        }
    }
}
