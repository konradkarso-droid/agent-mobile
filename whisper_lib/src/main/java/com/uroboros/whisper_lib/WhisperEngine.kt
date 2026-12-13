package com.uroboros.whisper_lib

/**
 * Движок слов: PCM (моно, 16 кГц) → текст через whisper.cpp. JNI-модуль по
 * образцу gguf_lib: модель GGML скачивает/кладёт владелец, в репозитории
 * бинарников нет (BIBLE); планировалось в docs/audio.md п. 5.
 *
 * ЧТО ЗДЕСЬ. Один движок на процесс: контекст whisper один, конкурентные
 * вызовы выстраиваются нативным замком — кто медленный, тот ждёт, а не
 * роняет соседа. [load] открывает модель один раз, дальше [transcribe] по
 * записям; [release] закрывает (повторный вызов безвреден).
 *
 * ВХОД ДВА, ОДНА МОДЕЛЬ: [load] — по пути (настольный стенд, модель в
 * файловой системе), [loadFrom] — по дескриптору файла (телефон: SAF
 * отдаёт Uri без пути, как у gguf_lib). Для [loadFrom] имени файла в
 * [modelPath] достаточно для строки прибора — см. KDoc параметра.
 *
 * КАК РАСПОЗНАЁТСЯ. Язык задаётся на движке («ru», «auto» — определить по
 * записи); каждая запись самостоятельна — без контекста прошлых прогонов,
 * чтобы голосовые друг друга не продолжали. Жадный поиск (не пучок):
 * на телефоне медленный вариант хуже быстрого, качество на живых
 * голосовых совпало — таблица в CHECKLIST живой проверки (docs/checklist).
 *
 * ЧЕГО ДВИЖОК НЕ УМЕЕТ (границы, названные честно):
 *  - стриминга нет: запись подаётся целиком (договор Engines.AsrEngine);
 *  - VAD нет: тишина вокруг речи не отрезается до распознавания — участки
 *    даёт сам whisper; длинная тишина удлиняет прогон;
 *  - музыка и шум: whisper может выдать выдуманные слова — вид звука решает
 *    audio.AudioKind ДО движка слов, потребитель обязан сначала спросить;
 *  - меток времени нет: договор прибора — текст и число участков.
 *
 * Методы открыты (open) для подмены в тестах потребителя — тот же приём
 * шва, что OpusDecoder у audio.Heard: тесты подставляют свою реализацию,
 * не трогая нативную библиотеку.
 */
open class WhisperEngine(
    /**
     * Модель для строки прибора: путь к GGML-файлу (например,
     * /sdcard/ggml-base-q5_1.bin) — или только имя файла при загрузке по
     * дескриптору [loadFrom]: имя без пути достаточно [engineName], сам
     * файл открывается дескриптором.
     */
    val modelPath: String,
    /** Потоки распознавания; меньше 1 — решает движок. */
    private val threads: Int = 4,
    /** Язык записи («ru», «auto» — определить по записи). */
    private val language: String = "ru",
) {

    /** Итог распознавания: слова одной строкой и число участков записи. */
    data class Words(val text: String, val segments: Int)

    /** Имя движка для строки «Подробно» — по файлу модели. */
    val engineName: String =
        "whisper " + modelPath.substringAfterLast('/').substringAfterLast('\\').removeSuffix(".bin")

    private var loadedNow: Boolean = false
    private var failure: String? = null

    /** Модель открыта и держится. */
    open val loaded: Boolean get() = loadedNow

    /** Причина последнего отказа; null — отказов не было. */
    open val lastError: String? get() = failure

    /** Открыть модель по пути. Повторный вызов переоткрывает. false — причина в [lastError]. */
    open fun load(): Boolean {
        loadedNow = WhisperLib.nativeLoad(modelPath)
        failure = if (loadedNow) null else WhisperLib.nativeLastError()
        return loadedNow
    }

    /**
     * Открыть модель по дескриптору файла (телефон, SAF — по образцу
     * gguf_lib). Дескриптор остаётся за вызвавшим. false — причина в
     * [lastError].
     */
    open fun loadFrom(fd: Int): Boolean {
        loadedNow = WhisperLib.nativeLoadFromFd(fd)
        failure = if (loadedNow) null else WhisperLib.nativeLastError()
        return loadedNow
    }

    /**
     * Распознать PCM (моно, 16 кГц, сэмплы [-1..1]). null — ошибка, причина
     * в [lastError] (включая «модель не загружена»); пустой текст — не
     * ошибка: whisper выдал ноль участков, слов нет.
     */
    open fun transcribe(pcm: FloatArray): Words? {
        if (!loadedNow) {
            failure = "модель слов не загружена"
            return null
        }
        val text = WhisperLib.nativeTranscribe(pcm, language, threads)
            ?: run {
                failure = WhisperLib.nativeLastError() ?: "распознавание не удалось"
                return null
            }
        failure = null
        return Words(text.trim(), WhisperLib.nativeLastSegments())
    }

    /** Закрыть модель. Безвреден и без модели. */
    fun release() {
        WhisperLib.nativeRelease()
        loadedNow = false
        failure = null
    }
}
