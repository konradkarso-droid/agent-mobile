package com.uroboros.audio.android

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.uroboros.audio.Engines
import com.uroboros.audio.WhisperAsr
import com.uroboros.llm.ModelFolder
import com.uroboros.whisper_lib.WhisperEngine

/**
 * Движок слов на телефоне: где лежит модель whisper и как её открыть —
 * платформенный механизм (слой L2, как [MicRecorder] и [OpusMediaCodec]
 * в этой же папке). Чистой логике audio нужен только договор
 * [Engines.AsrEngine] — сюда она не смотрит.
 *
 * ЗАЧЕМ. Гейт и экран читают слова записей (docs/audio.md п. 5), а модель
 * GGML (~57 МБ base Q5_1) в репо не лежит — её кладёт владелец в папку
 * моделей, ту же, что для LLM (BIBLE: бинарники — вручную). LLM-модели —
 * `.gguf`, whisper — `ggml-*.bin`: одна папка, разные суффиксы, списки
 * моделей друг друга не засоряют ([ModelFolder] перебирает `.gguf`,
 * этот механизм — свой суффикс).
 *
 * КАК ОТКРЫВАЕТСЯ. SAF даёт `content://` Uri без пути к файлу, а нативному
 * whisper нужен файл — тот же приём, что у gguf_lib:
 * `openFileDescriptor` → `loadFrom(fd)` → `/proc/self/fd/N` внутри моста
 * (см. whisper_lib.cpp). Загрузка синхронная и небыстрая (~57 МБ): первый
 * голосовой после старта приложения ждёт её — дальше контекст whisper
 * живёт до конца процесса, один на всех (нативный замок выстраивает
 * конкурентные вызовы).
 *
 * ПРОВАЛ НЕ ЗАПОМИНАЕТСЯ. Смонтированный движок кэшируется; если модели
 * нет или она битая — возвращается заглушка [Engines.NoAsr] с причиной, и
 * СЛЕДУЮЩИЙ голосовой пробует снова: владелец может доложить модель без
 * перезапуска приложения. Битый файл перечитывается на каждом голосовом —
 * честнее, чем молчать до перезапуска.
 *
 * ЧЕГО НЕ УМЕЕТ: скорость на устройстве не мерилась (замер — за
 * владельцем, docs/checklist/SLOVA_WHISPER_2026-12-13.md: тот же мост на
 * столе быстрее реального времени); папку не перебирает — берёт первый
 * `ggml-*.bin` по имени; несколько моделей whisper не различает.
 *
 * ГДЕ СВЕРЕНО: JNI-вход fd — настольный стенд того же моста (CHECKLIST
 * живой проверки слов); выбор файла и открытие SAF — на устройстве
 * владельца, JVM-тестов у DocumentFile нет (как у [MicRecorder]).
 */
object WhisperOnPhone {

    /** Смонтированный движок: один на процесс, живёт до конца. */
    @Volatile
    private var mounted: Engines.AsrEngine? = null

    /**
     * ASR для потребителей (гейт — строка вложения, экран — строка записи):
     * смонтированный whisper или заглушка с причиной. Блокирует поток на
     * время загрузки модели (только первый успешный вызов).
     */
    fun asr(context: Context): Engines.AsrEngine =
        mounted ?: synchronized(this) { mounted ?: mount(context.applicationContext) }

    /** Найти и открыть модель; неудача — заглушка с причиной, не запоминается. */
    private fun mount(app: Context): Engines.AsrEngine {
        val folder = ModelFolder.folderUri(app)
            ?: return Engines.NoAsr("папка моделей не выбрана — слово не читается, выбрать на экране модели")
        val file = whisperFile(app, folder)
            ?: return Engines.NoAsr("в папке моделей нет ggml-*.bin — модель слов не положена")
        val engine = WhisperEngine(file.name ?: "ggml-безымянный.bin")
        val fd = try {
            app.contentResolver.openFileDescriptor(file.uri, "r") ?: return openRefused(engine)
        } catch (e: Exception) {
            return openRefused(engine, e.javaClass.simpleName)
        }
        return fd.use {
            if (engine.loadFrom(it.fd)) WhisperAsr(engine) else Engines.NoAsr(
                engine.lastError ?: "модель слов не открылась",
            )
        }
    }

    private fun openRefused(engine: WhisperEngine, why: String? = null): Engines.NoAsr =
        Engines.NoAsr("файл модели слов не открылся — ${why ?: engine.lastError ?: "SAF не дал дескриптор"}")

    /** Первый `ggml-*.bin` папки по имени; null — таких файлов нет. */
    private fun whisperFile(context: Context, folder: Uri): DocumentFile? =
        runCatching {
            DocumentFile.fromTreeUri(context, folder)?.listFiles()
                ?.filter { it.isFile && it.name?.lowercase()?.startsWith("ggml-") == true &&
                    it.name!!.lowercase().endsWith(".bin") }
                ?.sortedBy { it.name }
                ?.firstOrNull()
        }.getOrNull()
}
