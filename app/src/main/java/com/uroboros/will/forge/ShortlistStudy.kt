package com.uroboros.will.forge

import com.uroboros.util.LexemeSpectrum
import com.uroboros.util.PromptBudget

/**
 * Автономная копия LocalContinuation. Достраивается только нужная ей часть
 * контракта, для упорядоченных по убыванию частот. В проект эту копию включать
 * нельзя — там уже есть полный LexemeSpectrum. Здесь Kotlin не исполняется.
 */
internal object ShortlistStudy {
    const val ORDER = "forge-shortlist"
    const val SOURCE = "util/LocalContinuation.kt"
    const val FIXTURE = "sha256:7a739c40a4a274549d9cef42899c4064b5b3c49abfec309c3882a34969ff9078"

    private enum class Boundary(val code: String, val shift: Int) {
        BEFORE("limit - 1", -1), AT("limit", 0), AFTER("limit + 1", 1)
    }

    private enum class Test(val code: String) {
        LT("<"), LE("<="), GE(">="), GT(">");
        fun accepts(x: Long, y: Long) = when (this) {
            LT -> x < y
            LE -> x <= y
            GE -> x >= y
            GT -> x > y
        }
    }

    private enum class Leader(val code: String) { TIED("=="), UNIQUE("!=") }

    private data class Case(val counts: List<Long>, val limit: Int)
    private fun sample(limit: Int, vararg counts: Long) = Case(counts.toList(), limit)
    // Два одинаковых лимита, разные требования при ничьей на границе.
    private val training = listOf(sample(2, 9, 7, 5, 3), sample(2, 9, 7, 7, 3), sample(1, 4, 4))
    private val heldOut = listOf(
        sample(3), sample(3, 5), sample(3, 8, 8), sample(3, 8, 7, 6),
        sample(3, 8, 7, 6, 6), sample(3, 8, 7, 7, 7), sample(3, 8, 8, 8, 8),
        sample(1, Long.MAX_VALUE, Long.MAX_VALUE - 1), sample(4, 5, 4, 3, 2, 1),
    )

    // Проверяем только заполненные части. Условия поиска задаём независимо
    // от рабочего класса — по размеру целых групп с одинаковой частотой.
    private fun kept(c: Case, picks: List<Int>): Int {
        val outside = c.counts.getOrNull(c.limit + Boundary.entries[picks[0]].shift) ?: return c.counts.size
        return c.counts.takeWhile { Test.entries[picks[1]].accepts(it, outside) }.size
    }

    private fun leader(c: Case, picks: List<Int>): Boolean {
        val first = c.counts.firstOrNull() ?: return false
        return (first == c.counts.getOrNull(1)) == (Leader.entries[picks[2]] == Leader.TIED)
    }

    private fun possible(picks: List<Int>): Boolean = picks.size < 2 || training.all { c ->
        val size = c.counts.count { score -> c.counts.count { it >= score } <= c.limit }
        kept(c, picks) == size && (picks.size < 3 ||
            leader(c, picks) == (c.counts.count { it == c.counts.first() } == 1))
    }

    // Эти случаи не участвуют ни в подборе, ни в устранении неоднозначности.
    private fun agrees(c: Case, picks: List<Int>): Boolean {
        val list = c.counts.mapIndexed { i, count -> LexemeSpectrum.Candidate(i.toString(), count) }
        val real = LexemeSpectrum.Prediction(2, list)
        return list.take(kept(c, picks)) == real.shortlist(c.limit) &&
            (if (leader(c, picks)) list.first().token else null) == real.expected
    }

    private fun render(picks: List<Int>) = """
        // Только для автономной проверки LocalContinuation.
        object LexemeSpectrum {
            data class Candidate(val token: String, val count: Long)
            data class Prediction(val contextLength: Int, val candidates: List<Candidate>) {
                fun shortlist(limit: Int): List<Candidate> {
                    require(limit > 0)
                    val outside = candidates.getOrNull(${Boundary.entries[picks[0]].code})?.count ?: return candidates
                    return candidates.takeWhile { it.count ${Test.entries[picks[1]].code} outside }
                }
                val expected: String? get() = candidates.firstOrNull()?.takeIf {
                    candidates.getOrNull(1)?.count ${Leader.entries[picks[2]].code} it.count
                }?.token
            }
        }
    """.trimIndent()

    data class Local(val draft: String, val search: ForgeCore.Selection, val controls: Int)

    fun local(template: String, profile: ForgeCore.Profile): Local? {
        if (!PromptBudget.fits(template) || ForgeIntake.checklistRef(template) != FIXTURE) return null
        val widths = listOf(Boundary.entries.size, Test.entries.size, Leader.entries.size)
        val search = ForgeCore.select(widths, profile, possible = ::possible)
        if (search.decision != ForgeCore.Decision.UNIQUE) return null
        if (!heldOut.all { agrees(it, search.picks) }) return null
        val draft = template + "\n" + render(search.picks) + "\n"
        if (!PromptBudget.fits(draft)) return null
        return Local(draft, search, heldOut.size)
    }
}
