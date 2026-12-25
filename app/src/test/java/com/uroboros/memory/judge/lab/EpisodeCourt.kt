package com.uroboros.memory.judge.lab

import com.uroboros.memory.SourceKind
import com.uroboros.memory.Sticker
import com.uroboros.memory.judge.lab.CourtBoards.Stop
import com.uroboros.memory.judge.lab.IndirectCourt.Claim
import com.uroboros.memory.judge.lab.IndirectCourt.Row
import com.uroboros.memory.judge.lab.IndirectCourt.Scope
import com.uroboros.memory.nav.Episodes
import com.uroboros.memory.nav.ForeignSpeech
import com.uroboros.memory.nav.LemmaDictionary
import com.uroboros.util.TextFold

/**
 * Один пронумерованный случай на стенде. Ссылки на сообщения, границы ленты
 * и номера первоисточников предоставляет журнал опыта. Из слов «проверил»
 * нельзя восстановить независимость проверки. Результат не записывается в память.
 */
internal class EpisodeCourt(words: LemmaDictionary) {
    data class Turn(val key: StreamKey, val row: Sticker, val replyTo: Long? = null,
                    val origin: Long? = null, val closedBefore: Boolean = false)
    enum class State(val message: String) {
        INVALID("Неполная история или нарушен порядок"),
        NO_ANCHOR("Не указан номер события"),
        WAIT("Недостаёт условия или факта"),
        UNBOUND("Нет однозначной связи с событием"),
        UNREADABLE("Не удалось разобрать связанную реплику"),
        OVERLAP("Первоначальные свидетельства зависимы"),
        STALE("Поправка без действующего адресата"),
        SUSPENDED("Поправка ждёт отдельной проверки"),
        CONTESTED("Показания расходятся, пересмотр не завершён"),
        CLOSED("Разговор завершён"),
        UNKNOWN("Условие не определяет результат"),
        VETO("Утверждения несовместимы при данном условии"),
        FIT("Отдельный факт согласуется с прогнозом"),
    }
    enum class Control { ONE, TWO }
    enum class Change { PROPOSED, REPLACED, RESTORED }
    data class Receipt(val at: Long, val state: State, val basis: List<Int> = emptyList(),
                       val change: Change? = null, val target: Long? = null)
    private data class Item(val row: Row, val edge: Pair<Claim, Claim>?, val fact: Claim?) {
        val keys get() = edge?.let { setOf(it.first.key, it.second.key) } ?: setOf(checkNotNull(fact).key)
        fun same(other: Item) = edge == other.edge && fact == other.fact
    }
    private data class Pending(val previous: Item, val proposal: Item, val vote: Change? = null)

    private val court = IndirectCourt(words)
    private val label = Regex("""(испытание|опыт|заказ|сборка|рейс) №([1-9][0-9]{0,8})(?:[.:] | — |[.]$)(.*)""")
    private val update = Regex("""(?:поправка|исправляю|я ошибся|я ошиблась)[.,:] (.+)""")
    private val verify = Regex("""(?:проверка|проверил отдельно|проверила отдельно)[.,:] (.+)""")

    private fun item(id: Long, text: String, scope: Scope): Item? {
        if (!ForeignSpeech.allOwn(text)) return null
        val edge = court.implication(text)
        val fact = if (edge == null) court.claim(text) ?: return null else null
        return Item(Row(id.toInt(), text, scope), edge, fact)
    }

    private fun result(active: List<Item>): State {
        val facts = active.filter { it.fact != null }
        val rules = active.filter { it.edge != null }
        if (facts.size > 2 || rules.size > 2) return State.UNBOUND
        if (facts.size < 2 || rules.isEmpty()) return State.WAIT
        // Порядок условий следует из совпадения промежуточного звена.
        // Контрольный факт в выборе порядка не участвует.
        val chain = if (rules.size == 2 && rules[1].edge!!.second == rules[0].edge!!.first)
            rules.reversed() else rules
        return when (court.examine(chain.map { it.row }, facts.first().row, facts.last().row)) {
            Stop.VETO -> State.VETO
            Stop.FIT -> State.FIT
            else -> State.UNKNOWN
        }
    }

    /** Первая строка задаёт событие. Держим историю снимков, чтобы нельзя
     * было исправить показания задним числом при поступлении новой строки. */
    fun replay(turns: List<Turn>, complete: Boolean, control: Control = Control.ONE): List<Receipt> {
        // Объявленные пределы стенда для одного пакета, без подбора по результату.
        val invalid = listOf(Receipt(0, State.INVALID))
        if (!complete || turns.size !in 1..128) return invalid
        val first = turns.first()
        val key = first.key
        val seen = mutableSetOf<Long>()
        val links = mutableSetOf<Long>()
        val origins = mutableSetOf<Long>()
        val active = mutableListOf<Item>()
        val log = mutableListOf<Receipt>()
        var event: String? = null
        var pending: Pending? = null
        var resolved: Pair<Long, Item>? = null
        var last: Long? = null
        for (turn in turns) {
            val row = turn.row
            val id = row.id
            if (turn.key.conversation != key.conversation || turn.key.topic != key.topic) continue
            fun end(state: State) = log + Receipt(id, state)
            if (id !in 1..Int.MAX_VALUE.toLong() || row.createdAt <= (last ?: 0L) ||
                row.content.length !in 1..512 || !seen.add(id)) return end(State.INVALID)
            if (last != null && Episodes.startsNew(last, row.createdAt, turn.closedBefore)) return end(State.CLOSED)
            last = row.createdAt
            if (turn.key != key) continue
            val text = TextFold.fold(row.content.trim())
            val m = label.matchEntire(text)?.groupValues
            val name = m?.let { it[1] + " " + it[2] }
            if (turn === first) event = name ?: return end(State.NO_ANCHOR)
            val linked = turn.replyTo in links
            if (name != null && name != event) {
                if (linked) return end(State.UNBOUND)
                continue
            }
            if (name == null && !linked) {
                // У неподписанной поправки нет адресата. Не оставляем
                // прежнее решение действующим по умолчанию.
                if (turn.replyTo == null && (update.matches(text) || text == "отзываю."))
                    return end(State.STALE)
                continue
            }
            if (turn.replyTo != null && !linked) return end(State.UNBOUND)
            if (row.speaker != key.author || row.source != SourceKind.USER_STATED.name ||
                row.rejectedAt != null || row.reviewPending) return end(State.UNREADABLE)
            val scope = Scope(key.author, key.conversation, checkNotNull(event))
            val body = m?.get(3) ?: text
            links.add(id)
            if (body.isEmpty() && turn === first) {
                log.add(Receipt(id, State.WAIT))
                continue
            }
            val change = update.matchEntire(body)
            val review = verify.matchEntire(body)
            val value = item(id, (change ?: review)?.groupValues?.get(1) ?: body, scope)
                ?: return end(State.UNREADABLE)
            val source = turn.origin
            val fresh = source != null && source > 0 && origins.add(source)
            val old = pending
            when {
                change != null -> {
                    val target = active.singleOrNull { it.row.id.toLong() == turn.replyTo }
                        ?: return end(State.STALE)
                    if (source == null || source <= 0) return end(State.OVERLAP)
                    if (old != null || target.keys != value.keys || target.same(value)) return end(State.STALE)
                    pending = Pending(target, value)
                    log.add(Receipt(id, State.SUSPENDED, change = Change.PROPOSED, target = turn.replyTo))
                }
                review != null -> {
                    if (old == null) {
                        val finished = resolved?.takeIf { it.first == turn.replyTo } ?: return end(State.STALE)
                        // Дополнительное подтверждение не открывает пересмотр
                        // заново. Новое расхождение нельзя молча проигнорировать.
                        if (fresh && !finished.second.same(value)) return end(State.CONTESTED)
                        continue
                    }
                    if (turn.replyTo != old.proposal.row.id.toLong()) return end(State.STALE)
                    if (!fresh) {
                        log.add(Receipt(id, State.SUSPENDED, target = turn.replyTo))
                        continue
                    }
                    val outcome = when {
                        value.same(old.proposal) -> Change.REPLACED
                        value.same(old.previous) -> Change.RESTORED
                        else -> return end(State.CONTESTED)
                    }
                    if (control == Control.TWO) {
                        if (old.vote == null) {
                            pending = old.copy(vote = outcome)
                            log.add(Receipt(id, State.SUSPENDED, target = turn.replyTo))
                            continue
                        }
                        if (old.vote != outcome) return end(State.CONTESTED)
                    }
                    // Контроль сверяет поправку. Он не становится ещё одним
                    // краем цепочки и не даёт нового учебного примера.
                    val index = active.indexOf(old.previous)
                    if (outcome == Change.REPLACED) active[index] = old.proposal
                    resolved = old.proposal.row.id.toLong() to active[index]
                    pending = null
                    log.add(Receipt(id, result(active), active.map { it.row.id }, outcome, turn.replyTo))
                }
                else -> {
                    if (!fresh) return end(State.OVERLAP)
                    if (active.any { it.keys == value.keys }) return end(State.UNBOUND)
                    active.add(value)
                    if (active.size > 4) return end(State.UNBOUND)
                    log.add(if (old != null) Receipt(id, State.SUSPENDED)
                        else Receipt(id, result(active), active.map { it.row.id }))
                }
            }
        }
        return log
    }
}
