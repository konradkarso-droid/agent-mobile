package com.uroboros.will.forge

/** Только очередь стандартных проб. Ключ зависит от редакции, места правки
 * и формы ожидаемых операций. Ни файл, ни пользовательские пары не входят. */
internal class ProbeOrder(
    private val recent: List<Hit> = emptyList(),
    private val pairs: Map<String, Boolean> = emptyMap(),
    private val shapes: Map<String, Set<Boolean>> = emptyMap(),
    val document: String? = null,
) {
    // Только выбранный документ. Имя файла и сходство текста не дают
    // права переносить наблюдения из другой папки или другого проекта.
    fun forDocument(uri: String) = ProbeOrder(recent, pairs, shapes, ForgeIntake.checklistRef(uri))

    enum class Advice { NONE, EXACT, SHAPE, CONFLICT, REFUTED }

    fun advice(scope: String?, shape: String?): Advice {
        if (scope == null) return Advice.NONE
        pairs[scope]?.let { return if (it) Advice.EXACT else Advice.REFUTED }
        val votes = shape?.let { shapes[it] } ?: return Advice.NONE
        return when (votes.singleOrNull()) {
            true -> Advice.SHAPE
            false -> Advice.REFUTED
            null -> Advice.CONFLICT
        }
    }

    fun bothRefuted(scope: String?) = scope != null && pairs[scope] == true

    data class Hit(val scope: CodePrototype.ProbeKey, val winner: Int, val missed: Int = -1)
    data class Choice<T>(val input: T, val transferred: Boolean)

    companion object {
        const val HISTORY = 24
    }

    /** Сначала опыт всего плана, даже если его голоса взаимно погасились.
     * Только при отсутствии такого опыта можно взять подсказку от другой
     * связки с похожей первой функцией. Ничья между подсказками запрещает
     * перенос. Объявленное окно из восьми наблюдений общее для обоих путей. */
    fun <T : Any> preferred(scope: CodePrototype.ProbeKey, standard: List<T>, eligible: List<T>): Choice<T>? {
        if (eligible.size < 2 || recent.isEmpty()) return null
        val transferred = recent.none { it.scope.plan == scope.plan }
        if (transferred && scope.fragment == null) return null
        val matching = recent.asSequence().filter {
            if (transferred) it.scope.fragment == scope.fragment else it.scope.plan == scope.plan
        }
        val score = IntArray(standard.size)
        for (hit in matching.take(8)) {
            if (hit.winner !in score.indices) continue
            score[hit.winner]++
            if (hit.missed in score.indices) score[hit.missed]--
        }
        var best = 0
        var first: T? = null
        var tie = false
        for (input in eligible) {
            val id = standard.indexOf(input)
            if (id < 0 || score[id] <= 0) continue
            if (score[id] > best) {
                best = score[id]
                first = input
                tie = false
            } else if (score[id] == best) tie = true
        }
        if (first == null || first == eligible.first() || (transferred && tie)) return null
        return Choice(first, transferred)
    }
}
