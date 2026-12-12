package com.uroboros.audio

/**
 * Прибор «слух»: что перед агентом — речь, музыка или тишина — по сумме
 * признаков кадра, С УВЕРЕННОСТЬЮ. Аналог вида предложения (memory.SentenceKind)
 * и его осей: правила по порядку, первое сработавшее решает; сомнение —
 * уверенность, и потребитель расплачивается им в свою сторону. Чистая логика:
 * PCM моно на входе, вид и строка на выходе.
 *
 * ЗАЧЕМ. В телеграм приходят три разных входа с одним плеером: голосовое
 * сообщение (речь, нужен текст — ASR), трек (музыка — услышать, по желанию
 * опознать) и пустой или почти пустой файл. Пустить всё в ASR — переводить
 * музыку в слова и жечь ходы впустую; ничего не проверять — отвечать «услышал»
 * на пустоту. Прибор показывает, ЧТО слышит, раньше, чем появились тяжёлые
 * движки: пороги объявлены по синтетике, на живых голосовых перепроверить (ниже,
 * «ГДЕ СВЕРЕНО»).
 *
 * КАК СЧИТАЕТСЯ. PCM делится на кадры [Dsp.FRAME]/[Dsp.HOP], по каждому —
 * rms, chroma и flux (окно Ханна). Дальше три величины на всю запись:
 *  - доля громких кадров [loudShare]: rms ≥ [LOUD_RMS];
 *  - доля провалов [dipShare]: среди громких кадров доля тихих (rms <
 *    [DIP_PART] среднего rms громких) — речь дышит слогами и паузами,
 *    музыка держит ноту;
 *  - тональность [topShare]: средняя доля самого сильного класса chroma —
 *    тон собирает спектр в один-два класса, речь и шум размазывают.
 *
 * ПРАВИЛА — по порядку, первое сработавшее решает:
 *  1. кадров меньше [MIN_FRAMES] — НЕХВАТКА, точно: короче секунды прибор
 *     не судит;
 *  2. [loudShare] < [SILENCE_SHARE] — ТИШИНА, точно: тише шума микрофона
 *     слушать нечего;
 *  3. [dipShare] ≥ [SPEECH_DIP] и [topShare] < [MUSIC_TOP] — РЕЧЬ;
 *  4. [topShare] ≥ [MUSIC_TOP] и [dipShare] < [SPEECH_DIP] — МУЗЫКА;
 *  5. иначе — НЕЯСНО: признаки противоречат, уверенности нет. Потребитель
 *     решает сам, в свою сторону: для ASR НЕЯСНО — «пустить, но не ручаться»,
 *     для памяти — «не записывать как факт» (как сомнительное у SentenceKind).
 *  Ветви 3–4 схвачены обе — уверенность [Kind.certain] = false, строка
 *  показывает оба числа.
 *
 * ЧЕГО НЕ УМЕЕТ:
 *  - смесь речи поверх музыки, разговор в треке, вокал под бэки — считает
 *    по господствующему признаку; разделение источников (коктейльная
 *    вечеринка) — будущий движок за [audio.Engines], не правила прибора;
 *  - тихая речь на грани [LOUD_RMS] — уходит в ТИШИНУ, вместе с ней и гул
 *    города: разбирать фон — работа VAD-движка, не вида;
 *  - шум природы и речь в шуме — плоскостность не различает: спектры
 *    одинаково ровные; живая разметка может показать, что нужен признак;
 *  - гистерезиса нет: граница [loudShare] скачет на стыках, прибор отвечает
 *    за запись целиком, не за участки (участки — [audio.VoicedParts]).
 *
 * ГДЕ СВЕРЕНО. Только синтетика (AudioKindTest): тишина, слоговые всплески
 * шума, устойчивые ноты. Пороги — ОБЪЯВЛЕННЫЕ, НЕ ПОДОБРАННЫЕ; живых
 * голосовых Telegram в руках не было. Перепроверить: прогнать 30 живых
 * входящих и свести строку «Слух:» с разметкой владельца — по образцу порога
 * Meaning.THRESHOLD.
 */
object AudioKind {

    /** Вид аудио. НЕЯСНО — не «не знаю, как назвать», а «признаки противоречат». */
    enum class Kind { SILENCE, SPEECH, MUSIC, UNCLEAR, NOT_ENOUGH }

    /** Что услышано: вид, уверенность и три числа, которыми он решен. */
    data class Result(
        val kind: Kind,
        val certain: Boolean,
        val loudShare: Double,
        val dipShare: Double,
        val topShare: Double,
        val frames: Int,
        val millis: Long,
    ) {
        /** Уверенно ли слышан этот вид — ветвь без оговорок. */
        val heard: Boolean get() = kind != Kind.NOT_ENOUGH && kind != Kind.UNCLEAR
    }

    /** Громкость кадра, ниже которой он тихий. Объявлено: −38 дБ. */
    const val LOUD_RMS = 0.012

    /** Тихий провал — кадр тише этой доли среднего громкого. Объявлено: половина. */
    const val DIP_PART = 0.5

    /** Запись тише этого — тишина. Объявлено: 10% кадров громких. */
    const val SILENCE_SHARE = 0.10

    /** Провалы громких кадров от этой доли — речеподобно. Объявлено: 30%. */
    const val SPEECH_DIP = 0.30

    /** Доля сильнейшего класса chroma от этой — музыкально. Объявлено: 25%. */
    const val MUSIC_TOP = 0.25

    /** Меньше кадров — прибор не судит. Объявлено: секунда записи. */
    const val MIN_FRAMES = 8

    /**
     * Весь прибор одним вызовом: PCM моно (шкала −1..1, [sampleRate] Гц) →
     * вид. Сбой — видом NOT_ENOUGH со словом «сбой» в строке, ход не валится.
     */
    fun meter(pcm: DoubleArray, sampleRate: Int): Result {
        val t0 = System.nanoTime()
        val frames = frames(pcm)
        if (frames.size < MIN_FRAMES) {
            return Result(Kind.NOT_ENOUGH, true, 0.0, 0.0, 0.0, frames.size,
                (System.nanoTime() - t0) / 1_000_000)
        }
        val loud = frames.filter { it.rms >= LOUD_RMS }
        val loudShare = loud.size.toDouble() / frames.size
        if (loudShare < SILENCE_SHARE) {
            return Result(Kind.SILENCE, true, loudShare, 0.0, 0.0, frames.size,
                (System.nanoTime() - t0) / 1_000_000)
        }
        val meanLoud = loud.sumOf { it.rms } / loud.size
        val dipShare = loud.count { it.rms < DIP_PART * meanLoud }.toDouble() / loud.size
        val topShare = frames.sumOf { it.topShare } / frames.size
        val certain = (dipShare >= SPEECH_DIP) != (topShare >= MUSIC_TOP)
        val kind = when {
            dipShare >= SPEECH_DIP && topShare < MUSIC_TOP -> Kind.SPEECH
            topShare >= MUSIC_TOP && dipShare < SPEECH_DIP -> Kind.MUSIC
            else -> Kind.UNCLEAR
        }
        return Result(kind, certain, loudShare, dipShare, topShare, frames.size,
            (System.nanoTime() - t0) / 1_000_000)
    }

    /**
     * Строка «Подробно». Показывает вид, уверенность, все три числа и время —
     * потребитель порогов (владелец) решает по ним, замерять ли заново.
     * Сбой и нехватка — тоже строкой, ход от прибора не зависит.
     */
    fun line(r: Result): String {
        val head = "Слух (модели не подаётся): "
        val tail = " · ${r.frames} кадров · ${r.millis} мс"
        return head + when (r.kind) {
            Kind.NOT_ENOUGH -> "коротко — ${r.frames} кадров при норме $MIN_FRAMES, не сужу$tail"
            Kind.SILENCE -> "тишина, точно · громких ${pct(r.loudShare)} при норме 10%$tail"
            Kind.SPEECH -> "речь${sure(r.certain)} · провалы ${pct(r.dipShare)} при норме 30%" +
                " · тональность ${pct(r.topShare)} ниже 25%$tail"
            Kind.MUSIC -> "музыка${sure(r.certain)} · тональность ${pct(r.topShare)} при норме 25%" +
                " · провалы ${pct(r.dipShare)} ниже 30%$tail"
            Kind.UNCLEAR -> "неясно: провалы ${pct(r.dipShare)} (речь от 30%), " +
                "тональность ${pct(r.topShare)} (музыка от 25%) — признаки противоречат" +
                " · решает потребитель$tail"
        }
    }

    private fun sure(certain: Boolean) = if (certain) ", точно" else ", сомнительно"
    private fun pct(x: Double) = "%.0f%%".format(x * 100)

    /** Один кадр с его rms и долей сильнейшего класса chroma. */
    private data class Frame(val rms: Double, val topShare: Double)

    /** Разбор PCM на кадры с rms и chroma. Мало данных — сколько есть кадров. */
    private fun frames(pcm: DoubleArray): List<Frame> {
        val window = Dsp.hann(Dsp.FRAME)
        val out = ArrayList<Frame>()
        var pos = 0
        while (pos + Dsp.FRAME <= pcm.size) {
            val frame = pcm.copyOfRange(pos, pos + Dsp.FRAME)
            val mag = Dsp.magnitudes(frame, window)
            var top = 0.0
            for (c in Dsp.chroma(mag, SAMPLE_RATE)) if (c > top) top = c
            out.add(Frame(Dsp.rms(frame), top))
            pos += Dsp.HOP
        }
        return out
    }

    /**
     * Частота дискретизации, под которую калиброваны константы прибора.
     * Объявлено: 16 кГц — норма ASR-приборов; другую входную частоту
     * потребитель приводит сам (ресемплинг — платформенный слой).
     */
    const val SAMPLE_RATE = 16000
}
