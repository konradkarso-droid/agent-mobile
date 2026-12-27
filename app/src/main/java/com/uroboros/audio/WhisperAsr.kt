package com.uroboros.audio

/**
 * Перевод показаний распознавателя в строку прибора. Платформа отвечает за
 * загрузку весов, захват общего замка и чтение результата одной записи.
 *
 * ПРИЧИНЫ МОЛЧАНИЯ обязательны (BIBLE): движка нет — строка назовёт это;
 * модель не открылась — причина от движка; whisper нашёл ноль участков —
 * «речь не найдена», а если участки были сняты как «не речь»
 * (no_speech_prob > 0.6, разбор тракта PR #254, замечание C) — число
 * снятых в причине. text = null всегда с reason.
 *
 * ГРАНИЦА, ПОДТВЕРЖДЁННАЯ ЖИВОЙ ПРОВЕРКОЙ (docs/checklist, таблица
 * слов): музыка и тишина несут НЕ слова — whisper на них выдумывает
 * («[музыка]», строчки песен). Вид звука решает audio.AudioKind ДО
 * этого движка: потребитель обязан сначала спросить вид, как у
 * MoodMeter, — на музыке и тишине звать слова нельзя.
 */
class WhisperAsr(private val reader: Reader? = null) : Engines.AsrEngine {

    fun interface Reader {
        fun read(pcm: DoubleArray): Reading
    }

    sealed interface Reading
    data class Failure(val engine: String, val reason: String) : Reading
    data class Words(
        val engine: String,
        val text: String,
        val segments: Int,
        val dropped: Int,
        val spentMs: Long,
        val vadMs: Long,
    ) : Reading

    override fun transcribe(pcm: DoubleArray): Engines.AsrText {
        val words = when (val result = reader?.read(pcm)) {
            null -> return Engines.AsrText(
                null, "модель слов не загружена — см. docs/audio.md, п. 5", "нет", 0,
            )
            is Failure -> return Engines.AsrText(null, result.reason, result.engine, 0)
            is Words -> result
        }
        if (words.text.isBlank()) {
            val why =
                if (words.dropped > 0) "речь не найдена (снято участков: ${words.dropped})"
                else "речь не найдена"
            return Engines.AsrText(null, why, words.engine, words.segments, words.spentMs, words.vadMs)
        }
        return Engines.AsrText(words.text, null, words.engine, words.segments, words.spentMs, words.vadMs)
    }
}
