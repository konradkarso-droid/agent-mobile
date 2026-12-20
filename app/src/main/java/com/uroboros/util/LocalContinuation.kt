package com.uroboros.util

/** Один экземпляр на функцию. Уточняет лидера только внутри прежней тройки.
 * На вход поступает предыдущий тип. Увидеть будущее продолжение нельзя.
 * Границы 5–8 и 512 взяты из опыта на отложенных функциях, без калибровки на телефоне. */
class LocalContinuation {
    private val recent = HashMap<List<String>, String>()
    private var tail = listOf("<START>")

    // В начале previous = "<START>". При автономной сборке нужен только контракт
    // LexemeSpectrum.Prediction с expected: String? и shortlist(Int) из элементов с token: String.
    fun rank(prediction: LexemeSpectrum.Prediction, previous: String): String? {
        for (size in 5..tail.size) recent[tail.takeLast(size)] = previous
        if (recent.size > 512) recent.clear()
        tail = (tail + previous).takeLast(8)
        for (size in tail.size downTo 5) {
            val next = recent[tail.takeLast(size)] ?: continue
            if (prediction.shortlist(3).any { it.token == next }) return next
            break
        }
        return prediction.expected
    }
}
