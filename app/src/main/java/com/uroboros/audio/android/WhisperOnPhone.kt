package com.uroboros.audio.android

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.uroboros.audio.Engines
import com.uroboros.llm.ModelFolder
import com.uroboros.whisper_lib.WhisperEngine

/**
 * Движок слов на телефоне: где лежит модель whisper и как её открыть —
 * платформенный механизм (слой L2, как [MicRecorder] и [OpusMediaCodec]
 * в этой же папке). Чистой логике audio нужен только договор
 * [Engines.AsrEngine] — сюда она не смотрит.
 *
 * ЗАЧЕМ. Гейт и экран читают слова записей (docs/audio.md п. 5), а модель
 * GGML в репо не лежит: её либо кладёт владелец в папку моделей, ту же, что
 * для LLM (BIBLE: бинарники — вручную), либо она скачивается кнопкой экрана в
 * filesDir ([WhisperStore]); скачанная идёт первой. LLM-модели —
 * `.gguf`, whisper — `ggml-*.bin` БЕЗ silero/vad (разбор тракта, PR #254,
 * замечание G: маска без исключения взяла бы и VAD-модель — с моделью
 * small в папке «silero» шёл бы по алфавиту ПЕРВЫМ, и движок открыл бы
 * VAD как whisper): одна папка, разные суффиксы, списки моделей друг
 * друга не засоряют ([ModelFolder] перебирает `.gguf`,
 * этот механизм — свой суффикс).
 *
 * КАК ОТКРЫВАЕТСЯ. SAF даёт `content://` Uri без пути к файлу, а нативному
 * whisper нужен файл — тот же приём, что у gguf_lib:
 * `openFileDescriptor` → `loadFrom(fd)` → `/proc/self/fd/N` внутри моста
 * (см. whisper_lib.cpp). Скачанный файл — настоящий путь, он открывается
 * `load()` без дескриптора. Загрузка синхронная и небыстрая: первый
 * голосовой после старта приложения ждёт её — дальше контекст whisper
 * живёт до переключения на TinyASR или конца процесса, один на всех (нативный замок выстраивает
 * конкурентные вызовы).
 *
 * ПРОВАЛ ЗАПОМИНАЕТСЯ ДО СМЕНЫ ФАЙЛА. Смонтированный движок кэшируется;
 * если модели нет или она битая — возвращается заглушка [Engines.NoAsr] с
 * причиной. Тот же набор файлов (скачанный и в папке моделей: имя, размер,
 * время) заново не открывают: битая модель в сотни мегабайт читалась бы
 * на каждом голосовом, а это нагрев телефона впустую. Файл положили, заменили
 * или докачали — отпечаток изменился, и следующий голосовой пробует снова,
 * без перезапуска приложения.
 *
 * ЧЕГО НЕ УМЕЕТ: скорость на устройстве не мерилась (замер — за
 * владельцем, docs/checklist/SLOVA_WHISPER_2026-12-13.md: тот же мост на
 * столе быстрее реального времени); папку не перебирает — берёт первый
 * `ggml-*.bin` без silero/vad по имени; несколько моделей whisper не
 * различает. VAD-модель из той же папки копируется в filesDir/vad один
 * раз (разбор тракта, PR #254, замечание B): контекст VAD whisper
 * открывает при ПЕРВОМ распознавании, когда SAF-дескриптор модели слов
 * уже закрыт — /proc/self/fd тут не годится, нужен живой путь; нет модели
 * или не скопировалась — VAD выключен, слова работают без него
 * (не ошибка: причина молчания слов от этого не зависит).
 *
 * ГДЕ СВЕРЕНО: JNI-вход fd — настольный стенд того же моста (CHECKLIST
 * живой проверки слов); выбор файла и открытие SAF — на устройстве
 * владельца, JVM-тестов у DocumentFile нет (как у [MicRecorder]).
 */
object WhisperOnPhone {

    private var active: WhisperEngine? = null

    /** Только под общим замком распознавания. Файлы Whisper остаются на месте. */
    @Synchronized
    internal fun release() {
        active?.release()
        active = null
        mounted = null
    }

    private fun remember(engine: WhisperEngine) = AudioNative.whisper(engine).also { active = engine }

    @Volatile
    private var mounted: Engines.AsrEngine? = null

    /** Неудачный монтаж: по какому набору файлов пробовали и с каким ответом. */
    private class Failed(val signature: String, val engine: Engines.AsrEngine)

    @Volatile
    private var failed: Failed? = null

    /**
     * ASR для потребителей (гейт — строка вложения, экран — строка записи):
     * смонтированный whisper или заглушка с причиной. Блокирует поток на
     * время загрузки модели (только первая попытка на данный набор файлов).
     */
    fun asr(context: Context): Engines.AsrEngine {
        mounted?.let { return it }
        return synchronized(this) {
            mounted ?: run {
                val app = context.applicationContext
                val signature = signature(app)
                failed?.takeIf { it.signature == signature }?.engine
                    ?: mount(app).also {
                        if (it is Engines.NoAsr) failed = Failed(signature, it) else { mounted = it; failed = null }
                    }
            }
        }
    }

    /** Отпечаток того, из чего можно открыть модель: скачанный файл и файл папки моделей. */
    private fun signature(app: Context): String {
        val folder = ModelFolder.folderUri(app)
        val file = folder?.let { whisperFile(app, it) }
        return "${WhisperStore.model(app).length()}|${folder != null}|${file?.uri}|${file?.length()}|${file?.lastModified()}"
    }

    /** Найти и открыть модель; неудача — заглушка с причиной (запоминается до смены файлов). */
    private fun mount(app: Context): Engines.AsrEngine {
        val folder = ModelFolder.folderUri(app)
        if (WhisperStore.downloaded(app)) return openStored(app, folder)
        if (folder == null) {
            return Engines.NoAsr("папка моделей не выбрана — слово не читается, выбрать на экране модели")
        }
        val file = whisperFile(app, folder)
            ?: return Engines.NoAsr("в папке моделей нет ggml-*.bin — модель слов не положена")
        val expected = WhisperStore.expectedBytes(file.name)
        if (expected != null && file.length() != expected) {
            return Engines.NoAsr(
                "файл ${file.name} в папке моделей скачан не целиком: ${file.length()} из $expected Б — " +
                    "скачать заново (строка «Слух» на экране)",
            )
        }
        val engine = WhisperEngine(
            file.name ?: "ggml-безымянный.bin",
            vadModelPath = vadModel(app, folder),
            vadParams = vadParams(app, folder),
        )
        val fd = try {
            app.contentResolver.openFileDescriptor(file.uri, "r") ?: return openRefused(engine)
        } catch (e: Exception) {
            return openRefused(engine, e.javaClass.simpleName)
        }
        return fd.use {
            if (engine.loadFrom(it.fd)) remember(engine) else Engines.NoAsr(
                (engine.lastError ?: "модель слов не открылась") + " (${file.name}, ${file.length()} Б)",
            )
        }
    }

    /** Модель, скачанная кнопкой: настоящий файл в filesDir; не открылась — причина, не SAF. */
    private fun openStored(app: Context, folder: Uri?): Engines.AsrEngine {
        val engine = WhisperEngine(
            WhisperStore.model(app).absolutePath,
            vadModelPath = folder?.let { vadModel(app, it) },
            vadParams = folder?.let { vadParams(app, it) },
        )
        return if (engine.load()) remember(engine) else Engines.NoAsr(
            engine.lastError ?: "скачанная модель слов не открылась — стереть и скачать заново",
        )
    }

    private fun openRefused(engine: WhisperEngine, why: String? = null): Engines.NoAsr =
        Engines.NoAsr("файл модели слов не открылся — ${why ?: engine.lastError ?: "SAF не дал дескриптор"}")

    /** Первый `ggml-*.bin` папки по имени, silero/vad-модели VAD исключены
     * (иначе с моделью small в папке первой по алфавиту легла бы VAD —
     * PR #254, замечание G). */
    private fun whisperFile(context: Context, folder: Uri): DocumentFile? =
        runCatching {
            DocumentFile.fromTreeUri(context, folder)?.listFiles()
                ?.filter {
                    val n = it.name?.lowercase() ?: return@filter false
                    it.isFile && n.startsWith("ggml-") && n.endsWith(".bin") &&
                        !n.contains("silero") && !n.contains("vad")
                }
                ?.sortedBy { it.name }
                ?.firstOrNull()
        }.getOrNull()

    /**
     * VAD-модель папки (ggml-*silero*.bin / ggml-*vad*.bin, ~2 МБ),
     * скопированная в filesDir/vad один раз: контекст VAD whisper
     * открывает при первом распознавании — путь обязан быть настоящим
     * файлом, SAF-дескриптор к тому моменту закрыт. null — модели нет или
     * не скопировалась: VAD выключен, слова работают без него.
     */
    private fun vadModel(app: Context, folder: Uri): String? = runCatching {
        val src = DocumentFile.fromTreeUri(app, folder)?.listFiles()
            ?.firstOrNull {
                val n = it.name?.lowercase() ?: return@firstOrNull false
                it.isFile && n.startsWith("ggml-") && n.endsWith(".bin") &&
                    (n.contains("silero") || n.contains("vad"))
            } ?: return null
        val dst = java.io.File(java.io.File(app.filesDir, "vad"), src.name ?: "ggml-silero.bin")
        if (!dst.exists() || dst.length() != src.length()) {
            dst.parentFile?.mkdirs()
            app.contentResolver.openInputStream(src.uri)?.use { input ->
                dst.outputStream().use { input.copyTo(it) }
            } ?: return null
        }
        dst.absolutePath
    }.getOrNull()

    /**
     * Пороги VAD из папки моделей — файл «пороги-vad.txt», одна строка
     * «порог;мин-речь-мс;мин-тишь-мс;макс-речь-с;запас-мс» (например
     * «0.5;250;300;28;200»): папка принадлежит владельцу — свип порогов
     * любым проводником/редактором на телефоне, без пересборки и без adb.
     * Живой замер и решение владельца —
     * docs/checklist/ZAMER_SLOV_2026-12-15.md. null — файла нет или пуст:
     * мост берёт объявленные дефолты. Битая строка — тоже дефолты: файл
     * настройки, не договор; молча не роняет распознавание.
     */
    private fun vadParams(app: Context, folder: Uri): String? = runCatching {
        val src = DocumentFile.fromTreeUri(app, folder)?.listFiles()
            ?.firstOrNull {
                val n = it.name?.lowercase() ?: return@firstOrNull false
                it.isFile && n == "пороги-vad.txt"
            } ?: return null
        app.contentResolver.openInputStream(src.uri)?.use { input ->
            input.readBytes().toString(Charsets.UTF_8).trim().takeIf { it.isNotEmpty() }
        }
    }.getOrNull()
}
