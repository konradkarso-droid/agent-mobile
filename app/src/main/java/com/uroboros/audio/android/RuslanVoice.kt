package com.uroboros.audio.android

import android.content.Context
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import com.uroboros.audio.Engines
import java.util.concurrent.atomic.AtomicReference

/**
 * Нейросетевой голос агента — модель ruslan (vits-piper, ru_RU, мужской):
 * платформенный механизм первого эшелона (слой L2, по образцу
 * [WhisperOnPhone] в этой же папке). Модель лежит в filesDir и качается
 * приложением ([VoiceStore]); договор для потребителей —
 * [Engines.TtsEngine].
 *
 * ЭШЕЛОН ПЕРВЫЙ, но не единственный: системный синтез ([SystemVoice])
 * подхватывает ответы, когда этой модели нет на устройстве. Выбирает
 * эшелон [AgentVoice] при каждом ответе — здесь только сам голос.
 *
 * КАК ГОВОРИТ. Одновременно с синтезом фразы движок отдаёт PCM кусками;
 * перед каждым следующим куском спрашивается [cancelled] — отмена читается
 * посреди синтеза, а не после него (см. Engines.TtsEngine). Частота —
 * 22050 Гц, модель держит её сама; нити — две (объявленное число: больше
 * двух на телефоне не ускоряет, а мешает соседям по процессу — LLM и
 * whisper; замер на устройстве — за владельцем, строка «Голос: …»).
 *
 * ПАМЯТЬ. Модель живёт в памяти процесса (~63 МБ) с первой озвучки до конца
 * процесса — тот же размен, что у whisper (~57 МБ): грузить модель на
 * каждую фразу дольше, чем держать. Три движка сразу (LLM, слова, голос) —
 * потолок 4–8 ГБ устройства; при нехватке памяти Android снимает процесс
 * целиком — это граница всей сборки, не этого файла.
 *
 * ПРОВАЛ НЕ ЗАПОМИНАЕТСЯ, как у [WhisperOnPhone]: нет модели или битая —
 * null с причиной в [mountError], и СЛЕДУЮЩИЙ ответ пробует снова:
 * владелец может докачать модель без перезапуска приложения.
 *
 * ЧЕГО НЕ УМЕЕТ: ручной выбор другого голоса; скорость и тон — как у
 * модели (движок умеет speed, сюда не вынесено — решение владельца по
 * живому прослушиванию); в JVM-тестах нативная библиотека не грузится —
 * потребители подменяют движок заглушкой, настоящая сверена на устройстве.
 */
object RuslanVoice {

    @Volatile
    private var mounted: Engines.TtsEngine? = null

    /** Причина последней неудачи монтирования; null — неудач не было. */
    val mountError = AtomicReference<String?>(null)

    /** Смонтированный голос или null — модели нет / не открылась (тогда [mountError]). */
    fun engine(context: Context): Engines.TtsEngine? {
        mounted?.let { return it }
        return mount(context.applicationContext).also { mounted = it }
    }

    /** Есть ли голос прямо сейчас: смонтирован или файлы модели на месте. */
    fun ready(context: Context): Boolean =
        mounted != null || VoiceStore.downloaded(context)

    /**
     * Открыть модель; неудача — null с причиной в [mountError] (выбор
     * эшелона — дело вызывающего, [AgentVoice], у него свой запасной голос).
     */
    private fun mount(app: Context): Engines.TtsEngine? {
        if (!VoiceStore.downloaded(app)) {
            mountError.set("модель голоса не скачана")
            return null
        }
        return try {
            val tts = OfflineTts(
                // Загрузка из файлов: ассетов нет, модель — в filesDir (VoiceStore).
                config = OfflineTtsConfig(
                    model = OfflineTtsModelConfig(
                        vits = OfflineTtsVitsModelConfig(
                            model = VoiceStore.model(app).absolutePath,
                            tokens = VoiceStore.tokens(app).absolutePath,
                            dataDir = VoiceStore.espeakData(app).absolutePath,
                        ),
                        numThreads = 2,
                        debug = false,
                    ),
                    // Одна фраза за синтез: конвейер AgentVoice кормит
                    // движок фразами сам, дробить внутри нечем и незачем.
                    maxNumSentences = 1,
                )
            )
            mountError.set(null)
            Mounted(tts)
        } catch (e: Throwable) {
            mountError.set("модель голоса не открылась: ${e.message ?: e.javaClass.simpleName}")
            null
        }
    }

    /** Обёртка смонтированного движка: отмена читается в каждом куске PCM. */
    private class Mounted(private val tts: OfflineTts) : Engines.TtsEngine {
        override val name = "ruslan"

        override fun speak(phrase: String, cancelled: () -> Boolean): Engines.Spoken =
            synthesize(phrase, cancelled)

        private fun synthesize(phrase: String, cancelled: () -> Boolean): Engines.Spoken {
            if (cancelled()) return Engines.Spoken.silent("отменено")
            val callback = RuslanCallback(cancelled)
            val audio = tts.generateWithCallback(phrase, callback = callback)
            // Отмена посреди синтеза — не молчание прибора: пустой звук без
            // жалобы, конвейер знает, что отменил сам (договор TtsEngine).
            if (callback.aborted) return Engines.Spoken.silent("отменено")
            if (audio.samples.isEmpty()) return Engines.Spoken.silent("синтез не дал звука")
            return Engines.Spoken.of(audio.samples, audio.sampleRate)
        }
    }
}

/**
 * sherpa-onnx/jni/offline-tts.cc ищет через GetMethodID именно
 * invoke([F)Ljava/lang/Integer;. У обычной лямбды после R8 может остаться
 * только invoke(Object). Сохраняем точный вход в app/proguard-rules.pro.
 * У каждой фразы своя отмена, отсчёты здесь не удерживаем.
 */
internal class RuslanCallback(private val cancelled: () -> Boolean) : (FloatArray) -> Int {
    var aborted = false
        private set

    override fun invoke(samples: FloatArray): Int {
        if (!aborted) aborted = cancelled()
        return if (aborted) 0 else 1
    }
}
