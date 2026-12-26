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
import kotlinx.coroutines.runBlocking
import org.junit.Test

/** Опыт с вложенными TOTE. Локальная задача проверяет, допустим ли
 * отдельный месяц. Внешняя требует общего объяснения и закрытого контроля.
 * Окно работы можно закончить между месяцами. Пауза только в памяти
 * процесса, без нового допуска, восстановления энергии и повторного чтения. */
class NestedCourtTest {
    private val schedule = ShadowCourt.Schedule(PersonKey.OWNER, "экран", null, 2L,
        setOf(1L, 2L), "работа", DayOfWeek.SATURDAY, CourtStudy.may)

    private class Guard : SafetyZoneSource {
        override val zone = MutableStateFlow(SafetyZone.COMFORT)
    }

    private enum class State { NEXT_MONTH, CONTROL, LOCAL_FAILURE, INCOMPATIBLE, VETO, FIT, LIMIT, STOPPED }

    private class Task(var revision: Long, val answers: String)

    private inner class Session(private val task: Task, private val budget: Int) {
        private val revision = task.revision
        val safety = Guard()
        val energy = EnergyBudget()
        val reads = mutableListOf<Int>()
        private val accepted = mutableListOf<Fact>()
        private val months = schedule.open.groupBy { schedule.dates[it].month }.values.toList()
        private val control = schedule.dates.indices.filter { it !in schedule.open }
        private var state = State.NEXT_MONTH
        private var remaining = months.size + 1
        val completed get() = accepted.size / 2

        private fun read(day: Int): Fact {
            check(reads.size < budget && day !in reads)
            reads += day
            return Fact(day, task.answers[day] == '1', "лист-$day")
        }

        private suspend fun month(days: List<Int>): State {
            if (budget - reads.size < days.size) return State.LIMIT
            val inner = ToteEngine<List<Fact>>(
                test = { facts ->
                    val ok = facts.size == days.size && CourtBoards.examine(
                        schedule.versions, days, facts).remaining.isNotEmpty()
                    StepOutcome(ok, true, "месяц-${days.first()}-${facts.size}", awaitingFirstAttempt = facts.isEmpty())
                },
                operate = { facts, _ -> facts + read(days[facts.size]) },
                watchdog = safety, energyBudget = energy, maxIterations = days.size, verifyLastOperation = true,
            )
            when (val result = inner.run(emptyList())) {
                is ToteResult.Evacuated -> return State.STOPPED
                is ToteResult.HardStopped -> return State.LOCAL_FAILURE
                is ToteResult.Success -> accepted += result.finalState
            }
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

    @Test fun splitKeepsBothLocalResultsAndTheCommonLimit() = runBlocking {
        val outcomes = mutableMapOf<State, Int>()
        for (bits in 0..63) {
            val task = Task(1, bits.toString(2).padStart(6, '0'))
            for (cap in 0..6) {
                val uninterrupted = Session(task, cap)
                val expected = uninterrupted.window(task, 3)
                val split = Session(task, cap)
                split.window(task, 1)
                val result = split.window(task, 2)
                check(result == expected && split.reads == uninterrupted.reads)
                check(split.reads.size <= cap && split.energy.energy.value == uninterrupted.energy.energy.value)
                check((result == State.FIT) == (cap == 6 && schedule.versions.any { it.answers == task.answers }))
                if (cap == 6) outcomes[result] = outcomes.getOrDefault(result, 0) + 1
                val before = split.reads.toList()
                check(split.window(task, 3) == result && split.reads == before)
            }
        }
        check(outcomes == mapOf(State.LOCAL_FAILURE to 28, State.INCOMPATIBLE to 16,
            State.VETO to 15, State.FIT to 5))
    }

    @Test fun twoLocalSuccessesStillNeedOneExplanation() = runBlocking {
        val task = Task(1, "111000")
        val run = Session(task, 6)
        check(run.window(task, 1) == State.NEXT_MONTH)
        check(run.window(task, 1) == State.INCOMPATIBLE)
        check(run.completed == 2 && run.reads == schedule.open)
    }

    @Test fun newWindowDoesNotRestoreExhaustedResources() = runBlocking {
        val task = Task(1, "111111")
        val run = Session(task, 4)
        check(run.window(task, 1) == State.NEXT_MONTH)
        check(run.window(task, 1) == State.CONTROL)
        check(run.window(task, 1) == State.LIMIT && run.reads.size == 4)
    }

    @Test fun pauseDoesNotRefillTheSharedEnergyBudget() = runBlocking {
        val task = Task(1, "111111")
        val run = Session(task, 6)
        check(run.window(task, 1) == State.NEXT_MONTH)
        repeat(9) { run.energy.applyDamage(ErrorSeverity.MEDIUM) }
        check(run.window(task, 2) == State.STOPPED && run.reads.size == 2)
    }

    @Test fun revisionChangeInTheSameTaskInvalidatesBothMonths() = runBlocking {
        val task = Task(1, "111111")
        val run = Session(task, 6)
        check(run.window(task, 2) == State.CONTROL)
        task.revision++
        check(run.window(task, 1) == State.STOPPED && run.reads == schedule.open)
    }

    @Test fun anotherTaskOrHeatStopsBeforeSecondMonth() = runBlocking {
        val task = Task(1, "111111")
        for (next in listOf(Task(1, task.answers), Task(2, "000000"), task)) {
            val run = Session(task, 6)
            check(run.window(task, 1) == State.NEXT_MONTH)
            if (next === task) run.safety.zone.value = SafetyZone.CRITICAL
            check(run.window(next, 2) == State.STOPPED && run.reads.size == 2)
        }
    }
}
