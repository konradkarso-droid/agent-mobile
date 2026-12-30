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
 * Решение о допуске к словам общее с голосовым, см. [VoiceInput].
 * Длительность берётся с часов записи, исходный замер — с PCM 16 кГц.
 */
object MicLine {

    /** Одно измерение: строка экрана и готовые данные для решения о реплике. */
    data class Read(
        val line: String,
        val metered: AudioKind.Result,
        val words: Engines.AsrText?,
        val opinion: VoiceInput.Opinion? = null,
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
        val reading = VoiceInput.read(metered.kind, pcm, asr)
        val words = reading.words
        val wordLine = words?.let {
            " · " + wordsLine(it, pcm) +
                if (metered.kind == AudioKind.Kind.UNCLEAR) " (без ручательства)" else ""
        }
        val setting = tuning?.takeIf { it.nonDefault }?.let { " · ${it.lineName}" } ?: ""
        return Read(
            "Слух с экрана: " + Heard.verdict(metered) + reading.note + (wordLine ?: "") + setting + " · ${sec(millis)}",
            metered,
            words,
            reading.opinion,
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
            Engines.refusal(r) + measured
        }
    }
}
