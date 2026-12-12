package com.uroboros.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Спектральное ядро аудио — окно, БПФ и признаки кадра. Аналог начальных форм
 * и векторов у текста: один раз считаем общую основу, потребители берут свои
 * признаки. Чистая логика: числа на входе, числа на выходе, платформы нет.
 *
 * ЗАЧЕМ СВОЁ, А НЕ БИБЛИОТЕКА. Весь вес этого ядра — код, весов нет вовсе; FFT
 * на степени двойки — полторы сотни строк, и они не меняются с 1965 года
 * (Кули–Тьюки). Внешняя библиотека сюда принесла бы ради тех же строк
 * зависимости и лицензию. При добавлении тяжёлых приборов (VAD Silero, ASR
 * whisper.cpp) они приходят движками за интерфейсами (audio.Engines), ядро
 * остаётся этим же.
 *
 * КАК СЧИТАЕТСЯ. Кадр — [FRAME] отсчётов с шагом [HOP]. Окно Ханна (веса
 * cos²) — без него края кадра дали бы ложные высокие частоты. БПФ — итеративное
 * с перестановкой бит: длина обязана быть степенью двойки, иначе require.
 * Признаки кадра:
 *  - [rms] — энергия корня среднего квадрата: громкость кадра;
 *  - [zcr] — доля смен знака: шум (шипящие) меняет знак часто, тон — редко;
 *  - [centroid] — центр тяжести спектра: у речи он прыгает, у музыки стоит;
 *  - [flatness] — геометрическое среднее к арифметическому: тон — около нуля,
 *    шум — около единицы;
 *  - [flux] — сумма положительных приростов спектра против прошлого кадра:
 *    удар и смена ноты дают всплеск, ровное сопровождение — малый;
 *  - [rolloff] — частота, ниже которой лежит доля [ROLL_FRACTION] энергии;
 *  - [chroma] — 12 классов высот (до, до-диез…си): спектр сворачивается в
 *    октавы, тон попадает в свой класс. Основа отпечатка трека
 *    (audio.Fingerprint) и главный признак «это музыка» (audio.AudioKind).
 *
 * ЧЕГО НЕ УМЕЕТ:
 *  - длина кадра не степень двойки — исключение (требование алгоритма);
 *  - многоканальный вход не разбирается: потребитель сводит в моно сам;
 *  - психоакустики нет: мел-шкалы и громкость по Флетчеру–Мэнсону не считаю;
 *    признаки — физические, объявленные, а не «как слышит человек». Перенос
 *    ушей человека — достройка, слой за [audio.Engines], не здесь.
 *
 * Где сверено: DspTest — синус даёт пик в своём классе chroma, шум — ровный,
 * окно не портит частоту, flux растёт на ступеньке тона.
 */
object Dsp {

    /** Кадр анализа, отсчётов. Объявлено: 2048 при 16 кГц — 128 мс. */
    const val FRAME = 2048

    /** Шаг кадров, отсчётов. Объявлено: 1024 — перекрытие 50%. */
    const val HOP = 1024

    /** Доля энергии под rolloff. Объявлено, обычное для признака — 0.85. */
    const val ROLL_FRACTION = 0.85

    /** Окно Ханна длиной [n]: веса cos². */
    fun hann(n: Int): DoubleArray {
        val w = DoubleArray(n)
        for (i in 0 until n) w[i] = 0.5 * (1.0 - cos(2.0 * PI * i / (n - 1)))
        return w
    }

    /**
     * БПФ на месте, итеративное с перестановкой бит. [re] и [im] длины 2^k —
     * иначе require. Результат — коэффициенты в естественном порядке,
     * без деления на длину.
     */
    fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        require(im.size == n) { "длины не совпадают" }
        require(n and (n - 1) == 0 && n > 0) { "длина не степень двойки: $n" }
        for (i in 1 until n) {
            var j = 0
            var x = i
            var half = n shr 1
            while (x > 0) { j = j or ((x and 1) * half); x = x shr 1; half = half shr 1 }
            if (j > i) {
                var t = re[i]; re[i] = re[j]; re[j] = t
                t = im[i]; im[i] = im[j]; im[j] = t
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2.0 * PI / len
            val wr = cos(ang); val wi = sin(ang)
            var start = 0
            while (start < n) {
                var cr = 1.0; var ci = 0.0
                for (k in 0 until len / 2) {
                    val a = start + k; val b = a + len / 2
                    val tr = re[b] * cr - im[b] * ci
                    val ti = re[b] * ci + im[b] * cr
                    re[b] = re[a] - tr; im[b] = im[a] - ti
                    re[a] = re[a] + tr; im[a] = im[a] + ti
                    val ncr = cr * wr - ci * wi
                    ci = cr * wi + ci * wr; cr = ncr
                }
                start += len
            }
            len = len shl 1
        }
    }

    /** Амплитуды спектра кадра: |X[k]|, k = 0..n/2-1. Кадр накрывается окном. */
    fun magnitudes(frame: DoubleArray, window: DoubleArray): DoubleArray {
        val re = DoubleArray(frame.size) { frame[it] * window[it] }
        val im = DoubleArray(frame.size)
        fft(re, im)
        val half = frame.size / 2
        val mag = DoubleArray(half)
        for (k in 0 until half) mag[k] = sqrt(re[k] * re[k] + im[k] * im[k])
        return mag
    }

    /** Корень среднего квадрата кадра — громкость. Шкала: −1..1. */
    fun rms(frame: DoubleArray): Double {
        var s = 0.0
        for (x in frame) s += x * x
        return sqrt(s / frame.size)
    }

    /** Доля смен знака в кадре: 0 — чистый тон, около 0.5 — шум. */
    fun zcr(frame: DoubleArray): Double {
        var z = 0
        for (i in 1 until frame.size) if ((frame[i - 1] < 0) != (frame[i] < 0)) z++
        return z.toDouble() / (frame.size - 1)
    }

    /** Центр тяжести спектра, Гц. Тон сидит на своей ноте, шум тянет вверх. */
    fun centroid(mag: DoubleArray, sampleRate: Int): Double {
        var num = 0.0; var den = 0.0
        for (k in mag.indices) { num += k * mag[k]; den += mag[k] }
        return if (den == 0.0) 0.0 else num / den * sampleRate / (2.0 * mag.size)
    }

    /**
     * Спектральная плоскостность: геометрическое среднее к арифметическому.
     * Нулевые амплитуды подменяются [EPS], чтобы логарифм жил; тон — около 0,
     * белый шум — около 1.
     */
    fun flatness(mag: DoubleArray): Double {
        var logSum = 0.0; var sum = 0.0
        for (m in mag) { val v = if (m < EPS) EPS else m; logSum += ln(v); sum += v }
        val geo = kotlin.math.exp(logSum / mag.size)
        val ari = sum / mag.size
        return if (ari == 0.0) 1.0 else geo / ari
    }

    /** Спектральный поток: сумма положительных приростов против прошлого кадра. */
    fun flux(mag: DoubleArray, prev: DoubleArray?): Double {
        if (prev == null || prev.size != mag.size) return 0.0
        var s = 0.0
        for (k in mag.indices) { val d = mag[k] - prev[k]; if (d > 0) s += d }
        return s
    }

    /**
     * Частота среза, Гц: ниже неё лежит [ROLL_FRACTION] энергии кадра.
     * У речи она скачет со слогами, у музыки держится полосы сопровождения.
     */
    fun rolloff(mag: DoubleArray, sampleRate: Int): Double {
        var total = 0.0
        for (m in mag) total += m
        if (total == 0.0) return 0.0
        var acc = 0.0
        for (k in mag.indices) {
            acc += mag[k]
            if (acc >= ROLL_FRACTION * total) return k * sampleRate / (2.0 * mag.size)
        }
        return sampleRate / 2.0
    }

    /**
     * Хрома-вектор, 12 классов высот, нормирован на сумму 1. Частота бина k —
     * k·(sr/2)/half, номер полутона — 69 + 12·log2(f/440) (ля — 9-й класс),
     * класс — остаток от деления на 12. Бины ниже [MIN_HZ] не считаются:
     * окно Ханна их размазывает, а бас без того попадает в свой класс через
     * верхнюю октаву.
     */
    fun chroma(mag: DoubleArray, sampleRate: Int): DoubleArray {
        val chroma = DoubleArray(12)
        val half = mag.size
        val minBin = (MIN_HZ * 2 * half / sampleRate).toInt()
        var sum = 0.0
        for (k in minBin until half) {
            val f = k * sampleRate / (2.0 * half)
            val midi = 69.0 + 12.0 * log2(f / 440.0)
            val cls = ((kotlin.math.round(midi).toInt() % 12) + 12) % 12
            val v = mag[k] * mag[k]
            chroma[cls] = chroma[cls] + v
            sum += v
        }
        if (sum > 0) for (c in 0 until 12) chroma[c] = chroma[c] / sum
        return chroma
    }

    /** Планка отсечения нулевых амплитуд в [flatness]. */
    private const val EPS = 1e-12

    /** Нижняя граница бинов для [chroma], Гц. Объявлено: ниже 55 (ля-контр) нот нет. */
    const val MIN_HZ = 55.0
}
