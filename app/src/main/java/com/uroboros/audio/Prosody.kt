package com.uroboros.audio

/**
 * Оси просодии — «как сказано», без слов: тон, размах тона, темп, паузы,
 * громкость, наклон спектра. Сырьё прибора «настроение» (audio.MoodMeter),
 * как векторы — сырьё прибора «смысл» (nav.Meaning). Чистая логика: PCM моно
 * на входе, числа на выходе.
 *
 * ЗАЧЕМ. Живая речь несёт состояние говорящего поверх слов: раздражение
 * поднимает тон и темп, усталость опускает и растягивает, пауз с болью
 * больше. Корреляты известны паралингвистике давно (стандартный набор —
 * eGeMAPS, 88 признаков), и их можно мерить без единого веса. Ошибочно
 * другое: решать оси против «общечеловеческой нормы» — быстрый говор у одних
 * норма, у других подъём. Поэтому здесь только ИЗМЕРЕНИЕ осей; против чего
 * их судить — решает личная база (MoodMeter.Baseline), как у прибора «смысл»
 * первая главная снимается со своих же записей.
 *
 * КАК СЧИТАЕТСЯ. Кадры [Dsp.FRAME]/[Dsp.HOP] (128/64 мс при 16 кГц):
 *  - тон [f0OfFrame]: нормированная автокорреляция кадра, лаг в полосе
 *    [MIN_F0]..[MAX_F0]; сила ниже [VOICE_STRENGTH] — кадр не голос
 *    (шум, тишина, глухие). По реплике — усечённое среднее (по 10% хвостов)
 *    и размах p10..p90 в полутонах;
 *  - темп: слог = подъём сглаженной огибающей громкости над половиной
 *    90-го перцентиля; темп — слоги за секунду ЖИВОГО звука (участки из
 *    audio.VoicedParts), не за секунду записи;
 *  - паузы: доля записи вне живых участков ([VoicedParts]);
 *  - громкость: среднее rms кадров;
 *  - наклон спектра, дБ/октаву: прямая по 20·lg|X(k)| против log2 частоты,
 *    осреднённый спектр реплики. «Темнее» (наклон отрицательнее) — гулкий
 *    низ, «ярче» — металлический верх; это ПРОКСИ тембра, не тембр.
 *
 * ЧЕГО НЕ УМЕЕТ:
 *  - тембр как таковой не считаю: форманты (резонансы рта-глотки) требуют
 *    LPC-разбора — добавить, когда живая надобность покажет; сейчас тембр —
 *    наклон спектра и всё;
 *  - джиттер/шиммер (дрожь и скачки периода) не измеряю: они про качество
 *    голоса на длинных гласных, в телеграмных репликах их надёжно не снять;
 *  - шёпот и скрип не отличает: у них периодичность слабая, кадры уходят
 *    в «не голос» — тон занижается, а не помечается;
 *  - эмоций не называет и не должна: слово — работа прибора «настроение»
 *    против личной базы, здесь только оси.
 *
 * Где сверено: ProsodyTest — пилообразный тон 120 Гц найден, шум без тона,
 * слоги посчитаны по огибающей, тёмный шум наклонистее белого, паузы
 * посчитаны. Живой речи в руках не было — см. MoodMeter, «ГДЕ СВЕРЕНО».
 */
object Prosody {

    /** Нижняя граница тона голоса, Гц. Объявлено: 75 — низ речи. */
    const val MIN_F0 = 75.0

    /** Верхняя граница тона голоса, Гц. Объявлено: 400 — верх фальцета. */
    const val MAX_F0 = 400.0

    /** Сила периодичности кадра, ниже которой кадр не голос. Объявлено: половина. */
    const val VOICE_STRENGTH = 0.5

    /** Планка энергии кадра для поиска тона. Объявлено: почти тишина. */
    const val VOICE_MIN_RMS = 0.0008

    /** Оси одной реплики. null — оси нет: голоса или данных не нашлось. */
    data class Axes(
        /** Усечённое среднее тона голосовых кадров, Гц. */
        val f0Hz: Double?,
        /** Размах тона p10..p90 в полутонах. */
        val f0SpanSemis: Double?,
        /** Слоги за секунду живого звука. */
        val rateSylPerSec: Double?,
        /** Доля записи вне живых участков. */
        val pauseShare: Double?,
        /** Средняя громкость кадров, шкала −1..1. */
        val rmsMean: Double,
        /** Наклон спектра, дБ/октаву. */
        val tiltDbPerOct: Double?,
        /** Голосовых кадров. */
        val voicedFrames: Int,
        /** Всего кадров. */
        val frames: Int,
    )

    /** Оси реплики целиком. */
    fun of(pcm: DoubleArray, sampleRate: Int): Axes {
        val window = Dsp.hann(Dsp.FRAME)
        val f0s = ArrayList<Double>()
        val env = ArrayList<Double>()
        val spectra = ArrayList<DoubleArray>()
        var rmsSum = 0.0
        var pos = 0
        while (pos + Dsp.FRAME <= pcm.size) {
            val frame = pcm.copyOfRange(pos, pos + Dsp.FRAME)
            val rms = Dsp.rms(frame)
            env.add(rms)
            rmsSum += rms
            f0OfFrame(frame, sampleRate)?.let { f0s.add(it) }
            spectra.add(Dsp.magnitudes(frame, window))
            pos += Dsp.HOP
        }
        val frames = env.size
        val f0Hz = trimmedMean(f0s)
        val f0Span = spanSemis(f0s)
        val totalSec = pcm.size / sampleRate.toDouble()
        val liveSec = VoicedParts.segments(pcm, sampleRate).sumOf { it.endSec - it.startSec }
        val rate = syllableRate(env, liveSec)
        val pause = if (totalSec > 0) 1.0 - liveSec / totalSec else null
        return Axes(
            f0Hz = f0Hz,
            f0SpanSemis = f0Span,
            rateSylPerSec = rate,
            pauseShare = pause,
            rmsMean = if (frames == 0) 0.0 else rmsSum / frames,
            tiltDbPerOct = tilt(spectra, sampleRate),
            voicedFrames = f0s.size,
            frames = frames,
        )
    }

    /**
     * Тон одного кадра: нормированная автокорреляция, лучший лаг в полосе
     * речи. null — кадр тих или не периодичен (шум, глухой звук).
     */
    fun f0OfFrame(frame: DoubleArray, sampleRate: Int): Double? {
        if (Dsp.rms(frame) < VOICE_MIN_RMS) return null
        val n = frame.size
        var mean = 0.0
        for (v in frame) mean += v
        mean /= n
        var energy = 0.0
        for (v in frame) { val d = v - mean; energy += d * d }
        if (energy <= 0.0) return null
        val minLag = (sampleRate / MAX_F0).toInt()
        val maxLag = (sampleRate / MIN_F0).toInt().coerceAtMost(n - 1)
        var best = 0.0
        var bestLag = -1
        for (lag in minLag..maxLag) {
            var s = 0.0
            for (i in 0 until n - lag) s += (frame[i] - mean) * (frame[i + lag] - mean)
            val r = s / energy
            if (r > best) { best = r; bestLag = lag }
        }
        if (best < VOICE_STRENGTH || bestLag <= 0) return null
        return sampleRate.toDouble() / bestLag
    }

    /**
     * Слоги: подъёмы огибающей громкости над половиной 90-го перцентиля.
     * Сглаживание — окно из трёх кадров, чтобы слог не считался дважды.
     */
    private fun syllableRate(env: List<Double>, liveSec: Double): Double? {
        if (env.size < 3 || liveSec < 0.1) return null
        val smooth = DoubleArray(env.size) { i ->
            var s = 0.0
            var c = 0
            for (j in i - 1..i + 1) if (j in env.indices) { s += env[j]; c++ }
            s / c
        }
        val thr = percentile(smooth, 0.90) * 0.5
        if (thr <= 0.0) return null
        var count = 0
        for (i in 1 until smooth.size) {
            if (smooth[i - 1] <= thr && smooth[i] > thr) count++
        }
        return count / liveSec
    }

    /** Наклон среднего спектра, дБ/октаву: прямая по бинам 100 Гц..Найквист. */
    private fun tilt(spectra: List<DoubleArray>, sampleRate: Int): Double? {
        if (spectra.isEmpty()) return null
        val half = spectra[0].size
        val avg = DoubleArray(half)
        for (s in spectra) for (k in 0 until half) avg[k] = avg[k] + s[k]
        for (k in 0 until half) avg[k] = avg[k] / spectra.size
        val kMin = (100 * 2 * half / sampleRate).toInt().coerceAtLeast(1)
        var n = 0
        var sx = 0.0; var sy = 0.0; var sxx = 0.0; var sxy = 0.0
        for (k in kMin until half) {
            val x = kotlin.math.log2(k * sampleRate / (2.0 * half))
            val y = 20.0 * kotlin.math.log10(avg[k] + 1e-12)
            n++; sx += x; sy += y; sxx += x * x; sxy += x * y
        }
        if (n < 2) return null
        val den = n * sxx - sx * sx
        return if (den == 0.0) null else (n * sxy - sx * sy) / den
    }

    /** Усечённое среднее: по 10% хвостов с обеих сторон. Мало — null. */
    private fun trimmedMean(values: List<Double>): Double? {
        if (values.size < 3) return null
        val sorted = values.sorted()
        val drop = sorted.size / 10
        val mid = sorted.subList(drop, sorted.size - drop)
        return mid.average()
    }

    /** Размах p10..p90 в полутонах. Мало или нулевые — null. */
    private fun spanSemis(values: List<Double>): Double? {
        if (values.size < 5) return null
        val sorted = values.sorted()
        val lo = percentile(sorted, 0.10)
        val hi = percentile(sorted, 0.90)
        if (lo <= 0.0 || hi <= lo) return null
        return 12.0 * kotlin.math.log2(hi / lo)
    }

    /** Перцентиль ближайшим бином. */
    private fun percentile(sorted: List<Double>, p: Double): Double {
        if (sorted.isEmpty()) return 0.0
        val idx = (p * (sorted.size - 1)).toInt().coerceIn(0, sorted.size - 1)
        return sorted[idx]
    }

    private fun percentile(values: DoubleArray, p: Double): Double =
        percentile(values.sortedArray().toList(), p)
}
