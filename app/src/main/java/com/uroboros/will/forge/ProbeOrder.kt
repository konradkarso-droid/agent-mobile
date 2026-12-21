package com.uroboros.will.forge

/** Только очередь стандартных проб. Ключ зависит от редакции, места правки
 * и формы ожидаемых операций. Ни файл, ни пользовательские пары не входят. */
internal class ProbeOrder(private val recent: List<Hit> = emptyList()) {
    data class Hit(val scope: String, val winner: Int, val missed: Int = -1)

    companion object {
        const val HISTORY = 24
        private val literals = Regex("""'[^']'|-?[0-9]+""")
        fun scope(revision: String, line: Int, plan: String, current: String): String {
            val expected = plan.lines()[line]
            // У coerceIn разные аргументы требуют проб с разных концов диапазона.
            // Различаем номер аргумента, только если изменена ровно одна константа.
            val slot = if (literals.replace(current, "#") == literals.replace(expected, "#")) {
                literals.findAll(expected).zip(literals.findAll(current)).withIndex()
                    .singleOrNull { it.value.first.value != it.value.second.value }?.index
            } else null
            return ForgeIntake.checklistRef("probes-1/$revision/$line/$slot/" + literals.replace(plan, "#"))
        }
    }

    /** До восьми последних успешных ремонтов этой формы, свежие первыми.
     * Промах перенесённой пробы снимает один голос. При равенстве сохраняем
     * исходный порядок. Не переносим вход за пределами исходного бюджета. */
    fun <T> preferred(scope: String, standard: List<T>, eligible: List<T>): T? {
        if (eligible.size < 2 || recent.isEmpty()) return null
        val score = IntArray(standard.size)
        for (hit in recent.asSequence().filter { it.scope == scope }.take(8)) {
            if (hit.winner !in score.indices) continue
            score[hit.winner]++
            if (hit.missed in score.indices) score[hit.missed]--
        }
        var best = 0
        var first: T? = null
        for (input in eligible) {
            val id = standard.indexOf(input)
            if (id >= 0 && score[id] > best) {
                best = score[id]
                first = input
            }
        }
        return first?.takeUnless { it == eligible.first() }
    }
}
