package com.uroboros.whisper_lib

/**
 * Низовый JNI-мост к whisper.cpp. Прямо не звать — обёртка [WhisperEngine];
 * имена и подписи здесь — груз: C++ ищет их по автопоиску (без
 * RegisterNatives), consumer-rules.pro держит каждое имя на месте.
 *
 * Тот же мост собирается настольным стендом (хост Linux) для живой проверки
 * слов на записях владельца — см. whisper_lib/README.md.
 */
internal object WhisperLib {
    init {
        System.loadLibrary("whisper_lib")
    }

    /** Открыть модель GGML по пути; false — причина в [nativeLastError]. */
    external fun nativeLoad(path: String): Boolean

    /**
     * Открыть модель GGML по дескриптору файла (SAF: Uri без пути — тот же
     * приём, что у gguf_lib, /proc/self/fd/N внутри). false — причина в
     * [nativeLastError]. Дескриптор закрывает вызвавший — движок держит свой.
     */
    external fun nativeLoadFromFd(fd: Int): Boolean

    /** Закрыть модель и отпустить память. */
    external fun nativeRelease()

    /**
     * Распознать PCM (моно, 16 кГц, сэмплы [-1..1]). Весь текст одним
     * куском; null — ошибка, причина в [nativeLastError]. Число участков
     * записи — [nativeLastSegments] после успешного вызова, снятых по
     * «не речь» (no_speech_prob) — [nativeLastDropped].
     *
     * [vadModelPath] — путь модели VAD (Silero, ggml-silero-*.bin): null
     * или пустая строка — VAD выключен. Путь — настоящий файл (filesDir),
     * НЕ /proc/self/fd: контекст VAD открывается при первом распознавании,
     * когда SAF-дескриптор модели слов уже закрыт — см. WhisperOnPhone.
     *
     * [vadParams] — пороги VAD строкой «порог;мин-речь-мс;мин-тишь-мс;
     * макс-речь-с;запас-мс» (null/пусто/битая — объявленные дефолты):
     * свип порогов на устройстве без пересборки — файл настройки, не
     * договор. Сколько речи VAD оставил — [nativeLastVadMs].
     */
    external fun nativeTranscribe(
        samples: FloatArray,
        language: String,
        threads: Int,
        vadModelPath: String?,
        vadParams: String?,
    ): String?

    /** Участков в последнем успешном распознавании; 0 — успеха не было. */
    external fun nativeLastSegments(): Int

    /** Участков, снятых по «не речь» в последнем успешном распознавании. */
    external fun nativeLastDropped(): Int

    /**
     * Сколько речи (мс) VAD оставил в последнем успешном распознавании;
     * -1 — VAD был выключен, 0 — включён, но речи не нашёл.
     */
    external fun nativeLastVadMs(): Long

    /** Причина последней ошибки; null — ошибок не было. */
    external fun nativeLastError(): String?
}
