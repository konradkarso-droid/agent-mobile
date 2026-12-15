package com.uroboros.audio

/**
 * Настройка микрофона для живого замера источника и эффектов (разбор
 * тракта слуха, PR #254, замечание F3: «мерить, а не верить» — на части
 * устройств лучше MIC + NoiseSuppressor, на части VOICE_RECOGNITION без
 * эффектов). Чистый разбор текста настройки; платформу выбирает
 * [com.uroboros.audio.android.MicRecorder].
 *
 * ФОРМАТ — строки «ключ: значение», по одной на строку, порядок любой:
 *
 * ```
 * источник: микрофон            | голос-распознавание
 * шумодав: вкл | выкл
 * агк: вкл | выкл
 * ```
 *
 * Чужой ключ, чужое значение, нет строки — МОЛЧА ДЕФОЛТ (микрофон, выкл,
 * выкл): это файл настройки, не договор — битая строка не роняет запись
 * и не красит строку ленты. Файл читается при старте каждой записи —
 * смена настройки не требует перезапуска приложения.
 *
 * ГДЕ СВЕРЕНО: MicTuningTest — дефолты, разбор всех строк, чужие и
 * битые значения молча дают дефолты; строка ленты — MicLineTest.
 */
data class MicTuning(
    /** Источник записи: MIC или VOICE_RECOGNITION (платформа решает). */
    val source: Source = Source.MIC,
    /** Встроенный шумодав (NoiseSuppressor), если устройство умеет. */
    val noise: Boolean = false,
    /** Автоусиление (AutomaticGainControl), если устройство умеет. */
    val agc: Boolean = false,
) {

    /** Источник AudioRecord: имена — как в строке настройки. */
    enum class Source { MIC, VOICE_RECOGNITION }

    /** Человекочитаемое имя для строки настройки. */
    val sourceName: String = when (source) {
        Source.MIC -> "микрофон"
        Source.VOICE_RECOGNITION -> "голос-распознавание"
    }

    /** Есть ли настройка НЕ по дефолту: строка ленты показывает только её. */
    val nonDefault: Boolean = source != Source.MIC || noise || agc

    /** Часть строки ленты: «запись: голос-распознавание + шумодав + агк». */
    val lineName: String =
        "запись: " + sourceName + listOfNotNull(
            if (noise) "шумодав" else null,
            if (agc) "агк" else null,
        ).joinToString(" + ").let { if (it.isEmpty()) "" else " + $it" }

    companion object {

        /** Разобрать текст настройки; битое и чужое — молча дефолты. */
        fun of(text: String): MicTuning {
            var source = Source.MIC
            var noise = false
            var agc = false
            for (raw in text.lines()) {
                val line = raw.trim()
                if (line.isEmpty()) continue
                val key = line.substringBefore(':').trim().lowercase()
                val value = line.substringAfter(':', "").trim().lowercase()
                when (key) {
                    "источник" -> if (value == "голос-распознавание") source = Source.VOICE_RECOGNITION
                    "шумодав" -> if (value == "вкл") noise = true
                    "агк" -> if (value == "вкл") agc = true
                }
            }
            return MicTuning(source, noise, agc)
        }
    }
}
