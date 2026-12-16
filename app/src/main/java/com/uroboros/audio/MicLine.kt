package com.uroboros.audio

/**
 * Строка ленты приложения о записи с экрана — «что я услышал в собственном
 * микрофоне» (кнопка-микрофон рядом с «+», docs/audio.md п.8). Чистая
 * логика: PCM и стенное время на входе, строка на выходе.
 *
 * ЗАЧЕМ. Владельцу нужен слух в его же руках: записать стук, ветер, голос
 * с экрана — и увидеть вердикт прибора рядом с разговором, не уходя в
 * телеграм. Те же приборы и те же черты, что у входящих вложений
 * ([Heard.voiceLine]): живой замер 32/32 — одно решение о чертах на обе
 * ленты, иначе строки противоречили бы друг другу.
 *
 * КАК СЧИТАЕТСЯ. PCM 16 кГц моно ([AudioKind.SAMPLE_RATE], платформенный
 * [com.uroboros.audio.android.MicRecorder] пишет приборной сеткой сразу —
 * без декода и ресемпла) → [AudioKind.meter] → [Heard.verdict] — та же
 * форма вердикта, что у вложений. Если вид решён «речь» и потребитель
 * подал ASR — слова той же записью с ручательством; «неясно» (сплошной
 * звук без пауз — гул под речью) — тоже пускается, БЕЗ ручательства:
 * правило 5 прибора, та же правка, что у вложений (PR #254, замечание D),
 * иначе строки разошлись бы. Движок — [Engines.AsrEngine], у прибора —
 * whisper_lib из папки моделей: экран владельца — единственное место,
 * где слова можно проверить без телеграма и собеседника. Длительность —
 * стенные миллисекунды записи, не отсчёты: экран показывает, сколько
 * писали, и короче секунды прибор не судит ([AudioKind.MIN_FRAMES]).
 *
 * ЧЕГО В СТРОКЕ НЕТ — СОЗНАТЕЛЬНО. MicLine только мерит и показывает
 * запись: сама строка не становится репликой, не идёт в память и не
 * сохраняет PCM. Превращение слов в реплику решает [MicTurn]: только
 * «речь», непустые слова и наушники; «неясно» остаётся показанием прибора.
 * Запись не сохраняется в файл: файл — отдельное решение владельца.
 * Слова запрашиваются только для «речь» и «неясно», как у вложений:
 * на музыке и тишине whisper может сочинить слова.
 *
 * ГДЕ СВЕРЕНО: MicLineTest — canned-PCM на все ветки прибора (речь,
 * музыка, тишина, сплошной шум, короче секунды), строки утверждены
 * замером, не наугад; слова — движок-подмена (слова при «речь», музыка
 * без слов, причина молчания движка); живой прогон — кнопкой на
 * устройстве владельца.
 */
object MicLine {

    /** Одно измерение: строка экрана и готовые данные для решения о реплике. */
    data class Read(
        val line: String,
        val metered: AudioKind.Result,
        val words: Engines.AsrText?,
    )

    /** Десятичная секунда для коротких экранов: замер стучит долями. */
    private fun sec(millis: Long): String = "%.1f с".format(millis / 1000.0)

    /**
     * Строка ленты о записи с экрана: вердикт прибора, слова при «речь»
     * (если подан ASR), стенная длительность — и настройка записи, если
     * она не по умолчанию: живой замер источника/эффектов (PR #254, F3)
     * читается с той же строки.
     */
    fun read(
        pcm: DoubleArray,
        millis: Long,
        asr: Engines.AsrEngine? = null,
        tuning: MicTuning? = null,
    ): Read {
        val metered = AudioKind.meter(pcm, AudioKind.SAMPLE_RATE)
        val words = if (metered.kind == AudioKind.Kind.SPEECH ||
            metered.kind == AudioKind.Kind.UNCLEAR
        ) asr?.transcribe(pcm) else null
        val wordLine = words?.let {
            " · " + wordsLine(it, pcm) +
                if (metered.kind == AudioKind.Kind.UNCLEAR) " (без ручательства)" else ""
        }
        val setting = tuning?.takeIf { it.nonDefault }?.let { " · ${it.lineName}" } ?: ""
        return Read(
            "Слух с экрана: " + Heard.verdict(metered) + (wordLine ?: "") + setting + " · ${sec(millis)}",
            metered,
            words,
        )
    }

    /** Обратная совместимость для потребителей, которым нужна только строка. */
    fun line(
        pcm: DoubleArray,
        millis: Long,
        asr: Engines.AsrEngine? = null,
        tuning: MicTuning? = null,
    ): String = read(pcm, millis, asr, tuning).line

    /** Часть строки про слова — та же форма, что у вложений ([Heard]):
     * отказ — речь о движке, не о собеседнике (Heard.words, живое
     * наблюдение 2026-12-15 — причину молчания брали за слова), и движок
     * назван по имени (whisper) — та же правка, что у вложений
     * (2026-12-16, SLOVA_MODEL_NAMED): «декод» в отказе слов нет. */
    private fun wordsLine(r: Engines.AsrText, pcm: DoubleArray): String {
        val measured = Engines.wordsMeasured(r, pcm.size / AudioKind.SAMPLE_RATE.toDouble())
        return if (r.text != null) {
            val flat = r.text.replace(Regex("\\s+"), " ").trim()
            "слова: «$flat»$measured"
        } else {
            "слова не прочитаны — движок слов (whisper) молчит: ${r.reason ?: "промолчал"}$measured"
        }
    }
}
