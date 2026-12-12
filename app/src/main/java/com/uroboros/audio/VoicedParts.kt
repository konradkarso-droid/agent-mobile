package com.uroboros.audio

/**
 * Речевые участки записи — энергетический VAD с гистерезисом. Чистая логика:
 * PCM моно на входе, отрезки в секундах на выходе.
 *
 * ЗАЧЕМ. Голосовое Telegram молчит больше половины: вдохи, паузы между
 * фразами, «ммм». Гнать тишину в ASR — жечь время движка и собирать из неё
 * фантомные слова (Whisper на тишине нередко «слышит» «Спасибо за просмотр»).
 * Прибор отмечает, где звук вероятно живой, и ASR идёт только туда; он же
 * отличает «в записи нет речи» от «ASR промолчал» — причина молчания раньше
 * механизма (BIBLE).
 *
 * КАК СЧИТАЕТСЯ. Кадры [Dsp.FRAME]/[Dsp.HOP], rms кадра против двух планок:
 * участок ОТКРЫВАЕТСЯ, когда rms ≥ [OPEN], и держится, пока rms ≥ [CLOSE] —
 * гистерезис, чтобы слог не дробился на десять отрезков; после падения ниже
 * [CLOSE] участок закрывается не сразу — [HANG] кадров выдержки, иначе пауза
 * между словами режет фразу посередине. Отрезок короче [MIN_SEG] отбрасывается:
 * щелчок и «п» в микрофон не речь. Это энергетический уровень — слабейший из
 * VAD; Silero (нейросетевой, ~2 МБ) придёт движком [audio.Engines.VadEngine],
 * правила и планки здесь останутся запасным прибором.
 *
 * ЧЕГО НЕ УМЕЕТ:
 *  - речь на фоне музыки или громкого города не отделяет: планки про громче
 *    или тише, а не про чей это звук (вид звука — audio.AudioKind);
 *  - шёпот ниже [OPEN] не открывается — уходит в тишину;
 *  - границы отрезка грубые: точность — кадр [Dsp.HOP], 64 мс; ASR лучше
 *    брать с запасом [PAD] секунд по краям, чем резать по метке.
 *
 * Где сверено: VoicedPartsTest — всплески шума с паузами против тишины.
 * Планки — ОБЪЯВЛЕННЫЕ, НЕ ПОДОБРАННЫЕ; на живых голосовых перепроверить
 * срезом границ с разметкой (см. AudioKind, «ГДЕ СВЕРЕНО»).
 */
object VoicedParts {

    /** Отрезок живого звука, секунды от начала записи. */
    data class Segment(val startSec: Double, val endSec: Double)

    /** Планка открытия участка. Объявлено: −30 дБ. */
    const val OPEN = 0.031

    /** Планка удержания, ниже — счёт выдержки. Объявлено: −36 дБ. */
    const val CLOSE = 0.016

    /** Выдержка после падения, кадров. Объявлено: пауза внутри фразы — до 300 мс. */
    const val HANG = 5

    /** Короче — не отрезок. Объявлено: 0.2 с. */
    const val MIN_SEG = 0.2

    /** Запас по краям отрезка при отдаче ASR, секунды. Объявлено: 0.25. */
    const val PAD = 0.25

    /**
     * Живые отрезки записи, секунды. Кадры считаются с шагом [Dsp.HOP] с
     * [Dsp.FRAME]-окном; время кадра — его начало.
     */
    fun segments(pcm: DoubleArray, sampleRate: Int): List<Segment> {
        val out = ArrayList<Segment>()
        val window = Dsp.hann(Dsp.FRAME)
        val hopSec = Dsp.HOP.toDouble() / sampleRate
        var pos = 0
        var open = -1.0
        var hang = 0
        while (pos + Dsp.FRAME <= pcm.size) {
            val frame = pcm.copyOfRange(pos, pos + Dsp.FRAME)
            val rms = Dsp.rms(frame)
            val t = pos / sampleRate.toDouble()
            if (open < 0) {
                if (rms >= OPEN) open = t
            } else if (rms >= CLOSE) {
                hang = 0
            } else if (++hang >= HANG) {
                close(out, open, t - hopSec * (HANG - 1))
                open = -1.0; hang = 0
            }
            pos += Dsp.HOP
        }
        if (open >= 0) close(out, open, (pcm.size - Dsp.FRAME / 2) / sampleRate.toDouble())
        return out
    }

    private fun close(out: MutableList<Segment>, start: Double, end: Double) {
        if (end - start >= MIN_SEG) out.add(Segment(start, end))
    }

    /**
     * Отрезок с запасом [PAD] в обе стороны, не дальше краёв записи — ASR
     * лучше дать чуть тишины, чем отрезать согласную.
     */
    fun padded(seg: Segment, totalSec: Double): Segment =
        Segment((seg.startSec - PAD).coerceAtLeast(0.0), (seg.endSec + PAD).coerceAtMost(totalSec))

    /** Строка «Подробно»: участки для ASR и доля живого звука. */
    fun line(segments: List<Segment>, totalSec: Double, millis: Long): String {
        val live = segments.sumOf { it.endSec - it.startSec }
        val head = "Участки речи: "
        val tail = " · живого ${"%.1f".format(live)} с из ${"%.1f".format(totalSec)} · ${millis} мс"
        if (segments.isEmpty()) return head + "тишина или короткие щелчки$tail"
        val list = segments.joinToString(", ", limit = 6) { "%.1f–%.1f".format(it.startSec, it.endSec) }
        return head + "${segments.size} участк(ов): $list$tail"
    }
}
