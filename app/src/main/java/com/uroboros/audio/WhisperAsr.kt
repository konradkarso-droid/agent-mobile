package com.uroboros.audio

import com.uroboros.audio.android.AudioNative
import com.uroboros.whisper_lib.WhisperEngine

/**
 * ASR прибора — реализация [Engines.AsrEngine] на whisper_lib: PCM моно
 * 16 кГц → слова. План — docs/audio.md п. 5; движок — JNI-модуль
 * whisper_lib по образцу gguf_lib, модель GGML скачивает владелец.
 *
 * ПОЧЕМУ ШОВ — САМ [WhisperEngine] (методы открыты), а не отдельный
 * интерфейс: тот же приём, что OpusDecoder у Heard, — тесты подменяют
 * движок своей реализацией, не трогая нативную библиотеку; настоящему
 * потребителю лишний интерфейс не нужен.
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
class WhisperAsr(private val engine: WhisperEngine? = null) : Engines.AsrEngine {

    override fun transcribe(pcm: DoubleArray): Engines.AsrText = AudioNative.run {
        transcribeLocked(pcm)
    }

    private fun transcribeLocked(pcm: DoubleArray): Engines.AsrText {
        val e = engine ?: return Engines.AsrText(
            null, "модель слов не загружена — см. docs/audio.md, п. 5", "нет", 0,
        )
        if (!e.loaded) {
            return Engines.AsrText(null, e.lastError ?: "модель слов не открыта", e.engineName, 0)
        }
        val words = e.transcribe(FloatArray(pcm.size) { pcm[it].toFloat() })
            ?: return Engines.AsrText(null, e.lastError ?: "распознавание не удалось", e.engineName, 0)
        if (words.text.isBlank()) {
            val why =
                if (words.dropped > 0) "речь не найдена (снято участков: ${words.dropped})"
                else "речь не найдена"
            return Engines.AsrText(null, why, e.engineName, words.segments, words.spentMs, words.vadMs)
        }
        return Engines.AsrText(words.text, null, e.engineName, words.segments, words.spentMs, words.vadMs)
    }
}
