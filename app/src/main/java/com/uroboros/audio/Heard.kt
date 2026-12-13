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
 * черты вшиты в прибор, строка читает их из констант. Музыка: теги
 * читает [Tags] (ID3v2.3/2.4, TPE1/TIT2), строка несёт
 * «Исполнитель — Название».
 *
 * ДЕКОДЕР — ПЛАТФОРМЕННЫЙ ШОВ: контейнер и вердикт здесь, байты Opus в
 * PCM отдаёт платформа (Android — MediaCodec, настольный стенд —
 * Concentus), контракт — [OpusDecoder]: 16 кГц моно в −1..1 или честный
 * отказ. Декодер не подан или отказался — строка НЕ врёт: длительность
 * остаётся, слух молчит с названной причиной. Это тот же шов, что путь
 * к файлу у документов: чистая логика не тянет платформу.
 *
 * ЧЕГО В СТРОКЕ НЕТ — СОЗНАТЕЛЬНО. Слов записи нет: ASR ещё не подключён
 * (Engines.AsrEngine, whisper_lib). Строка говорит только то, что сверено.
 *
 * ЧЕГО НЕ УМЕЕТ: длительность mp3 не мерит (декодера mp3 нет, Tags читает
 * только начало файла); Opus-файл с чужой сеткой не пересэмплирует
 * контейнерной мерой — длительности это не мешает; битый контейнер —
 * честный отказ в строке, не пустота: лента знает, что голосовое пришло.
 *
 * ГДЕ СВЕРЕНО: HeardTest — синтетический Ogg собирает сам прибор
 * (Ogg.writeOpus, круг RoundTrip), вердикты — canned-PCM на все ветки
 * прибора и отказ декодера; mp3 — байты ID3 по RFC; живые файлы — стенд
 * замера (32 записи владельца: строка сходится с метками 32/32,
 * docs/checklist/ZAMER_SLUHA_2026-12-13.md).
 */
object Heard {

    /**
     * Декодер Opus-пакетов в PCM — платформенный шов (Android MediaCodec,
     * настольный Concentus). На входе уже разобранный контейнер: заголовок
     * и звуковые пакеты; на выходе PCM 16 кГц моно в −1..1 — сетка приборов
     * [AudioKind.SAMPLE_RATE] — или причина отказа. Отказ — не пустота.
     */
    fun interface OpusDecoder {
        fun decode(stream: Ogg.Stream, head: Ogg.OpusHead): Decode
    }

    /** Ответ декодера: слышимые отсчёты или названная причина молчания. */
    sealed interface Decode {
        data class Pcm(val samples: DoubleArray) : Decode
        data class Refused(val why: String) : Decode
    }

    /** Строка о голосовом: длительность своей мерой; вердикт слуха — если декодер подан и справился. */
    fun voiceLine(bytes: ByteArray, decoder: OpusDecoder? = null): String {
        val stream = Ogg.packets(bytes) ?: return "[Голосовое: контейнер не разобрался]"
        val head = Ogg.opusHead(stream.packets.firstOrNull()?.data ?: ByteArray(0))
            ?: return "[Голосовое: заголовок Opus не найден]"
        val sec = Ogg.durationSec(stream, head) ?: return "[Голосовое: длительность не сошлась]"
        val heard = when (val d = decoder?.decode(stream, head)) {
            null -> null
            is Decode.Refused -> "слух: не услышано — ${d.why}"
            is Decode.Pcm -> "слух: " + verdict(AudioKind.meter(d.samples, AudioKind.SAMPLE_RATE))
        }
        return "[Голосовое: ${sec.roundToInt()} с" + (heard?.let { " · $it" } ?: "") + "]"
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

    /** Строка о музыкальном вложении: теги, если читаются. */
    fun audioLine(bytes: ByteArray): String {
        val tags = Tags.of(bytes) ?: return "[Аудио: формат не опознан]"
        val name = tags.displayName ?: return "[Аудио: ${codec(tags.codec)} без тегов]"
        return "[Аудио: $name]"
    }

    private fun codec(c: Tags.Codec): String = when (c) {
        Tags.Codec.MP3_ID3 -> "mp3"
        Tags.Codec.OPUS -> "opus"
        Tags.Codec.VORBIS -> "ogg"
        Tags.Codec.UNKNOWN -> "файл"
    }
}
