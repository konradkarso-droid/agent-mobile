package com.uroboros.audio

import kotlin.math.roundToInt

/**
 * Строка ленты о звуковом вложении — «что я услышал во входящем файле»:
 * голосовое телеграма (Ogg/Opus) и музыкальный файл (mp3 с ID3). Чистая
 * логика: байты на входе, строка для ленты и памяти на выходе.
 *
 * ЗАЧЕМ. Сообщение без текста тонет в ленте: слова чата не берут вложение
 * без подписи (gate.TgWords — «не текст»), и ход теряется целиком. У
 * документа строку ленты собирает гейт по имени файла (GateLink,
 * «Приложен документ…»); у звука имени нет — строку собирают ПРИБОРЫ по
 * байтам: измеренное, а не заявленное (канон слоя, docs/audio.md).
 *
 * КАК СЧИТАЕТСЯ. Голосовое: контейнер разбирает [Ogg] (страницы RFC 3533,
 * OpusHead RFC 7845), длительность — гранулы минус preskip, округлённая
 * к целым секундам. Затем, если подан [OpusDecoder], — вердикт «слуха»
 * [AudioKind] по декодированному PCM: вид и решившее число с чертой;
 * черты вшиты в прибор, строка читает их из констант. Если вид решён
 * «речь» и потребитель подал ASR — слова записи тем же PCM (см. ниже).
 * Музыка: теги читает [Tags] (ID3v2.3/2.4, TPE1/TIT2), строка несёт
 * «Исполнитель — Название», а если теги назвали обоих — и текст песни:
 * LRCLIB по шву [Lyrics.Http] (п. 6 плана), слова песни — те же «слова
 * записи», что у голосового, и едут целиком.
 *
 * ДЕКОДЕР И СЛОВА — ШВЫ С ДВУМЯ РУЧЬЯМИ. Контейнер и
 * вердикт здесь; PCM отдаёт платформа (Android — MediaCodec, настольный
 * стенд — Concentus) двумя ручьями — приборам и словам, см. [OpusDecoder].
 * Слова — [Engines.AsrEngine], поданный потребителем (у
 * прибора — whisper_lib по модели из папки моделей владельца). Слова
 * спрашиваются при виде «речь» — С РУЧАТЕЛЬСТВОМ — и при «неясно»
 * (сплошной звук без пауз: речь поверх гула) — БЕЗ РУЧАТЕЛЬСТВА:
 * правило 5 самого прибора, до этой правки не исполнявшееся (разбор
 * тракта, PR #254, замечание D). «Сочиняет» закрыто внутри движка
 * (VAD + фильтр no_speech_prob, ветка vad-slov), а на музыке и тишине
 * whisper по-прежнему сочиняет («[музыка]», строчки песен — живая
 * проверка, docs/checklist/SLOVA_WHISPER_2026-12-13.md), вид решает
 * слух ДО слов.
 * Шов не подан или отказался — строка НЕ врёт: длительность остаётся,
 * слух и слова молчат с названной причиной.
 *
 * ЧЕГО В СТРОКЕ НЕТ — СОЗНАТЕЛЬНО. Слов нет у музыки и тишины — там теги
 * и вердикт, не текст. Меток времени у слов нет и обрезки их нет:
 * молчаливая потеря хвоста голосового была бы ложью про чужие слова,
 * лента получает текст целиком (п. 5 плана — whisper_lib).
 *
 * ЧЕГО НЕ УМЕЕТ: длительность mp3 не мерит (декодера mp3 нет, Tags читает
 * только начало файла); Opus-файл с чужой сеткой не пересэмплирует
 * контейнерной мерой — длительности это не мешает; битый контейнер —
 * честный отказ в строке, не пустота: лента знает, что голосовое пришло.
 *
 * ГДЕ СВЕРЕНО: HeardTest — синтетический Ogg собирает сам прибор
 * (Ogg.writeOpus, круг RoundTrip), вердикты — canned-PCM на все ветки
 * прибора и отказ декодера, слова — движок-подмена на все ветки
 * (слова в строке, причина молчания, музыка без слов); mp3 — байты ID3
 * по RFC; живые файлы — стенд замера (32 записи владельца: строка
 * сходится с метками 32/32, docs/checklist/ZAMER_SLUHA_2026-12-13.md);
 * слова на живых записях — docs/checklist/SLOVA_WHISPER_2026-12-13.md.
 */
object Heard {

    /**
     * Декодер Opus-пакетов в PCM — платформенный шов (Android MediaCodec,
     * настольный Concentus). На входе уже разобранный контейнер: заголовок
     * и звуковые пакеты; на выходе ДВА ручья PCM 16 кГц моно в −1..1 — сетка
     * приборов [AudioKind.SAMPLE_RATE] — или причина отказа. Отказ — не
     * пустота. Два выхода, а не один (разбор тракта, PR #254, замечание A):
     * [Pcm.meter] — бокс-сетка, на которой ЗАМЕРЕНЫ черты приборов слуха
     * (чужой ресемпл рвал бы щель замера), [Pcm.words] — честный даунсэмпл
     * [Decimate3] для движка слов: шипящие согласные не заворачиваются
     * в речевую полосу. Слить их — решение будущего перемера черт (32 файла
     * владельца), не этого шва.
     */
    fun interface OpusDecoder {
        fun decode(stream: Ogg.Stream, head: Ogg.OpusHead): Decode
    }

    /** Ответ декодера: слышимые отсчёты или названная причина молчания. */
    sealed interface Decode {
        /**
         * @param meter PCM для приборов слуха — бокс-сетка замера черт.
         * @param words PCM для движка слов — FIR-даунсэмпл [Decimate3].
         */
        data class Pcm(val meter: DoubleArray, val words: DoubleArray) : Decode
        data class Refused(val why: String) : Decode
    }

    /**
     * Строка о голосовом: длительность своей мерой; вердикт слуха — если
     * декодер подан и справился; слова — если подан ASR и вид решён
     * «речь» (с ручательством) или «неясно» (без ручательства; на музыке
     * и тишине слов не спрашивают — движок сочиняет).
     */
    fun voiceLine(bytes: ByteArray, decoder: OpusDecoder? = null, asr: Engines.AsrEngine? = null): String {
        val stream = Ogg.packets(bytes) ?: return "[Голосовое: контейнер не разобрался]"
        val head = Ogg.opusHead(stream.packets.firstOrNull()?.data ?: ByteArray(0))
            ?: return "[Голосовое: заголовок Opus не найден]"
        val sec = Ogg.durationSec(stream, head) ?: return "[Голосовое: длительность не сошлась]"
        val heard = when (val d = decoder?.decode(stream, head)) {
            null -> null
            is Decode.Refused -> "слух: не услышано — ${d.why}"
            is Decode.Pcm -> {
                // Вид решается один раз: вердикт и решение о словах — один
                // замер, дважды мерить одну запись — врать дважды. РЕЧЬ
                // пускается с ручательством, НЕЯСНО (сплошной звук без
                // пауз — гул под речью) — без ручательства: правило 5
                // самого прибора AudioKind, до этой правки не исполнявшееся.
                // Прибор слуха меряет бокс-сетку (черты замерены на ней),
                // слова идут с FIR-выхода декодера — свой вход для каждого дела.
                val metered = AudioKind.meter(d.meter, AudioKind.SAMPLE_RATE)
                val sure = metered.kind == AudioKind.Kind.SPEECH
                val words = if (sure || metered.kind == AudioKind.Kind.UNCLEAR) {
                    asr?.let { " · " + words(it, d.words) + if (sure) "" else " (без ручательства)" }
                } else null
                "слух: " + verdict(metered) + (words ?: "")
            }
        }
        return "[Голосовое: ${sec.roundToInt()} с" + (heard?.let { " · $it" } ?: "") + "]"
    }

    /**
     * Часть строки про слова: «слова: «…»» или названная причина молчания
     * движка. Зовётся только при уже решённом виде «речь» — границы см.
     * KDoc объекта. Слова не режутся: лента должна нести весь текст.
     */
    private fun words(asr: Engines.AsrEngine, pcm: DoubleArray): String {
        val r = asr.transcribe(pcm)
        val measured = Engines.wordsMeasured(r, pcm.size / AudioKind.SAMPLE_RATE.toDouble())
        return if (r.text != null) {
            val flat = r.text.replace(Regex("\\s+"), " ").trim()
            "слова: «$flat»$measured"
        } else {
            "слова: не прочитаны — ${r.reason ?: "промолчал"}$measured"
        }
    }

    /**
     * Вердикт слуха для лент: вид и решившее число с чертой, без префикса
     * «слух:» — его добавляет потребитель (лента вложений [voiceLine],
     * запись с экрана [MicLine]). Подробности — AudioKind.line у «Подробно».
     * Черты — из констант прибора: строка не может врать числом.
     */
    fun verdict(r: AudioKind.Result): String = when (r.kind) {
        AudioKind.Kind.SPEECH ->
            "речь — провалы ${pct(r.dipShare)} при черте ${pct(AudioKind.PAUSE_MIN)}"
        AudioKind.Kind.MUSIC ->
            "музыка — тональность ${pct(r.topShare)} при черте ${pct(AudioKind.MUSIC_TOP)}"
        AudioKind.Kind.SILENCE ->
            "тишина — громкие ${pct(r.loudShare)} при черте ${pct(AudioKind.SILENCE_SHARE)}"
        AudioKind.Kind.UNCLEAR ->
            "сплошной звук без пауз — провалы ${pct(r.dipShare)} при черте ${pct(AudioKind.PAUSE_MIN)}"
        AudioKind.Kind.NOT_ENOUGH -> "короче секунды, не сужу"
    }

    private fun pct(x: Double) = "%.0f%%".format(x * 100)

    /** Строка о музыкальном вложении: теги, если читаются, и текст песни по шву LRCLIB. */
    fun audioLine(bytes: ByteArray, http: Lyrics.Http? = null): String {
        val tags = Tags.of(bytes) ?: return "[Аудио: формат не опознан]"
        val name = tags.displayName ?: return "[Аудио: ${codec(tags.codec)} без тегов]"
        return "[Аудио: $name" + (lyricsPart(tags, http)?.let { " · $it" } ?: "") + "]"
    }

    /**
     * Часть строки о тексте песни: спрос LRCLIB по «исполнитель —
     * название» из тегов. Не спрашивается вовсе, если кого-то из двух нет
     * или шов не подан: поиск по обрывку прибор не умеет (KDoc Lyrics).
     */
    private fun lyricsPart(tags: Tags.TrackTags, http: Lyrics.Http?): String? {
        val artist = tags.artist?.trim().takeIf { !it.isNullOrEmpty() } ?: return null
        val title = tags.title?.trim().takeIf { !it.isNullOrEmpty() } ?: return null
        return Lyrics.line(Lyrics.ask(artist, title, http ?: return null))
    }

    private fun codec(c: Tags.Codec): String = when (c) {
        Tags.Codec.MP3_ID3 -> "mp3"
        Tags.Codec.OPUS -> "opus"
        Tags.Codec.VORBIS -> "ogg"
        Tags.Codec.UNKNOWN -> "файл"
    }
}
