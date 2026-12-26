package com.uroboros.will

import com.uroboros.memory.ConfidenceLevel
import com.uroboros.memory.SourceKind
import com.uroboros.memory.Sticker
import com.uroboros.memory.judge.lab.CourtBoards.Fact
import com.uroboros.memory.judge.lab.CourtBoards.Stop
import com.uroboros.memory.judge.lab.DissentBoard
import com.uroboros.memory.judge.lab.ExpectedDay
import com.uroboros.memory.judge.lab.ShadowCourt
import com.uroboros.memory.nav.PersonKey
import com.uroboros.safety.SafetyZoneSource

/** Стенд, одна спорная дата. Разговор с владельцем на экране может дать
 * повод проверить журнал. Даже точная фраза с новым номером не доказывает
 * независимость источника. Происхождение первичного следа задаёт стенд. */
internal class ReviewStep private constructor(
    private val court: ShadowCourt,
    private val loop: ExpectedDay,
    private val board: DissentBoard,
    private val witness: Sticker,
) {
    enum class Signal { OUTSIDE, REPEATED, AGREES, OBJECTS }
    private val prepared = board.next()
    private var consumed = false

    companion object {
        private fun eligible(row: Sticker) = row.id > 0 && row.basedOnId == null &&
            row.source == SourceKind.USER_STATED.name && row.confidence == ConfidenceLevel.OBSERVED.name &&
            row.speaker == null && row.addressRing == null && row.chat == null && row.place == null

        fun prepare(court: ShadowCourt, loop: ExpectedDay, row: Sticker, origin: String,
                    control: List<Fact>): ReviewStep? {
            val s = loop.schedule
            if (s.subject != PersonKey.OWNER || !eligible(row)) return null
            val fact = court.evidence(s, row) ?: return null
            val board = DissentBoard.open(loop, mapOf(fact to origin)) ?: return null
            if (!board.screen(control)) return null
            return ReviewStep(court, loop, board, row.copy())
        }
    }

    fun inspect(row: Sticker): Signal {
        val ask = board.next() ?: return Signal.OUTSIDE
        if (!eligible(row) || row.createdAt <= witness.createdAt || row.id == witness.id) return Signal.OUTSIDE
        val s = loop.schedule
        val fact = court.evidence(s, row) ?: return Signal.OUTSIDE
        if (s.dates[fact.probe] != ask.date) return Signal.OUTSIDE
        return when {
            row.content == witness.content -> Signal.REPEATED
            fact.yes == ask.alternative -> Signal.OBJECTS
            else -> Signal.AGREES
        }
    }

    fun receive(trace: DissentBoard.Trace) = board.receive(loop.schedule, trace)
    fun verdict() = board.verdict()

    // Только один синхронный источник на стенде. Сверяем вопрос ещё раз
    // после обработки входящей реплики и до чтения журнала. После возврата
    // движка перепроверяем итог на случай поправки при последнем опросе.
    suspend fun run(
        safety: SafetyZoneSource, pending: PendingQuerySource, handler: QueryHandler<Unit>,
        budget: PromptBudgetGate<Unit>, read: (DissentBoard.Opinion) -> DissentBoard.Trace?,
    ): Result {
        check(!consumed) { "Шаг уже рассмотрен" }
        consumed = true
        var reads = 0
        val engine = ToteEngine<Unit>(
            test = {
                val status = verdict()
                val ok = status == Stop.FIT
                StepOutcome(ok, ok, status.name, awaitingFirstAttempt = reads == 0 && status == Stop.QUESTION)
            },
            operate = { _, _ ->
                if (prepared != null && board.next() == prepared) {
                    reads++
                    read(prepared)?.let(::receive)
                }
                Unit
            },
            watchdog = safety, pendingQuerySource = pending, queryHandler = handler,
            promptBudgetGate = budget, maxIterations = 1, verifyLastOperation = true,
        )
        val result = engine.run(Unit, "Проверка спорной даты")
        return Result(result, verdict(), reads)
    }

    data class Result(val cycle: ToteResult<Unit>, val status: Stop, val reads: Int) {
        val confirmed get() = cycle is ToteResult.Success && status == Stop.FIT
    }
}
