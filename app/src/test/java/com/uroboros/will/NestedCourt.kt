package com.uroboros.will

import com.uroboros.memory.judge.lab.CourtBoards
import com.uroboros.memory.judge.lab.CourtBoards.Fact
import com.uroboros.memory.judge.lab.CourtBoards.Stop
import com.uroboros.memory.judge.lab.CourtStudy
import com.uroboros.memory.judge.lab.ShadowCourt
import com.uroboros.memory.nav.PersonKey
import com.uroboros.safety.SafetyZone
import com.uroboros.safety.SafetyZoneSource
import java.time.DayOfWeek
import kotlinx.coroutines.flow.MutableStateFlow

/** Два локальных месяца, общая версия и отдельный контроль на стенде. */
internal open class NestedCourt {
    val schedule = ShadowCourt.Schedule(PersonKey.OWNER, "экран", null, 2L,
        setOf(1L, 2L), "работа", DayOfWeek.SATURDAY, CourtStudy.may)

    class Guard : SafetyZoneSource {
        override val zone = MutableStateFlow(SafetyZone.COMFORT)
    }

    enum class State { NEXT_MONTH, CONTROL, LOCAL_FAILURE, INCOMPATIBLE, VETO, FIT, LIMIT, STOPPED }

    class Task(var revision: Long, val answers: String, val id: String = "may")

    private val months = schedule.open.groupBy { schedule.dates[it].month }.values.toList()
    private val control = schedule.dates.indices.filter { it !in schedule.open }

    /** Число подтверждённых опор и разброс числа вариантов при всех
     * продолжениях первого месяца. Никаких ответов из следующего месяца. */
    data class Transition(
        val firstLeft: Int,
        val nextReady: Int,
        val patterns: Set<String>,
        val range: IntRange?,
        val shared: Set<String>,
    ) {
        val guaranteed get() = (range?.first ?: 0) > 0
    }

    fun transition(confirmed: List<Fact>): Transition {
        val first = months.first()
        require(confirmed.all { it.probe in first && it.source.isNotBlank() })
        val missing = first.filter { day -> confirmed.none { it.probe == day } }
        if (missing.size == first.size) return Transition(first.size, 0, emptySet(), null, emptySet())
        // В этом опыте в месяце ровно две даты. После первой есть две
        // ветви, включая возможность полностью опровергнуть все версии.
        val branches = if (missing.isEmpty()) listOf(confirmed) else listOf(false, true).map {
            confirmed + Fact(missing.single(), it, "условие")
        }
        val choices = branches.map { facts ->
            schedule.versions.filter { v -> facts.all { v.predicts(it.probe) == it.yes } }
                .map { v -> months[1].joinToString("") { v.answers[it].toString() } }.toSet()
        }
        val patterns = choices.flatten().toSet()
        val ready = if (patterns.isEmpty()) 0 else first.size - missing.size
        return Transition(first.size - ready, ready, patterns,
            choices.minOf { it.size }..choices.maxOf { it.size }, choices.reduce { a, b -> a intersect b })
    }

    inner class Session(
        private val task: Task,
        private val budget: Int,
        saved: String = "",
        energyLeft: Int = 100,
        private val preview: ((Transition) -> Unit)? = null,
        private val onRead: (Int) -> Unit = {},
    ) {
        private val revision = task.revision
        val safety = Guard()
        val energy = EnergyBudget(energyLeft)
        val reads = mutableListOf<Int>()
        private val accepted = mutableListOf<Fact>()
        private var state = State.NEXT_MONTH
        private var remaining = months.size + 1
        val completed get() = accepted.size / 2

        val openAnswers get() = accepted.joinToString("") { if (it.yes) "1" else "0" }

        // Восстанавливаем только целые принятые месяцы. Закрытых ответов здесь нет.
        init {
            require(energyLeft in 0..100 && saved.length in 0..minOf(budget, schedule.open.size))
            require(saved.length % 2 == 0 && saved.all { it in "01" })
            for (pair in saved.chunked(2)) {
                val days = months[completed]
                val facts = days.mapIndexed { i, day -> Fact(day, pair[i] == '1', "лист-$day") }
                require(CourtBoards.examine(schedule.versions, days, facts).remaining.isNotEmpty())
                reads += days
                remaining--
                state = accept(facts)
            }
            require(state != State.INCOMPATIBLE)
        }

        private fun read(day: Int): Fact {
            check(reads.size < budget && day !in reads)
            onRead(day)
            check(task.revision == revision)
            val answer = task.answers[day]
            require(answer in "01")
            reads += day
            return Fact(day, answer == '1', "лист-$day")
        }

        private suspend fun month(days: List<Int>): State {
            if (budget - reads.size < days.size) return State.LIMIT
            val inner = ToteEngine<List<Fact>>(
                test = { facts ->
                    val ok = facts.size == days.size && CourtBoards.examine(
                        schedule.versions, days, facts).remaining.isNotEmpty()
                    StepOutcome(ok, true, "месяц-${days.first()}-${facts.size}", awaitingFirstAttempt = facts.isEmpty())
                },
                operate = { facts, _ ->
                    val updated = facts + read(days[facts.size])
                    if (completed == 0 && budget >= schedule.open.size) preview?.invoke(transition(updated))
                    updated
                },
                watchdog = safety, energyBudget = energy, maxIterations = days.size, verifyLastOperation = true,
            )
            when (val result = inner.run(emptyList())) {
                is ToteResult.Evacuated -> return State.STOPPED
                is ToteResult.HardStopped -> return State.LOCAL_FAILURE
                is ToteResult.Success -> return accept(result.finalState)
            }
        }

        private fun accept(facts: List<Fact>): State {
            accepted += facts
            if (completed < months.size) return State.NEXT_MONTH
            val common = CourtBoards.examine(schedule.versions, schedule.open, accepted)
            return if (common.stop == Stop.NO_CONTROL) State.CONTROL else State.INCOMPATIBLE
        }

        private fun verify(): State {
            if (budget - reads.size < control.size) return State.LIMIT
            val checked = CourtBoards.examine(schedule.versions, schedule.open, accepted, control.map(::read))
            return if (checked.stop == Stop.FIT) State.FIT else State.VETO
        }

        // Цель внешнего цикла — вынести обоснованное решение. Отрицательный
        // вывод завершает рассмотрение. Только FIT подтверждает расписание.
        private fun decided() = state in setOf(State.FIT, State.VETO, State.LOCAL_FAILURE, State.INCOMPATIBLE)

        suspend fun window(current: Task, slots: Int): State {
            require(slots > 0)
            if (current !== task || current.revision != revision) state = State.STOPPED
            if (state !in listOf(State.NEXT_MONTH, State.CONTROL)) return state
            // Все три операции этого опыта требуют по два чтения.
            val capacity = (budget - reads.size) / 2
            val allowed = minOf(slots, remaining, capacity)
            if (allowed == 0) {
                state = State.LIMIT
                return state
            }
            val outer = ToteEngine<Unit>(
                test = {
                    StepOutcome(decided(), true, "общая-$state-$completed",
                        awaitingFirstAttempt = reads.isEmpty())
                },
                operate = { _, _ ->
                    remaining--
                    state = when (state) {
                        State.NEXT_MONTH -> month(months[completed])
                        State.CONTROL -> verify()
                        else -> error("Повтор завершённого рассмотрения")
                    }
                },
                watchdog = safety, energyBudget = energy,
                maxIterations = allowed, verifyLastOperation = true,
            )
            when (outer.run(Unit)) {
                is ToteResult.Success -> check(decided())
                is ToteResult.Evacuated -> state = State.STOPPED
                is ToteResult.HardStopped -> {
                    check(!decided())
                    if (allowed < slots && state != State.STOPPED) state = State.LIMIT
                }
            }
            return state
        }
    }
}
