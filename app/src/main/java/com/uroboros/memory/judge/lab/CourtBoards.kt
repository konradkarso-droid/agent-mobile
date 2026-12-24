package com.uroboros.memory.judge.lab

import com.uroboros.will.forge.ForgeCore

/** На стенде и в наблюдателе телефона. Результат — совместимость версии с данными
 * заданного опыта. Он не подтверждает правоту автора и не правит память. */
internal object CourtBoards {
    data class Version(val name: String, val answers: String) {
        init { require(answers.isNotEmpty() && answers.all { it == '0' || it == '1' }) }
        fun predicts(probe: Int) = answers[probe] == '1'
    }
    data class Fact(val probe: Int, val yes: Boolean, val source: String)
    enum class Stop(val text: String) {
        QUESTION("Остался вопрос"),
        UNKNOWN("Недостаточно данных"),
        CONFLICT("Свидетельства расходятся"),
        REFUTED("Все версии опровергнуты"),
        LIMIT("Исчерпан бюджет поиска"),
        NO_CONTROL("Осталась версия без отдельной проверки"),
        VETO("Контроль опроверг версию"),
        FIT("Версия выдержала проверку в опыте"),
    }

    data class Result(
        val stop: Stop,
        val remaining: List<String> = emptyList(),
        val question: Int? = null,
        val used: List<Int> = emptyList(),
        val counterexample: Int? = null,
    )

    /**
     * Доска А отбирает объяснения через Кузницу. Доска Б ищет опровержение
     * на ВСЕХ известных входах, в том числе не понадобившихся для выбора.
     * Закрытые ответы появляются только после выбора. Они могут запретить
     * результат, но никогда не помогают искать, спрашивать или переигрывать.
     */
    fun examine(
        versions: List<Version>, probes: List<Int>, open: List<Fact>, control: List<Fact> = emptyList(),
        asked: Set<Int> = emptySet(), budget: Int = ForgeCore.Profile.MOBILE.budget,
    ): Result {
        require(versions.size in 2..12 && versions.distinctBy { it.name }.size == versions.size)
        require(probes.size in 1..16 && probes.distinct() == probes)
        val scope = versions.first().answers.indices
        require(open.size <= 128 && control.size <= 64)
        require(versions.all { it.answers.indices == scope } && probes.all { it in scope })
        require(open.all { it.probe in probes && it.source.isNotBlank() })
        val known = open.associate { it.probe to it.yes }
        open.firstOrNull { known[it.probe] != it.yes }?.let {
            return Result(Stop.CONFLICT, counterexample = it.probe)
        }
        val trial = ForgeCore.distinguish(
            listOf(versions.size), ForgeCore.Profile.MOBILE, budget, { true },
            probes.asSequence().filter { it in known },
            { picks, p -> versions[picks.single()].predicts(p) }, { known[it] },
        )
        val used = trial.witnesses.map { it.input }
        if (trial.selection.decision == ForgeCore.Decision.BUDGET) return Result(Stop.LIMIT, used = used)

        val survivors = versions.filter { v -> open.all { v.predicts(it.probe) == it.yes } }
        if (survivors.isEmpty()) {
            val leader = trial.selection.picks.singleOrNull()?.let { versions[it] }
            val veto = leader?.let { v -> open.firstOrNull { v.predicts(it.probe) != it.yes } }
            return Result(Stop.REFUTED, used = used, counterexample = veto?.probe)
        }
        val names = survivors.map { it.name }
        val winner = survivors.singleOrNull()
        if (winner == null) {
            // Максимизируем число исключений при самом невыгодном ответе.
            // Уже заданное и неразличающее не спрашиваем даже при ничьей.
            fun gain(p: Int): Int {
                val n = survivors.count { it.predicts(p) }
                return minOf(n, survivors.size - n)
            }
            val next = probes.filter { it !in known && it !in asked && gain(it) > 0 }.maxByOrNull(::gain)
            return Result(if (next == null) Stop.UNKNOWN else Stop.QUESTION, names, next, used)
        }
        check(trial.selection.picks.singleOrNull()?.let { versions[it] } == winner)
        // Источник контроля должен быть отдельным, точка не участвует в подборе.
        if (control.isEmpty() || control.any { c ->
                c.source.isBlank() || c.probe !in scope || c.probe in probes || open.any { it.source == c.source }
            }) return Result(Stop.NO_CONTROL, names, used = used)
        val failure = control.firstOrNull { winner.predicts(it.probe) != it.yes }
        return if (failure == null) Result(Stop.FIT, names, used = used)
        else Result(Stop.VETO, used = used, counterexample = failure.probe)
    }
}
