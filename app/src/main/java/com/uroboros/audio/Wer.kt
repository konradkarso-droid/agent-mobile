package com.uroboros.audio

/**
 * Доля ошибок распознавания против опорного текста — WER по словам и
 * CER по символам (разбор тракта слуха, PR #254: §6 «добавить в Measure
 * столбцы CER/WER по словам и по символам», §6.1 «без эталонных текстов
 * WER не посчитать»; §4 — внешний шумодав только с замером WER
 * «до/после»: иначе красивее на слух и хуже на тексте»). Чистый прибор:
 * две строки на входе, доля на выходе. Потребитель — настольный Measure
 * (замер матрицы даунсэмпл × VAD × модель); в телефоне не зовётся —
 * слова строки ленты владелец переносит в каталог файла сам.
 *
 * КАК СЧИТАЕТСЯ. Оба текста нормализуются ОДИНАКОВО: нижний регистр,
 * всё не-буквенно-цифровое — разделители, слова — по пробелам: регистр
 * и пунктуация ошибкой не считаются. WER — расстояние Левенштейна
 * между списками СЛОВ, делённое на число слов опорника; CER — то же
 * по символам склеенной нормализованной строки, делённое на длину
 * опорника. 0.0 — точное совпадение; 1.0 при пустом распознанном —
 * всё удалено. Пустой ОПОРНИК — null: против пустоты не меряют, это
 * честный отказ, не ноль и не деление на ноль.
 *
 * ГДЕ СВЕРЕНО: WerTest — точное совпадение, вставка/удаление/замена
 * по одному, регистр и пунктуация не считаются ошибкой, пустой
 * опорник, пустое распознанное, перестановка слов, числа словом.
 */
object Wer {

    /** WER: доля искажённых слов (0..1) распознанного против опорника; null — опорник пуст. */
    fun wer(reference: String, recognized: String): Double? {
        val ref = words(reference) ?: return null
        return edits(ref, words(recognized).orEmpty()).toDouble() / ref.size
    }

    /** CER: доля искажённых символов (0..1) нормализованных строк; null — опорник пуст. */
    fun cer(reference: String, recognized: String): Double? {
        val ref = words(reference)?.joinToString(" ") ?: return null
        val rec = words(recognized)?.joinToString(" ") ?: ""
        return edits(ref.toList(), rec.toList()).toDouble() / ref.length
    }

    /** Слова нормализованного текста; null — слов нет. Пунктуация и регистр срезаются. */
    private fun words(text: String): List<String>? {
        val w = text.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
        return if (w.isEmpty()) null else w
    }

    /** Расстояние Левенштейна двух последовательностей — классический DP двумя строками. */
    private fun edits(a: List<Any>, b: List<Any>): Int {
        var prev = IntArray(b.size + 1) { it }
        for (i in 1..a.size) {
            val cur = IntArray(b.size + 1) { if (it == 0) i else 0 }
            for (j in 1..b.size) {
                cur[j] = minOf(
                    prev[j] + 1,
                    cur[j - 1] + 1,
                    prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1,
                )
            }
            prev = cur
        }
        return prev[b.size]
    }
}
