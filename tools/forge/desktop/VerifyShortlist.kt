package com.uroboros.util

/** Выполняется на JVM только для копии, построенной из закреплённого ресурса JAR.
 * Группы одинаковой частоты целиком получают место либо целиком отступают. */
fun main() {
    var checked = 0
    fun visit(counts: List<Long>) {
        val candidates = counts.mapIndexed { i, n -> LexemeSpectrum.Candidate("t$i", n) }
        val prediction = LexemeSpectrum.Prediction(2, candidates)
        val groups = candidates.groupBy { it.count }.values
        val leader = groups.firstOrNull()?.singleOrNull()?.token
        check(prediction.expected == leader)
        for (limit in (1..7).toList() + Int.MAX_VALUE) {
            val expected = mutableListOf<LexemeSpectrum.Candidate>()
            for (group in groups) {
                if (group.size > limit - expected.size) break
                expected += group
            }
            check(prediction.shortlist(limit) == expected) { "counts=$counts, limit=$limit" }
            checked++
        }
        check(runCatching { prediction.shortlist(0) }.exceptionOrNull() is IllegalArgumentException)
        if (counts.size < 6) for (value in 1L..(counts.lastOrNull() ?: 5L)) visit(counts + value)
    }
    visit(emptyList())
    check(checked == 3696)

    // Повтор пяти типов даёт локальное предложение. Оно не получает права
    // обойти границу тройки или назначить лидера на ничьей вне неё.
    fun rank(counts: List<Long>, next: String): String? {
        val p = LexemeSpectrum.Prediction(2, counts.mapIndexed { i, n -> LexemeSpectrum.Candidate("t$i", n) })
        val model = LocalContinuation()
        val block = listOf("a", "b", "c", "d", "e")
        for (previous in block + next + block.dropLast(1)) model.rank(p, previous)
        return model.rank(p, block.last())
    }
    check(rank(listOf(8, 6, 4, 2), "t2") == "t2")
    check(rank(listOf(8, 6, 4, 2), "t3") == "t0")
    check(rank(listOf(8, 6, 4, 4), "t2") == "t0")
    check(rank(listOf(8, 8, 8, 8), "t0") == null)
    check(rank(emptyList(), "t0") == null)
    println("JVM · shortlist $checked · rank 5/5")
}
