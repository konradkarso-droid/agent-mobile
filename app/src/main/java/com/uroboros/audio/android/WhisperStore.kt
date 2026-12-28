package com.uroboros.audio.android

import android.content.Context
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/**
 * Хранилище модели слов (whisper): файл в filesDir и его скачивание по кнопке
 * владельца — по образцу [VoiceStore] (слой L2). Открывает модель
 * [WhisperOnPhone]: скачанный здесь файл идёт первым, иначе берётся ggml-*.bin
 * из папки моделей, куда его кладёт владелец.
 *
 * МОДЕЛЬ. ggml-small-q5_1.bin из whisper.cpp (Hugging Face, ggerganov):
 * многоязычная (русский понимает), small, сжатая q5_1. Адрес и размер сняты с
 * официальной страницы репозитория, а не прикинуты. Другая модель — другие
 * константы здесь и отдельное решение владельца.
 *
 * КАК ПРОВЕРЯЕТСЯ СКАЧИВАНИЕ. По размеру ([FileFetch]); контрольной суммы нет.
 * Экзамен модели — открыть её движком ([WhisperOnPhone]): битый файл не
 * открывается, и строка слуха называет причину; стереть его можно [clear].
 *
 * ЧЕГО НЕ УМЕЕТ: докачки нет; смену модели на ходу не подхватывает — движок
 * остаётся в памяти до смены движка; VAD-модель и пороги по-прежнему берутся из
 * папки моделей, если она выбрана.
 */
object WhisperStore {

    /** Откуда качается модель. */
    private const val BASE = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main"

    /** Имя файла и в репозитории, и на телефоне: так оно и в строке «Подробно». */
    private const val MODEL_NAME = "ggml-small-q5_1.bin"
    private const val MODEL_BYTES = 190_085_487L

    /** Слово-ссылка в конце строки слуха; экран вешает на него нажатие. */
    const val LINK_WORD = "скачать"

    /** Папка модели слов в filesDir. */
    fun dir(context: Context): File = File(context.filesDir, "whisper")

    /** Файл модели. */
    fun model(context: Context): File = modelIn(dir(context))

    internal fun modelIn(dir: File): File = File(dir, MODEL_NAME)

    internal fun isComplete(file: File): Boolean = file.isFile && file.length() == MODEL_BYTES

    /**
     * Объявленный размер файла с таким именем; null — имя не наше, размер не
     * известен. По нему файл, положенный в папку моделей руками, проверяется
     * до чтения: оборванная закачка не должна читаться впустую.
     */
    internal fun expectedBytes(name: String?): Long? = if (name == MODEL_NAME) MODEL_BYTES else null

    /** Модель на месте целиком. */
    fun downloaded(context: Context): Boolean = isComplete(model(context))

    /** Размер скачивания, байты: для строки прогресса. */
    fun totalBytes(): Long = MODEL_BYTES

    /** Сколько уже скачано, байты: готовый файл или то, что набралось во временном. */
    fun doneBytes(context: Context): Long {
        val model = model(context)
        return if (isComplete(model)) MODEL_BYTES
        else FileFetch.partOf(model).takeIf { it.isFile }?.length() ?: 0L
    }

    /** Ошибка последней попытки скачивания; null — попытки не было или она удалась. */
    val lastError = AtomicReference<String?>(null)

    /** Идёт ли скачивание сейчас. */
    @Volatile
    var downloading = false
        private set

    /**
     * Скачать модель. Блокирующий — звать из фонового потока. null — модель на
     * месте; строка — названная причина. Повторный вызов во время скачивания
     * отказывает: два скачивания писали бы одно временное имя.
     */
    fun download(context: Context): String? {
        if (downloading) return "скачивание уже идёт"
        downloading = true
        try {
            if (downloaded(context)) {
                lastError.set(null)
                return null
            }
            val why = FileFetch.fetch(OkHttpClient(), url(), model(context), MODEL_BYTES, MODEL_NAME)
            lastError.set(why)
            return why
        } finally {
            downloading = false
        }
    }

    /** Стереть скачанное: рука владельца при сомнении в битом файле. */
    fun clear(context: Context) {
        dir(context).deleteRecursively()
    }

    /** Адрес модели; сегмент пути кодирует OkHttp. */
    internal fun url(): String =
        BASE.toHttpUrl().newBuilder().addPathSegment(MODEL_NAME).build().toString()

    /**
     * Строка слуха для экрана. Ссылка [LINK_WORD] стоит последним словом, только
     * пока модели нет и она не качается: экран вешает нажатие на это слово.
     */
    fun line(context: Context): String = line(downloaded(context), downloading, doneBytes(context))

    internal fun line(downloaded: Boolean, downloading: Boolean, doneBytes: Long): String = when {
        downloaded -> "Слух: модель слов скачана — $MODEL_NAME"
        downloading -> "Слух: качается модель слов — ${doneBytes / 1_000_000} из ${MODEL_BYTES / 1_000_000} МБ"
        else -> "Слух: скачанной модели слов нет (${MODEL_BYTES / 1_000_000} МБ) — $LINK_WORD"
    }
}
