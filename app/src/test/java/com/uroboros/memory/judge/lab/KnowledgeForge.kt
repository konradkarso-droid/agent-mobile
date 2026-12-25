package com.uroboros.memory.judge.lab

import com.uroboros.memory.judge.CourtTopics
import com.uroboros.memory.nav.ChoiceTrace
import com.uroboros.memory.Sticker
import com.uroboros.memory.judge.MemoryJudge
import com.uroboros.memory.judge.SieveDecision
import java.time.YearMonth

/** Один последовательный сеанс в памяти JVM. Смена весов, направления
 * или редакции исходных записей требует нового сеанса. Владелец модели
 * отвечает за отмену, сторожа и завершение сеанса. */
internal class KnowledgeForge(
    private val comparison: CourtComparison,
    private val model: String,
    private val llm: MemoryJudge.Llm,
    read: LayerReader? = null,
    shortcut: Boolean = true,
    private val selection: CourtTransfer.Rule? = CourtTransfer.Rule.CURRENT,
) {
    private val sieve = read?.let { ForgeSieve(comparison.direction, model, it, shortcut) }
    private val review = ForgeReview(comparison.shadow)
    private val records = mutableMapOf<Long, Sticker>()
    private data class Scope(val key: StreamKey, val month: YearMonth, val sameDay: Boolean)
    private data class Saved(val scope: Scope, val ticket: Ticket)
    private val completed = mutableMapOf<Pair<Long, Long>, Saved>()
    private var stopped = false
    val layers get() = sieve?.calls ?: 0
    val saved get() = sieve?.saved ?: 0
    var texts = 0
        private set
    private val counted = object : MemoryJudge.Llm {
        override suspend fun answer(system: String, request: String): String {
            texts++
            return llm.answer(system, request)
        }
    }

    /** Одна ветка диалога. Проверка не расходует сеанс и не создаёт вердикта. */
    fun checkDialogue(history: List<ChoiceTrace.Line>, author: String, question: String, answer: String,
                      group: Boolean): ChoiceTrace.Result? =
        if (stopped) null else ChoiceTrace.check(history, author, question, answer, group)

    enum class Stage { INVALID, OUTSIDE, DROP, STOP, UNREADABLE, READ }
    data class Ticket(
        val stage: Stage, val reason: String, val theme: CourtTopics.Theme? = null,
        val fast: SieveDecision? = null, val judgement: MemoryJudge.Judgement? = null,
        val inquiry: ForgeReview.Inquiry? = null, val first: ForgeReview.Report? = null,
        val repeated: Boolean = false,
    )

    data class Input(val a: Sticker, val b: Sticker, val key: StreamKey, val month: YearMonth,
                     val sameDay: Boolean = false)

    /** При ссылках с обеих сторон сначала спрашиваем об общей записи.
     * Ребро и его разворот считаются один раз. Через третью запись связи
     * не распространяются. Степень вершины никогда не голосует за спор. */
    suspend fun batch(inputs: List<Input>): List<Ticket> {
        val links = ForgeReview.Links()
        for ((a, b, key) in inputs) {
            if (a.id == b.id || !available(a) || !available(b)) continue
            links.add(a.id, b.id, key)
        }
        return inputs.map { item ->
            val (a, b, key) = item
            process(item, links.shared(a.id, b.id, key))
        }
    }

    private fun available(row: Sticker) = row.id > 0 && !row.reviewPending && row.rejectedAt == null

    private fun unavailable(row: Sticker) = !available(row) || records[row.id]?.let { it != row } == true

    private fun problem(case: RevisionCourt.Case) = when {
        stopped -> RevisionCourt.Gap.STOPPED
        (case.decisions + case.question).any { unavailable(it.row) } -> RevisionCourt.Gap.SOURCE
        else -> RevisionCourt.problem(case)
    }

    fun forecast(case: RevisionCourt.Case, visible: List<RevisionCourt.Line>?) =
        if (problem(case) != null) RevisionCourt.Forecast.UNKNOWN else RevisionCourt.forecast(case, visible)

    /** Отдельная проверка ответа по явной поправке. Не расходует сеанс
     * модели, не подменяет submit, не превращает пробел в одобрение. */
    fun checkReply(case: RevisionCourt.Case, answer: RevisionCourt.Line, replyTo: Long): RevisionCourt.Result {
        problem(case)?.let { return RevisionCourt.Result.open(it) }
        if (unavailable(answer.row)) return RevisionCourt.Result.open(RevisionCourt.Gap.SOURCE)
        return RevisionCourt.inspect(case, answer, replyTo)
    }

    suspend fun submit(
        a: Sticker, b: Sticker, key: StreamKey, month: YearMonth, sameDay: Boolean = false,
    ) = process(Input(a, b, key, month, sameDay), null)

    /** Сначала проверяем вход и очередь. Оригинальные фразы идут обеим
     * старым процедурам без подмешивания предыстории. При остановке или
     * исключении следующие задания уже не обращаются к модели. */
    private suspend fun process(input: Input, shared: Long?): Ticket {
        val (a, b, key, month, sameDay) = input
        if (stopped) return Ticket(Stage.STOP, "Сеанс уже остановлен.")
        if (a.id == b.id || !available(a) || !available(b))
            return Ticket(Stage.INVALID, "Нужны две разные доступные записи.")
        for (row in listOf(a, b)) {
            val old = records[row.id]
            require(old == null || old == row) { "Запись изменилась. Нужен новый сеанс." }
        }
        val pair = minOf(a.id, b.id) to maxOf(a.id, b.id)
        val scope = Scope(key, month, sameDay)
        completed[pair]?.let {
            require(it.scope == scope) { "Изменились условия пары. Нужен новый сеанс." }
            return it.ticket.copy(first = null, repeated = true)
        }
        val probe = comparison.compare(a.content, b.content, month, null, null)
        val theme = probe.theme ?: return Ticket(Stage.INVALID, checkNotNull(probe.stop))
        if (selection != null && selection !in CourtTransfer.rules(theme))
            return Ticket(Stage.OUTSIDE, "Пара вне выбранной очереди.", theme)
        val x = records.getOrPut(a.id) { a.copy() }
        val y = records.getOrPut(b.id) { b.copy() }
        stopped = true
        val fast = sieve?.decide(x, y)
        if (fast is SieveDecision.Stop) return Ticket(Stage.STOP, "Чтение слоя остановлено.", theme, fast)
        val ticket = if (fast is SieveDecision.Drop) {
            Ticket(Stage.DROP, "Две доли ниже порога.", theme, fast)
        } else {
            val judge = MemoryJudge.judge(counted, x.content, y.content)
            if (judge.verdict == MemoryJudge.Verdict.UNREADABLE) {
                Ticket(Stage.UNREADABLE, "Не удалось прочитать ответ.", theme, fast, judge)
            } else {
                val votes = "${judge.forward}${judge.backward}"
                val inquiry = review.open(x, y, votes, month, sameDay, key, shared)
                Ticket(Stage.READ, "Получены обе цифры.", theme, fast, judge, inquiry, inquiry?.next())
            }
        }
        completed[pair] = Saved(scope, ticket)
        stopped = false
        return ticket
    }
}
