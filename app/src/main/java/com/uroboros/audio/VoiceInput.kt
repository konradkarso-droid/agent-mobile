package com.uroboros.audio

/**
 * Один порядок для голосового и микрофона. Исходный замер остаётся виден
 * даже при разногласии. Слова получает только выбранный движок, один раз.
 */
object VoiceInput {
    enum class Opinion(val line: String) {
        SPEECH("Silero слышит речь"),
        ABSENT("Silero не подтвердил речь"),
        FAILED("Silero недоступен"),
        STOPPED("проверка Silero остановлена"),
    }

    /** null — выбранный движок не поддерживает отдельный детектор. */
    interface WithDetector : Engines.AsrEngine {
        fun probe(pcm: DoubleArray): Opinion?
    }

    data class Reading(val words: Engines.AsrText?, val opinion: Opinion?) {
        val note: String get() = opinion?.let { " · ${it.line}" }.orEmpty()
    }

    fun read(kind: AudioKind.Kind, pcm: DoubleArray, engine: Engines.AsrEngine?): Reading {
        val opinion = when (kind) {
            AudioKind.Kind.NOT_ENOUGH -> return Reading(null, null)
            AudioKind.Kind.SPEECH, AudioKind.Kind.UNCLEAR -> null
            AudioKind.Kind.MUSIC, AudioKind.Kind.SILENCE -> {
                val signal = (engine as? WithDetector)?.probe(pcm)
                if (signal != Opinion.SPEECH) return Reading(null, signal)
                signal
            }
        }
        return Reading(engine?.transcribe(pcm), opinion)
    }
}
