package com.uroboros.memory.judge.lab

import com.uroboros.memory.judge.lab.AdvanceQueue.Kind
import com.uroboros.memory.judge.lab.AdvanceQueue.Mode
import com.uroboros.memory.judge.lab.AdvanceQueue.PairId
import com.uroboros.memory.judge.lab.AdvanceQueue.Past

/** Те же окна, что в AdvanceStudy. Цена — обращения к разбору оснований
 * после отбора. Разметку читаем только при оценке уже принятого решения. */
internal class AdvanceCost(
    private val cases: List<ForgeCases.Case>,
    private val ground: PairGround,
) {
    private data class Policy(val mode: Mode, val limit: Int)
    private class Count {
        var screens = 0
        var checks = 0
        var learning = 0
        var limited = 0
        var hits = 0
        var gained = 0
        var lost = 0
        var differences = 0
    }

    private val policies = listOf(Policy(Mode.EVIDENCE, 1), Policy(Mode.EVIDENCE, 2),
        Policy(Mode.EVIDENCE, 3), Policy(Mode.EVIDENCE, 4), Policy(Mode.REPEATED, 4))
    private val counts = policies.associateWith { Count() }
    private var eager = 0
    private var filtered = 0
    private var windows = 0

    private fun possible(id: Long): Boolean {
        val pair = cases[id.toInt() - 1]
        return PriceQueue.possible(pair.a, pair.b)
    }

    private fun inspect(id: Long): PairGround.Basis? {
        val i = id.toInt() - 1
        val pair = cases[i]
        val key = StreamKey("автор", "диалог", "событие $i")
        fun line(text: String) = PredicateStudy.Line(text, key, "адресат")
        return ground.predict(line(pair.a), line(pair.b), sameMoment = true, sameObject = true)
    }

    fun measure(rows: List<PairId>, past: (Mode) -> List<Past>,
                reference: Map<Mode, AdvanceQueue.Result>, truth: Map<Long, Boolean>) {
        val blind = rows.map { it.copy(basis = null) }
        val original = blind.take(2).map { it.id }
        eager += blind.count { it.kind != Kind.STATE }
        filtered += blind.count { it.kind != Kind.STATE && possible(it.id) }
        windows++
        for ((policy, sum) in counts) {
            val screened = mutableSetOf<Long>()
            val result = PriceQueue.choose(blind, past(policy.mode), policy.mode, policy.limit, {
                check(screened.add(it))
                possible(it)
            }, ::inspect)
            sum.screens += screened.size
            val chosen = result.ids
            val full = reference.getValue(policy.mode).rows
            if (policy.limit >= rows.size) check(!result.limited)
            check(chosen.size == original.size && chosen.first() == original.first())
            if (chosen != full.map { it.id }) {
                check(result.limited && chosen == original)
                sum.differences++
            }
            if (policy.mode == Mode.REPEATED) {
                // Проверяем индуктивно и выбор, и всю информацию,
                // передаваемую из этого прохода в следующий.
                check(!result.limited && result.seen == full.associate { it.id to it.basis })
            }
            sum.checks += result.checks
            sum.learning += result.learning
            if (result.limited) sum.limited++
            sum.hits += chosen.count { truth.getValue(it) }
            sum.gained += (chosen - original).count { truth.getValue(it) }
            sum.lost += (original - chosen).count { truth.getValue(it) }
        }
    }

    fun report() = buildString {
        appendLine("Окон $windows · полный разбор $eager · после проверки начала $filtered")
        for ((policy, sum) in counts) {
            check(sum.checks + sum.learning <= filtered && sum.screens <= eager)
            appendLine("${policy.mode}/${policy.limit} · начало ${sum.screens} · выбор ${sum.checks} · история ${sum.learning} · " +
                "лимит ${sum.limited} · отличий ${sum.differences} · споров ${sum.hits} · " +
                "добавлено ${sum.gained}, вытеснено ${sum.lost}")
        }
    }
}
