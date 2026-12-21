package com.uroboros.will.forge

import com.uroboros.util.LexemeSpectrum
import com.uroboros.util.LexemeSpectrum.Context
import com.uroboros.util.LexemeSpectrum.Prediction

/**
 * Два неизменяемых словаря одного языка. Частоты разных корпусов не складываются.
 * Сверка наблюдает только открытые последовательности. Контроль получает замороженный выбор.
 * Победа означает угаданный тип лексемы, ничего не говорит об исполнении программы.
 */
internal class SpectrumMirror(
    private val project: LexemeSpectrum,
    private val reference: LexemeSpectrum,
    val history: Map<Context, Evidence> = emptyMap()
) {
    data class Evidence(val local: Int = 0, val other: Int = 0, val neither: Int = 0)
    data class Choice(val leader: String?, val shortlist: List<String>, val consulted: Boolean,
                      val delegated: Boolean, val reason: String, val evidence: Evidence)

    // Объявленные пороги для первого опыта. При ничьей преимущество у проекта.
    private fun weak(p: Prediction) = p.contextLength < 2 || p.expected == null || p.observations < 3

    fun calibrate(units: Sequence<List<String>>, learn: (List<String>) -> Unit): SpectrumMirror {
        val votes = mutableMapOf<Context, Evidence>()
        for (unit in units) {
            // Повтор одной пары внутри функции не даёт ей несколько голосов.
            val seen = hashSetOf<Context>()
            project.evaluate(unit) { point ->
                val key = point.context
                val local = point.prediction
                if (!weak(local) || !seen.add(key)) return@evaluate
                val other = reference.predict(key.previous2!!, key.previous)
                if (other.contextLength < local.contextLength) return@evaluate
                val candidate = other.expected ?: return@evaluate
                if (candidate == local.expected) return@evaluate
                val old = votes[key] ?: Evidence()
                votes[key] = when (point.actual) {
                    candidate -> old.copy(other = old.other + 1)
                    local.expected -> old.copy(local = old.local + 1)
                    else -> old.copy(neither = old.neither + 1)
                }
            }
            learn(unit)
        }
        return SpectrumMirror(project, reference, votes.toMap())
    }

    fun predict(a: String, b: String, local: Prediction = project.predict(a, b)): Choice {
        val own = local.shortlist(3).map { it.token }
        val stats = history[Context(a, b)] ?: Evidence()
        val trust = weak(local) && stats.other >= 2 && stats.other > stats.local + stats.neither
        if (!weak(local) || own.size == 3 && !trust)
            return Choice(local.expected, own, false, false, "project", stats)
        val other = reference.predict(a, b)
        // Одна лексема не уточняет более точную пару из проекта.
        if (other.contextLength < local.contextLength)
            return Choice(local.expected, own, true, false, "shorter_context", stats)
        // Выбираем только свободные места. Ничья на границе остаётся ничьей.
        val extra = if (own.size == 3) emptyList() else
            Prediction(other.contextLength, other.candidates.filterNot { it.token in own })
                .shortlist(3 - own.size).map { it.token }
        val top = own + extra
        val candidate = other.expected
        if (trust && candidate != null && candidate in top && candidate != local.expected)
            return Choice(candidate, listOf(candidate) + (top - candidate), true, true, "mirror", stats)
        return Choice(local.expected, top, true, false,
            if (extra.isNotEmpty()) "supplement" else "no_gain", stats)
    }

    /** Проверяем по фактам, не добавляя их в историю. Отдельно считаем цену расширения. */
    fun measure(units: Sequence<List<String>>): List<Int> {
        var points = 0
        var baseline = 0
        var top = 0
        var extra = 0
        var queries = 0
        var delegated = 0
        var gains = 0
        var losses = 0
        var slots = 0
        var unknown = 0
        var empty = 0
        for (unit in units) project.evaluate(unit) { point ->
            val local = point.prediction
            val choice = predict(point.context.previous2!!, point.context.previous, local)
            val actual = point.actual
            val first = local.expected == actual
            val hit = choice.leader == actual
            val original = local.shortlist(3)
            points++
            if (first) baseline++
            if (local.contextLength == 0) unknown++
            if (choice.shortlist.isEmpty()) empty++
            if (hit && !first) gains++
            if (first && !hit) losses++
            if (choice.consulted) queries++
            if (choice.delegated) delegated++
            if (original.any { it.token == actual }) {
                check(actual in choice.shortlist)
                top++
            } else if (actual in choice.shortlist) extra++
            slots += choice.shortlist.size - original.size
        }
        return listOf(points, baseline, baseline + gains - losses, top, top + extra,
            queries, slots, delegated, gains, losses, unknown, empty)
    }
}
