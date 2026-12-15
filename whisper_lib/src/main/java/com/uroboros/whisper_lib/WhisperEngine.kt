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
 * чтобы голосовые друг друга не продолжали. Жадный поиск — один кандидат
 * (best_of=1) и БЕЗ температурного fallback: дефолтный temperature_inc > 0
 * заставляет модель перегонять неуверенное место с поднятой температурой и
 * сочинять — для агента честное «не разобрал» лучше выдуманной фразы;
 * не-речевые токены ([музыка], титры) подавлены (разбор тракта, PR #254,
 * замечание C). Участки, где модель сама сказала «не речь»
 * (no_speech_prob > 0.6), снимаются — их число едет в [Words.dropped]
 *
 * ЧЕГО ДВИЖОК НЕ УМЕЕТ (границы, названные честно):
 *  - стриминга нет: запись подаётся целиком (договор Engines.AsrEngine);
 *  - VAD — только движка и только при поданной модели ([vadModelPath]):
 *    тишина и музыка отрезаются ДО декодирования (Silero внутри пина
 *    v1.9.6, ~2 МБ, кладёт владелец в папку моделей — разбор тракта,
 *    PR #254, замечание B: раньше он был просто не выставлен). Нет модели
 *    — VAD выключен, запись идёт whisper целиком; пороги ОБЪЯВЛЕНЫ, не
 *    замерены — перекрываются строкой [vadParams] (телефон читает
 *    «пороги-vad.txt» из папки моделей, свип без пересборки), живой
 *    замер и решение
 *    владельца (docs/checklist/VAD_SLOV_2026-12-15.md,
 *    docs/checklist/ZAMER_SLOV_2026-12-15.md);
 *  - музыка и шум: whisper может выдать выдуманные слова — вид звука решает
 *    audio.AudioKind ДО движка слов, потребитель обязан сначала спросить;
 *  - меток времени по участкам нет: договор прибора — текст, число
 *    участков и сколько речи оставил VAD ([Words.vadMs]), не тики.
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
    /**
     * Путь модели VAD (Silero, ggml-silero-*.bin, настоящий файл —
     * копия в filesDir, не SAF-дескриптор: контекст VAD открывается при
     * первом распознавании). null/пусто — VAD выключен, это не ошибка.
     */
    private val vadModelPath: String? = null,
    /**
     * Пороги VAD строкой «порог;мин-речь-мс;мин-тишь-мс;макс-речь-с;
     * запас-мс» (например «0.5;250;300;28;200») — свип порогов на
     * устройстве без пересборки: телефон читает «пороги-vad.txt» из
     * папки моделей
     * (WhisperOnPhone). null/пусто/битая строка — объявленные дефолты
     * моста, это файл настройки, не договор.
     */
    private val vadParams: String? = null,
) {

    /**
     * Итог распознавания: слова одной строкой, число участков записи,
     * число снятых по «не речь» (no_speech_prob > 0.6) — и измеримость
     * живого замера: [vadMs] — сколько речи (мс) оставил VAD (-1 — выключен),
     * [spentMs] — сколько считал движок (0 — подмена в тестах не меряет).
     */
    data class Words(
        val text: String,
        val segments: Int,
        val dropped: Int = 0,
        val vadMs: Long = -1,
        val spentMs: Long = 0,
    )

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
     * ошибка: whisper выдал ноль участков или VAD не нашёл речи, слов нет
     * (снятые участки — в [Words.dropped]).
     */
    open fun transcribe(pcm: FloatArray): Words? {
        if (!loadedNow) {
            failure = "модель слов не загружена"
            return null
        }
        val startedAt = System.nanoTime()
        val text = WhisperLib.nativeTranscribe(pcm, language, threads, vadModelPath, vadParams)
            ?: run {
                failure = WhisperLib.nativeLastError() ?: "распознавание не удалось"
                return null
            }
        failure = null
        return Words(
            text.trim(),
            WhisperLib.nativeLastSegments(),
            WhisperLib.nativeLastDropped(),
            WhisperLib.nativeLastVadMs(),
            (System.nanoTime() - startedAt) / 1_000_000,
        )
    }

    /** Закрыть модель. Безвреден и без модели. */
    fun release() {
        WhisperLib.nativeRelease()
        loadedNow = false
        failure = null
    }
}
