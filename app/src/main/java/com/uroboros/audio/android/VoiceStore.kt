package com.uroboros.audio.android

import android.content.Context
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/**
 * Хранилище голоса агента: файлы модели ruslan в filesDir и их скачивание —
 * платформенный механизм (слой L2, по соседству [MicRecorder] и
 * [WhisperOnPhone]). Чистой логике audio нужен только договор
 * [com.uroboros.audio.Engines.TtsEngine]; открывает модель по этим путям
 * [RuslanVoice].
 *
 * ЗАЧЕМ СКАЧИВАЕТ ПРИЛОЖЕНИЕ, а не кладёт владелец, как у whisper: у голоса
 * НЕ одна модель-файл, а ровная сотня мелких — фонемизатор espeak-ng-data
 * это каталог из 122 файлов, и руками владельца в SAF-папку его не
 * перетащить. Поэтому голос живёт в своей папке filesDir и качается сам
 * (BIBLE: бинарников в репо нет — здесь их и нет). Модель — vits-piper
 * ru_RU ruslan (63 МБ) + фонемизатор, ОБРЕЗАННЫЙ до русского и английского
 * (9 МБ вместо 18): весь набор языков не читается никогда, а вес качается
 * каждым обновлением руки.
 *
 * ЧТО ЗА ФАЙЛЫ. Обрезка сверена: русская фраза и фраза с английским
 * названием трека на обрезанном наборе дают PCM, байт-в-байт равный полному
 * (стенд песочницы, sherpa-onnx 1.13.8, ru_RU-ruslan-medium). Поэтому
 * список здесь — ЗАКРЫТЫЙ, константой: имена и число файлов не собираются
 * снаружи, иначе «обрезанность» превратилась бы в догадку. Обрезанный
 * набор: корневые phontab/phonindex/phondata/intonations + словари ru/en +
 * lang/zle/ru* (три варианта), lang/gmw/en* (восемь) и каталог voices
 * целиком — он меньше одного словаря, а фонемизатор читает его при старте.
 *
 * КАК ПРОВЕРЯЕТСЯ СКАЧИВАНИЕ. По наличию и размеру файла: каждый файл
 * ложится во временное имя и переименовывается готовым, обрыв качает
 * заново только свой файл. Контрольных сумм нет: последний и честный
 * экзамен модели — открыть её движком ([RuslanVoice]); битый файл не
 * открывается, и строка прибора называет это. Сервер — Hugging Face, та
 * же страница, откуда бралась модель для сверки стенда.
 *
 * ЧЕГО НЕ УМЕЕТ: докачки по байтам нет (файл качается заново целиком),
 * параллельности нет — вежливее к сети и понятнее по строке прогресса;
 * другие голоса не различаются — голос один (ruslan), второй голос —
 * отдельное решение владельца и отдельная папка.
 */
object VoiceStore {

    /** Откуда качается голос. */
    private const val BASE =
        "https://huggingface.co/csukuangfj/vits-piper-ru_RU-ruslan-medium/resolve/main"

    /** Папка голоса в filesDir. */
    fun dir(context: Context): File = File(context.filesDir, "voice/ruslan")

    /** Файл модели. */
    fun model(context: Context): File = modelIn(dir(context))

    /** Словарь токенов. */
    fun tokens(context: Context): File = tokensIn(dir(context))

    /** Каталог фонемизатора. */
    fun espeakData(context: Context): File = espeakDataIn(dir(context))

    internal fun modelIn(dir: File): File = File(dir, "ruslan.onnx")
    internal fun tokensIn(dir: File): File = File(dir, "tokens.txt")
    internal fun espeakDataIn(dir: File): File = File(dir, "espeak-ng-data")

    /** Имена и размеры файлов фонемизатора: путь-в-каталоге → байты. */
    private val espeakFiles: Map<String, Long> = mapOf(
        "en_dict" to 166944L,
        "intonations" to 2040L,
        "lang/gmw/en" to 140L,
        "lang/gmw/en-029" to 335L,
        "lang/gmw/en-GB-scotland" to 295L,
        "lang/gmw/en-GB-x-gbclan" to 238L,
        "lang/gmw/en-GB-x-gbcwmd" to 188L,
        "lang/gmw/en-GB-x-rp" to 249L,
        "lang/gmw/en-US" to 257L,
        "lang/gmw/en-US-nyc" to 271L,
        "lang/zle/ru" to 57L,
        "lang/zle/ru-LV" to 280L,
        "lang/zle/ru-cl" to 91L,
        "phondata" to 550424L,
        "phondata-manifest" to 21821L,
        "phonindex" to 39074L,
        "phontab" to 55796L,
        "ru_dict" to 8532392L,
        "voices/!v/Alex" to 128L,
        "voices/!v/Alicia" to 474L,
        "voices/!v/Andrea" to 357L,
        "voices/!v/Andy" to 320L,
        "voices/!v/Annie" to 315L,
        "voices/!v/AnxiousAndy" to 361L,
        "voices/!v/Demonic" to 3858L,
        "voices/!v/Denis" to 305L,
        "voices/!v/Diogo" to 379L,
        "voices/!v/Gene" to 281L,
        "voices/!v/Gene2" to 283L,
        "voices/!v/Henrique" to 381L,
        "voices/!v/Hugo" to 378L,
        "voices/!v/Jacky" to 267L,
        "voices/!v/Lee" to 338L,
        "voices/!v/Marco" to 467L,
        "voices/!v/Mario" to 270L,
        "voices/!v/Michael" to 270L,
        "voices/!v/Mike" to 112L,
        "voices/!v/Mr serious" to 3193L,
        "voices/!v/Nguyen" to 280L,
        "voices/!v/Reed" to 202L,
        "voices/!v/RicishayMax" to 233L,
        "voices/!v/RicishayMax2" to 435L,
        "voices/!v/RicishayMax3" to 435L,
        "voices/!v/Storm" to 420L,
        "voices/!v/Tweaky" to 3189L,
        "voices/!v/UniRobot" to 417L,
        "voices/!v/adam" to 75L,
        "voices/!v/anika" to 493L,
        "voices/!v/anikaRobot" to 512L,
        "voices/!v/announcer" to 300L,
        "voices/!v/antonio" to 381L,
        "voices/!v/aunty" to 358L,
        "voices/!v/belinda" to 340L,
        "voices/!v/benjamin" to 201L,
        "voices/!v/boris" to 224L,
        "voices/!v/caleb" to 57L,
        "voices/!v/croak" to 93L,
        "voices/!v/david" to 112L,
        "voices/!v/ed" to 287L,
        "voices/!v/edward" to 151L,
        "voices/!v/edward2" to 152L,
        "voices/!v/f1" to 324L,
        "voices/!v/f2" to 357L,
        "voices/!v/f3" to 375L,
        "voices/!v/f4" to 350L,
        "voices/!v/f5" to 432L,
        "voices/!v/fast" to 149L,
        "voices/!v/grandma" to 263L,
        "voices/!v/grandpa" to 256L,
        "voices/!v/gustave" to 253L,
        "voices/!v/ian" to 3168L,
        "voices/!v/iven" to 261L,
        "voices/!v/iven2" to 279L,
        "voices/!v/iven3" to 262L,
        "voices/!v/iven4" to 261L,
        "voices/!v/john" to 3186L,
        "voices/!v/kaukovalta" to 361L,
        "voices/!v/klatt" to 38L,
        "voices/!v/klatt2" to 38L,
        "voices/!v/klatt3" to 39L,
        "voices/!v/klatt4" to 39L,
        "voices/!v/klatt5" to 39L,
        "voices/!v/klatt6" to 39L,
        "voices/!v/linda" to 350L,
        "voices/!v/m1" to 335L,
        "voices/!v/m2" to 264L,
        "voices/!v/m3" to 300L,
        "voices/!v/m4" to 290L,
        "voices/!v/m5" to 262L,
        "voices/!v/m6" to 188L,
        "voices/!v/m7" to 254L,
        "voices/!v/m8" to 284L,
        "voices/!v/marcelo" to 251L,
        "voices/!v/max" to 225L,
        "voices/!v/michel" to 404L,
        "voices/!v/miguel" to 382L,
        "voices/!v/mike2" to 188L,
        "voices/!v/norbert" to 3189L,
        "voices/!v/pablo" to 3142L,
        "voices/!v/paul" to 284L,
        "voices/!v/pedro" to 352L,
        "voices/!v/quincy" to 354L,
        "voices/!v/rob" to 265L,
        "voices/!v/robert" to 274L,
        "voices/!v/robosoft" to 451L,
        "voices/!v/robosoft2" to 454L,
        "voices/!v/robosoft3" to 455L,
        "voices/!v/robosoft4" to 447L,
        "voices/!v/robosoft5" to 445L,
        "voices/!v/robosoft6" to 287L,
        "voices/!v/robosoft7" to 410L,
        "voices/!v/robosoft8" to 243L,
        "voices/!v/sandro" to 530L,
        "voices/!v/shelby" to 280L,
        "voices/!v/steph" to 364L,
        "voices/!v/steph2" to 367L,
        "voices/!v/steph3" to 377L,
        "voices/!v/travis" to 383L,
        "voices/!v/victor" to 253L,
        "voices/!v/whisper" to 186L,
        "voices/!v/whisperf" to 392L,
        "voices/!v/zac" to 275L
    )

    private const val MODEL_REMOTE = "ru_RU-ruslan-medium.onnx"
    private const val MODEL_BYTES = 63201422L
    private const val TOKENS_BYTES = 921L

    /** Один файл голоса: путь в репозитории, место на телефоне, размер в байтах. */
    internal class Item(val remote: String, val local: File, val size: Long)

    /**
     * Все файлы голоса в порядке скачивания: модель и токены, потом фонемизатор
     * (корень, языки, голоса). Адрес и место складываются только здесь, чтобы
     * скачивание, прогресс и проверка наличия не разошлись. Две вещи легко
     * перепутать: у нас модель лежит как ruslan.onnx, а в репозитории она
     * зовётся иначе; фонемизатор в репозитории лежит под каталогом
     * espeak-ng-data, а не в корне.
     */
    internal fun items(dir: File): List<Item> =
        listOf(
            Item(MODEL_REMOTE, modelIn(dir), MODEL_BYTES),
            Item("tokens.txt", tokensIn(dir), TOKENS_BYTES),
        ) + sortedEspeak().map { (name, size) ->
            Item("espeak-ng-data/$name", File(espeakDataIn(dir), name), size)
        }

    private fun Item.present(): Boolean = local.isFile && local.length() == size

    /** Всё ли на месте: модель, токены и все файлы фонемизатора по размеру. */
    fun downloaded(context: Context): Boolean = items(dir(context)).all { it.present() }

    /** Суммарный размер скачивания, байты: для строки прогресса. */
    fun totalBytes(): Long = MODEL_BYTES + TOKENS_BYTES + espeakFiles.values.sum()

    /** Сколько уже скачано, байты: для строки прогресса. */
    fun doneBytes(context: Context): Long =
        items(dir(context)).filter { it.present() }.sumOf { it.size }

    /** Ошибка последней попытки скачивания; null — попытки не было. */
    val lastError = AtomicReference<String?>(null)

    /** Идёт ли скачивание сейчас. */
    @Volatile
    var downloading = false
        private set

    /**
     * Скачать недостающее. Блокирующий — звать из фонового потока; прогресс
     * виден [doneBytes]. null — всё на месте; строка — названная причина.
     * Повторный вызов во время скачивания отказывает: два скачивания
     * писали бы одни и те же временные имена.
     */
    fun download(context: Context): String? {
        if (downloading) return "скачивание уже идёт"
        downloading = true
        try {
            val client = OkHttpClient()
            for (item in items(dir(context))) {
                if (item.present()) continue
                val why = fetch(client, item)
                if (why != null) {
                    lastError.set(why)
                    return why
                }
            }
            lastError.set(null)
            return null
        } finally {
            downloading = false
        }
    }

    /** Стереть скачанное: рука владельца при сомнении в битых файлах. */
    fun clear(context: Context) {
        dir(context).deleteRecursively()
    }

    /** Порядок скачивания фонемизатора: корень, потом языки, потом голоса. */
    private fun sortedEspeak(): List<Pair<String, Long>> =
        espeakFiles.entries.sortedWith(
            compareBy({ !it.key.startsWith("lang/") }, { it.key })
        ).map { it.key to it.value }

    /** Скачать [item] с проверкой размера; null — готово. */
    private fun fetch(client: OkHttpClient, item: Item): String? {
        val dest = item.local
        val part = File(dest.parentFile, dest.name + ".part")
        runCatching { part.delete() }
        dest.parentFile?.mkdirs()
        return try {
            val call = client.newCall(Request.Builder().url(url(item.remote)).build())
            call.execute().use { response ->
                if (!response.isSuccessful) return "сервер отдал ${response.code} на ${item.remote}"
                val body = response.body ?: return "сервер отдал пустой файл"
                body.byteStream().use { input ->
                    part.outputStream().use { output -> input.copyTo(output, 64 * 1024) }
                }
                if (part.length() != item.size) {
                    "файл ${dest.name} скачался не целиком (${part.length()} из ${item.size})"
                } else {
                    if (part.renameTo(dest)) null else "файл ${dest.name} не записался"
                }
            }
        } catch (e: Exception) {
            "сеть не дала скачать ${dest.name}: ${e.javaClass.simpleName}"
        }
    }

    /**
     * Адрес файла. Сегменты пути кодирует OkHttp: пробел в имени голоса
     * («voices/!v/Mr serious») становится %20, а не «+», как у веб-формы, и
     * сервер находит файл.
     */
    internal fun url(remote: String): String =
        BASE.toHttpUrl().newBuilder().addPathSegments(remote).build().toString()
}
