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
     * записи — [nativeLastSegments] после успешного вызова.
     */
    external fun nativeTranscribe(samples: FloatArray, language: String, threads: Int): String?

    /** Участков в последнем успешном распознавании; 0 — успеха не было. */
    external fun nativeLastSegments(): Int

    /** Причина последней ошибки; null — ошибок не было. */
    external fun nativeLastError(): String?
}
