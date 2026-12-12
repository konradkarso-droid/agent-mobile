package com.uroboros.audio

/**
 * Отпечаток записи — «это та же запись?», без сети и без чужих баз. Ярус 2
 * опознавания (audio.Tracks): своя коллекция против пришедшего файла. Чистая
 * логика: PCM на входе, строка на выходе; хранение отпечатков — дело
 * приложения (Room, миграции), здесь только счёт.
 *
 * ЗАЧЕМ СВОЙ, А НЕ CHROMAPRINT. Chromaprint хорош, но его сила — в чужой
 * базе AcoustID, а она по весам и сети нам не подошла (см. docs/audio.md).
 * Для «того же файла» и «той же песни из моей коллекции» хватает короткого
 * своего: задачу решают классы высот и их порядок, а не тонкости алгоритма.
 * Это НЕ перенос Chromaprint: не известно, совпадёт ли отпечаток с чужим —
 * отпечатки несовместимы ни с чьими, кроме таких же, из этого объекта.
 *
 * КАК СЧИТАЕТСЯ. Кадры [Dsp.FRAME] с шагом [HOP] (128 мс при 16 кГц), по
 * каждому — chroma (audio.Dsp.chroma, 12 классов высот, норма на сумму 1).
 * Три соседних chroma усредняются — дрожание аргмакса на границах нот не
 * должно менять слово. Слово кадра: сильнейший класс (12 значений) и доля
 * его энергии четырьмя ступенями ([SHARE_STEPS]) — громкость в отпечаток не
 * входит, только форма спектра. Отпечаток — множество БИГРАММ соседних слов:
 * одно слово повторяется у многих треков, пара «какая нота и какая за ней» —
 * уже порядок. Совпадение — пересечение мультимножеств биграмм к меньшему из
 * двух: сколько порядка общего, столько и родства.
 *
 * ЧЕГО НЕ УМЕЕТ:
 *  - сдвиг начала не прощает: биграммы привязаны к кадрам, склейка с лишней
 *    секундой в начале роняет совпадение (у Chromaprint эта же беда лечится
 *    поиском сдвига — здесь не лечится, честно);
 *  - смена тональности, концертная версия, кавер — НЕ узнаёт, и не должен:
 *    это «та же запись», а не «та же песня»;
 *  - перекодирование в другой битрейт и лёгкий шум — прощает: форма chroma
 *    от этого не меняется (граница — объявленная [SAME], сверена на
 *    синтетике с шумом);
 *  - записи короче [MIN_WORDS] слов — не отпечатываются: короткий набор
 *    биграмм ложится на всё подряд.
 *
 * Где сверено: FingerprintTest — одна запись с шумом против той же без
 * шума (совпадение), другая последовательность нот (различение). Порог
 * [SAME] — ОБЪЯВЛЕННЫЙ, НЕ ПОДОБРАННЫЙ; перепроверить на живых треках
 * владельца по строке «Трек:» (см. Tracks).
 */
object Fingerprint {

    /** Шаг кадров отпечатка, отсчётов. Объявлено: 0.128 с при 16 кГц. */
    const val HOP = 2048

    /** Ступени доли сильнейшего класса: границы 0.20, 0.30, 0.45. */
    private val SHARE_STEPS = doubleArrayOf(0.20, 0.30, 0.45)

    /** Совпадение от этой доли — та же запись. Объявлено, сверено на синтетике. */
    const val SAME = 0.80

    /** Меньше слов — отпечаток не считается. Объявлено: ~2 с музыки. */
    const val MIN_WORDS = 16

    /** Отпечаток: слова кадров через запятую, пустая строка — короче нормы. */
    fun of(pcm: DoubleArray, sampleRate: Int): String {
        val window = Dsp.hann(Dsp.FRAME)
        val words = ArrayList<Int>()
        val smooth = ArrayDeque<DoubleArray>()
        var prev: DoubleArray? = null
        var pos = 0
        while (pos + Dsp.FRAME <= pcm.size) {
            val frame = pcm.copyOfRange(pos, pos + Dsp.FRAME)
            val mag = Dsp.magnitudes(frame, window)
            smooth.addLast(Dsp.chroma(mag, sampleRate))
            if (smooth.size == 3) smooth.removeFirst()
            val avg = smooth.reduce { a, c -> DoubleArray(12) { a[it] + c[it] } }
                .let { DoubleArray(12) { i -> it[i] / smooth.size } }
            words.add(word(avg))
            prev = avg
            pos += HOP
        }
        if (words.size < MIN_WORDS) return ""
        return words.joinToString(",")
    }

    /** Слово кадра: класс высоты сильнейшего и ступень его доли. */
    private fun word(chroma: DoubleArray): Int {
        var top = 0
        for (c in 1 until 12) if (chroma[c] > chroma[top]) top = c
        var step = SHARE_STEPS.size
        for (s in SHARE_STEPS.indices) if (chroma[top] < SHARE_STEPS[s]) { step = s; break }
        return top * 4 + step
    }

    /**
     * Родство двух отпечатков, 0..1: пересечение мультимножеств биграмм к
     * меньшему из двух. Пустой отпечаток — 0, не ошибка: прибор скажет
     * «коротко», не «чужой».
     */
    fun overlap(a: String, b: String): Double {
        if (a.isBlank() || b.isBlank()) return 0.0
        val wa = a.split(',').map { it.toInt() }
        val wb = b.split(',').map { it.toInt() }
        if (wa.size < MIN_WORDS || wb.size < MIN_WORDS) return 0.0
        val ma = HashMap<Int, Int>()
        for (i in 0 until wa.size - 1) {
            val g = bigram(wa[i], wa[i + 1])
            ma[g] = (ma[g] ?: 0) + 1
        }
        var inter = 0
        val mb = HashMap<Int, Int>()
        for (i in 0 until wb.size - 1) {
            val g = bigram(wb[i], wb[i + 1])
            mb[g] = (mb[g] ?: 0) + 1
        }
        for ((g, n) in ma) inter += minOf(n, mb[g] ?: 0)
        val smaller = minOf(wa.size, wb.size) - 1
        return if (smaller <= 0) 0.0 else inter.toDouble() / smaller
    }

    private fun bigram(w1: Int, w2: Int): Int = w1 * 64 + w2
}
