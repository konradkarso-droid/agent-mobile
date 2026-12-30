package com.uroboros.audio

/**
 * Решение, становится ли запись с экрана репликой владельца. Неясная запись
 * остаётся показанием прибора: владелец не делегировал это решение классификатору.
 */
object MicTurn {

    sealed interface Read {
        data class Turn(val text: String) : Read
        data class NotTurn(val why: String) : Read
    }

    fun of(
        metered: AudioKind.Result,
        words: Engines.AsrText?,
        headphones: Boolean,
        opinion: VoiceInput.Opinion? = null,
    ): Read {
        val whyNotSpeech = when (metered.kind) {
            AudioKind.Kind.SPEECH -> null
            AudioKind.Kind.MUSIC -> if (opinion == VoiceInput.Opinion.SPEECH) null else "музыка"
            AudioKind.Kind.SILENCE -> if (opinion == VoiceInput.Opinion.SPEECH) null else "тишина"
            AudioKind.Kind.NOT_ENOUGH -> "короче секунды, не сужу"
            AudioKind.Kind.UNCLEAR -> "неясно: сплошной звук без пауз"
        }
        if (whyNotSpeech != null) return Read.NotTurn(whyNotSpeech)
        if (!headphones) return Read.NotTurn("без наушников")
        val text = words?.text?.replace(Regex("\\s+"), " ")?.trim()
        if (text.isNullOrEmpty()) {
            return Read.NotTurn("движок молчит: ${words?.reason ?: "нет распознанных слов"}")
        }
        return Read.Turn(text)
    }
}
