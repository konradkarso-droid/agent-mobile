package com.uroboros.audio

/**
 * Движки уха — контракты тяжёлых приборов и их честные заглушки. Чистая
 * логика: интерфейсы без платформ; реализации приезжают нативными модулями
 * (JNI, по образцу gguf_lib) или платформенным слоем (javax.sound на
 * десктопе, MediaPlayer на Android — НЕ в этом пакете).
 *
 * ЗАЧЕМ ЗАГЛУШКИ, А НЕ ПУСТЫЕ МЕТОДЫ. Прибор обязан говорить, почему он
 * молчит (BIBLE: причина молчания раньше механизма). Не собранный движок —
 * не ошибка и не пустой текст, а строка «не собран», как офлайновые строки у
 * Meaning.offLine: ход живёт, «Подробно» объясняет. Когда движок приедет,
 * заглушку меняет реализация того же интерфейса — потребители не правятся.
 *
 * ЧТО ЗДЕСЬ, ПО ПОРЯДКУ СЛОЯ:
 *  - [VadEngine] — участки речи; сейчас их даёт энергетический
 *    [VoicedParts] (Silero ONNX ~2 МБ — будущая реализация);
 *  - [AsrEngine] — PCM в текст. На телефоне это Whisper или TinyASR.
 *    Модели скачиваются отдельно.
 *  - [TrackResolver] — опознавание трека, ярусы в audio.Tracks;
 *  - [AudioPlayer] — «услышать»: проигратьPCM; платформенная реализация
 *    в desktop-слое (javax.sound.sampled), в Android-сборку не входит.
 *
 * ЧЕГО НЕ УМЕЕТ ВЕСЬ СЛОЙ: стриминга нет — движки получают запись целиком;
 * жёстких сроков нет — кто медленный, тот молчит строкой, а не молчанием.
 */
object Engines {

    // ------------------------------------------------------------------ VAD

    /** Участки речи в записи. Реализации: [VoicedParts] (энергия), Silero. */
    interface VadEngine {
        /** Отрезки живого звука, секунды от начала. */
        fun segments(pcm: DoubleArray, sampleRate: Int): List<VoicedParts.Segment>

        /** Имя движка для строки «Подробно». */
        val name: String
    }

    /** Энергетический VAD — единственное, что не тянет весов. */
    class EnergyVad : VadEngine {
        override val name = "энергия"
        override fun segments(pcm: DoubleArray, sampleRate: Int) = VoicedParts.segments(pcm, sampleRate)
    }

    // ------------------------------------------------------------------ ASR

    /** Итог распознавания: текст или причина молчания. */
    data class AsrText(
        /** Распознанные слова; null — движок не собран или участка речи нет. */
        val text: String?,
        /** Почему текста нет — слово в строку «Подробно». */
        val reason: String?,
        /** Какой движок считал. */
        val engine: String,
        /** Сколько участков распознано, для строки прибора. */
        val segments: Int,
        /**
         * Сколько мс считал движок — для живого замера скорости на
         * устройстве (выбор модели base/small, PR #254, замечание E).
         * 0 — подмена в тестах не меряет: строка времени не рисуется.
         */
        val spentMs: Long = 0,
        /**
         * Сколько речи (мс) оставил VAD движка — видно, что отрезано,
         * при свипе порогов. -1 — VAD был выключен.
         */
        val vadMs: Long = -1,
    ) {
        companion object {
            fun of(text: String, engine: String, segments: Int) =
                AsrText(text, null, engine, segments)
        }
    }

    /** PCM (моно, 16 кГц) → текст. Распознаватель выбирается на телефоне. */
    interface AsrEngine {
        fun transcribe(pcm: DoubleArray): AsrText
    }

    /**
     * ASR не собран — заглушка с причиной. Замена — [WhisperAsr]: JNI-модуль
     * whisper_lib (тот же GGML, тот же CMake, по образцу gguf_lib), модель
     * скачивается приложением/владельцем (в репо бинарники не кладутся —
     * BIBLE). Договор по строке тот же: AsrText.text = null только с reason.
     */
    class NoAsr(private val why: String = "движок не собран — см. docs/audio.md, план whisper_lib") : AsrEngine {
        override fun transcribe(pcm: DoubleArray) = AsrText(null, why, "нет", 0)
    }

    // ----------------------------------------------------------------- трек

    /** «Услышать»: проиграть PCM. Реализация — платформенный слой. */
    interface AudioPlayer {
        /** Блокирующий вызов: вернуть управление, когда звук отыграл. */
        fun play(pcm: DoubleArray, sampleRate: Int)

        /** Остановить и забыть очередь. Вызов из любого потока. */
        fun stop()

        val name: String
    }

    /** Плеера нет (Android-сборка без платформенного слоя) — честная причина. */
    class NoPlayer : AudioPlayer {
        override fun play(pcm: DoubleArray, sampleRate: Int) {}
        override fun stop() {}
        override val name = "нет плеера"
    }

    // ------------------------------------------------------------------ голос

    /** Синтез фразы: PCM или причина молчания. */
    data class Spoken(
        /** PCM моно в −1..1; пусто — движок промолчал (причина названа). */
        val samples: FloatArray,
        val sampleRate: Int,
        /** Почему звука нет — слово в строку «Подробно»; null — звук есть. */
        val reason: String?,
    ) {
        companion object {
            fun of(samples: FloatArray, sampleRate: Int) = Spoken(samples, sampleRate, null)
            fun silent(reason: String) = Spoken(FloatArray(0), 0, reason)
        }
    }

    /**
     * Фраза → звук: речевой выход агента. Реализации — платформенный слой:
     * нейросетевой голос (sherpa-onnx + ruslan, см. audio.android.RuslanVoice)
     * и системный синтез (audio.android.SystemVoice). По договору как у
     * [AsrEngine]: тяжёлое — вне этого пакета, молчание — строкой, не тишиной.
     */
    interface TtsEngine {
        /**
         * Синтезировать фразу. Блокирующий — только из фонового потока.
         * [cancelled] движок проверяет сам посреди синтеза и выходит,
         * вернув пустой звук с причиной «отменено»: просивший знает, что
         * отменил, и этой причиной не жалуется, но пустой звук без причины
         * читался бы как «прозвучало молча».
         */
        fun speak(phrase: String, cancelled: () -> Boolean): Spoken

        val name: String
    }

    /** Голоса нет — заглушка с причиной, по образцу [NoAsr]. */
    class NoTts(private val why: String) : TtsEngine {
        override fun speak(phrase: String, cancelled: () -> Boolean) = Spoken.silent(why)
        override val name = "нет"
    }

    /** У отказа есть хозяин. В ленте его нельзя принять за слова собеседника. */
    fun refusal(r: AsrText): String {
        val name = if (r.engine.startsWith("TinyASR")) "TinyASR" else "whisper"
        return "слова не прочитаны — движок слов ($name) молчит: ${r.reason ?: "промолчал"}"
    }

    /** Строка «Подробно» про ASR — по образцу строк Meaning. */
    fun asrLine(r: AsrText, millis: Long): String {
        val head = "Распознавание речи: "
        return if (r.text != null) {
            val text = r.text.replace(Regex("\\s+"), " ").let { if (it.length > 80) it.take(80) + "…" else it }
            "$head«$text» · движок ${r.engine} · участков ${r.segments} · ${millis} мс"
        } else {
            "$head${r.reason ?: "промолчал"} · участков ${r.segments} · ${millis} мс"
        }
    }

    /**
     * Измеримость слов живого замера: сколько считал движок и сколько
     * речи оставил VAD — тот же сантимент, что у «Голос: … RTF» (п. 9).
     * Приложено к «слова: …» в обеих лентах. Пустая строка, когда движок
     * не мерил (подмены в тестах отдают 0 и -1): строка не врёт нулями.
     */
    fun wordsMeasured(r: AsrText, seconds: Double): String =
        (if (r.spentMs > 0) " · %.1f с на %.1f с".format(r.spentMs / 1000.0, seconds) else "") +
            (if (r.vadMs >= 0) " · VAD оставил %.1f из %.1f с".format(r.vadMs / 1000.0, seconds) else "")
}
