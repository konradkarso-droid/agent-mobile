package com.uroboros.memory.judge.lab

import com.uroboros.memory.judge.lab.AdvanceQueue.Mode
import com.uroboros.memory.judge.lab.AdvanceQueue.PairId
import com.uroboros.memory.judge.lab.ContextQueue.Scope

/** Независимые продолжения одного окна. Перебираем место поправки,
 * включая обе пары вне очереди. Правильность вердиктов здесь не измеряется. */
internal class ContextChange(private val cases: List<ForgeCases.Case>, private val ground: PairGround) {
    private val confirmed = Scope(true, true)
    private val changes = listOf(Scope(null, true), Scope(false, true), Scope(true, null), Scope(true, false))
    private var windows = 0
    private var revisions = 0
    private var changed = 0
    private var outside = 0
    private var restoredOutside = 0
    private var missed = 0
    private var initial = 0
    private var fresh = 0
    private var resumed = 0
    private var restored = 0
    private var delayedReads = 0

    private fun read(id: Long, context: Scope): PairGround.Basis? {
        val i = id.toInt() - 1
        val key = StreamKey("автор", "диалог", "событие $i")
        fun line(text: String) = PredicateStudy.Line(text, key, "адресат")
        val pair = cases[i]
        return ground.predict(line(pair.a), line(pair.b), context.sameMoment, context.sameObject)
    }

    private fun queue(rows: List<PairId>) = ContextQueue(rows, {
        val pair = cases[it.toInt() - 1]
        ProbeOrder.compatible(pair.a, pair.b)
    }) { read(it, confirmed) != null }

    fun measure(rows: List<PairId>) {
        val blind = rows.map { it.copy(basis = null) }
        val original = rows.take(2).map { it.id }
        val start = rows.associate { it.id to confirmed }
        // Полная сверка не видит сохранённых признаков и не пользуется фильтром формы.
        fun oracle(scope: Map<Long, Scope>): List<Long> {
            val window = AdvanceQueue.Window(AdvanceQueue.forecast(emptyList(), Mode.EVIDENCE))
            for (row in blind) window.offer(row.copy(basis = read(row.id, scope.getValue(row.id))))
            return window.finish().rows.map { it.id }
        }
        val before = oracle(start)
        windows++
        for (row in blind) for (change in changes) {
            val live = queue(blind)
            val first = live.choose(start)
            check(first.ids == before)
            val next = start + (row.id to change)
            val revised = live.choose(next)
            val back = live.choose(start)
            val delayed = queue(blind)
            val cold = delayed.choose(next)
            // Первое подтверждение после неизвестности, без сохранённого
            // разбора из начального прохода с полными данными.
            val late = delayed.choose(start)
            check(late.ids == before && late.reads <= first.reads)
            val target = oracle(next)
            check(revised.ids == target && cold.ids == target && back.ids == before)
            check(revised.reads <= cold.reads && back.reads == 0)
            revisions++
            initial += first.reads
            fresh += cold.reads
            resumed += revised.reads
            restored += back.reads
            delayedReads += late.reads
            if (before != target) {
                changed++
                if (row.id !in before) outside++
                if (row.id !in target) restoredOutside++
            }
            // Простая отмена брони без повторного выбора претендента.
            val cancelled = if (before != original && row.id == before.last()) original else before
            if (cancelled != target) missed++
        }
    }

    fun report() = "Контекст · окон $windows · поправок $revisions · смен выбора $changed · " +
        "вне выбора при снятии $outside · при подтверждении $restoredOutside · после простой отмены осталось $missed\n" +
        "Разборов в независимых ветвях · до $initial · заново $fresh · " +
        "с повторным использованием $resumed · при восстановлении $restored · при первом подтверждении $delayedReads\n"
}
