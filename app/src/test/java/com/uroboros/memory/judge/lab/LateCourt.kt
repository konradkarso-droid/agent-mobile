package com.uroboros.memory.judge.lab

import com.uroboros.memory.SourceKind
import com.uroboros.memory.judge.MemoryJudge
import com.uroboros.memory.judge.lab.CourtBoards.Fact
import com.uroboros.memory.judge.lab.CourtBoards.Stop
import com.uroboros.memory.judge.lab.ForgeReview.Check
import com.uroboros.memory.judge.lab.KnowledgeForge.Stage
import com.uroboros.util.TextFold
import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Locale

/** Один хронологический повтор на стенде. Номера ходов общие, возрастают.
 * Ключ и корень источника известны из сценария. По сходству текста чужая
 * реплика не становится новым свидетельством. Двигателя и записи в базу нет. */
internal class LateCourt(private val shadow: ShadowCourt? = null) {
    enum class Cause(val axis: Check, val label: String) {
        PERSON(Check.WHO, "разные участники"),
        PERIOD(Check.WHEN, "разные периоды"),
        OBJECT(Check.WHAT, "разные предметы"),
        CONFLICT(Check.CLAIM, "явное противоречие"),
    }

    /** Первая граница, на которой разошлись наблюдения. При пропуске
     * входа нельзя приписать промах модели, которая пары не видела. */
    enum class Finding { QUEUE, SIEVE, MISSED, FALSE_ALARM, AGREES }
    enum class Step { WAIT, CHECK_LOCALLY, NEED_CONTROL, ABSTAIN, VERIFIED }

    data class Snapshot(
        val pair: Long, val first: Cause, val next: Cause?, val step: Step,
        val remaining: Int, val cause: Cause? = null, val finding: Finding? = null,
        val learned: Boolean = false,
    )

    /** Нормализованные координаты двух независимых наблюдений для одной
     * операции. Период задаётся явно. Дата сообщения его не заменяет. */
    data class Observation(val actor: String, val period: String, val subject: String, val yes: Boolean) {
        fun compare(other: Observation): Cause? {
            if (yes == other.yes) return null
            val different = mutableListOf<Cause>()
            for ((x, y, cause) in listOf(Triple(actor, other.actor, Cause.PERSON),
                Triple(period, other.period, Cause.PERIOD), Triple(subject, other.subject, Cause.OBJECT))) {
                if (x.isBlank() || y.isBlank()) return null
                if (x != y) different.add(cause)
            }
            return if (different.isEmpty()) Cause.CONFLICT else different.singleOrNull()
        }
    }

    private data class Signal(val cause: Cause, val yes: Boolean = true)
    private data class Target(val key: StreamKey, val id: Long)

    private val priority = ForgeReview.Priority()
    private val axes = Cause.entries.map { it.axis }
    // Одно основное объяснение или неизвестное. Если появились две
    // разные причины, единственное объяснение принимать нельзя.
    private val versions = (axes.indices.toList() + -1).map { i ->
        val bits = axes.indices.joinToString("") { if (i == it) "1" else "0" }
        CourtBoards.Version(if (i < 0) "другое" else Cause.entries[i].label, bits + bits)
    }

    private inner class Case(val leftId: Long, val id: Long, key: StreamKey, val stage: Stage, val dispute: Boolean,
                             val weekday: String?, val calendar: ShadowCourt.Schedule?) {
        val dates = mutableMapOf<Int, Fact>()
        var boundary = false
        val turn = priority.Turn(key, axes)
        val facts = mutableListOf<Fact>()
        var control: Fact? = null
        var hint = false
        var snapshot = assess()

        fun abstain(): Snapshot {
            turn.veto()
            return Snapshot(id, Cause.entries[turn.order.first()], null, Step.ABSTAIN, 0)
        }

        /** Только для сценария с известными месяцами. Для независимой сверки
         * используем по одной закрытой дате из каждого месяца. Отсутствие
         * записи или другая суббота не означают, что работы не было. */
        fun assessDates(): Snapshot {
            val s = calendar ?: return assess()
            if (!boundary || dates.size < 2) return assess()
            if (dates.any { (i, fact) -> fact.yes != (s.dates[i].month == s.dates.first().month) })
                return abstain()
            control = Fact(axes.size + Cause.PERIOD.ordinal, true, dates.values.joinToString { it.source })
            return assess()
        }

        fun assess(): Snapshot {
            val result = CourtBoards.examine(versions, turn.order, facts, listOfNotNull(control))
            val first = Cause.entries[turn.order.first()]
            fun state(step: Step, next: Cause? = null) = Snapshot(id, first, next, step, result.remaining.size)
            return when (result.stop) {
                Stop.QUESTION -> {
                    val next = Cause.entries[checkNotNull(result.question)]
                    // Слабая зацепка выбирает только следующую локальную проверку.
                    val time = hint && facts.none { it.probe == Cause.PERIOD.ordinal }
                    if (facts.isEmpty() && !hint) state(Step.WAIT, next)
                    else state(Step.CHECK_LOCALLY, if (time) Cause.PERIOD else next)
                }
                Stop.NO_CONTROL -> state(Step.NEED_CONTROL)
                Stop.FIT -> {
                    val cause = Cause.entries.single { it.label == result.remaining.single() }
                    val finding = when {
                        cause != Cause.CONFLICT -> if (dispute) Finding.FALSE_ALARM else Finding.AGREES
                        stage == Stage.OUTSIDE -> Finding.QUEUE
                        stage == Stage.DROP -> Finding.SIEVE
                        !dispute -> Finding.MISSED
                        else -> Finding.AGREES
                    }
                    // Даже две разные пары с общим основанием дают только один голос.
                    val fresh = leftId !in credited && id !in credited
                    credited.add(leftId)
                    credited.add(id)
                    val learned = fresh && turn.verified(cause.axis, startedEmpty = true)
                    state(Step.VERIFIED).copy(cause = cause, finding = finding, learned = learned)
                }
                else -> abstain()
            }
        }
    }

    private var last = 0L
    private val index = mutableMapOf<Target, MutableList<Case>>()
    private val schedules = mutableMapOf<StreamKey, MutableList<Case>>()
    private val credited = mutableSetOf<Long>()

    private fun advance(at: Long) {
        require(at > last) { "Повтор или нарушение хронологии" }
        last = at
    }

    /** Регистрируем и пары, на которых суд вообще не дошёл до чтения.
     * Пара подаётся при появлении второй записи. Разворот не новое дело. */
    fun watch(key: StreamKey, a: Long, b: Long, left: String, right: String,
              ticket: KnowledgeForge.Ticket, beginning: YearMonth? = null): Snapshot? {
        if (ticket.repeated) return null
        require(a in 1 until b && (a > last || Target(key, a) in index))
        advance(b)
        if (ticket.stage !in setOf(Stage.OUTSIDE, Stage.DROP, Stage.READ)) return null
        if (ticket.stage == Stage.READ && ticket.judgement?.verdict !in
            setOf(MemoryJudge.Verdict.DISPUTE, MemoryJudge.Verdict.NO_DISPUTE)) return null
        val rows = index.getOrPut(Target(key, b)) { mutableListOf() }
        val others = index.getOrPut(Target(key, a)) { mutableListOf() }
        val x = shift.matchEntire(normal(left))?.groupValues
        val y = shift.matchEntire(normal(right))?.groupValues
        val day = if (x != null && y != null && x[1] != y[1] && x[2] == y[2]) x[2] else null
        // Начало периода задаёт стенд только для пары записей автора
        // на экране. Не создаём подходящий голос судьи ради расписания.
        val vote = ticket.judgement
        val schedule = if (beginning != null && day != null && vote != null) {
            shadow?.read(CourtStudy.row(a, left), CourtStudy.row(b, right),
                "${vote.forward}${vote.backward}", beginning)?.schedule
        } else null
        val item = Case(a, b, key, ticket.stage, vote?.verdict == MemoryJudge.Verdict.DISPUTE, day, schedule)
        rows.add(item)
        others.add(item)
        if (day != null) schedules.getOrPut(key) { mutableListOf() }.add(item)
        return item.snapshot
    }

    private fun normal(text: String) = TextFold.fold(text.trim()).removeSuffix(".")
    private val day = "(понедельникам|вторникам|средам|четвергам|пятницам|субботам|воскресеньям)"
    private val shift = Regex("я (не )?работаю по $day")
    private val month = "(января|февраля|марта|апреля|мая|июня|июля|августа|сентября|октября|ноября|декабря)"
    private val changed = Regex("до $month я работал[а]? по $day, (?:а )?с $month (?:уже )?не работаю")
    private val clue = Regex("с $month у меня пятидневка")

    private fun parse(text: String): Signal? = when (text) {
        "это были разные люди", "первая запись про меня, вторая про тебя" -> Signal(Cause.PERSON)
        "речь об одном человеке" -> Signal(Cause.PERSON, false)
        "это было в разное время", "эти записи относятся к разным дням" -> Signal(Cause.PERIOD)
        "это было в один и тот же момент" -> Signal(Cause.PERIOD, false)
        "это разные предметы", "речь о разных документах" -> Signal(Cause.OBJECT)
        "это один и тот же предмет" -> Signal(Cause.OBJECT, false)
        "первая запись ошибочна, вторая верна", "я ошибся в первой записи и исправил ее во второй" ->
            Signal(Cause.CONFLICT)
        else -> null
    }

    /** Корень — номер исходного наблюдения, сохранённый доверенным
     * поставщиком при пересказе. В зачёт идут только первичные сообщения.
     * Пауза, цитата и пересказ под новым номером не подтверждают прогноз. */
    fun hear(at: Long, key: StreamKey, replyTo: Long?, text: String, origin: Long?,
             source: SourceKind = SourceKind.USER_STATED): Snapshot? {
        advance(at)
        if (source != SourceKind.USER_STATED || origin != at || text.length !in 1..512) return null
        val body = normal(text)
        val switch = changed.matchEntire(body)?.groupValues
        val item = if (replyTo != null) index[Target(key, replyTo)]?.singleOrNull()
            else schedules[key]?.singleOrNull { switch == null || it.weekday == switch[2] }
        if (item == null || item.closed()) return null
        val calendar = item.calendar
        if (calendar != null) {
            val held = shadow?.evidence(calendar, CourtStudy.row(at, text), control = true)
            if (held != null) {
                val previous = item.dates[held.probe]
                if (previous?.yes == held.yes) return null
                item.dates[held.probe] = held
                item.snapshot = if (previous != null) item.abstain() else item.assessDates()
                return item.snapshot
            }
        }
        val signal = when {
            item.weekday != null && clue.matches(body) -> {
                item.hint = true
                item.snapshot = item.assess()
                return item.snapshot
            }
            switch != null && switch[2] == item.weekday && switch[1] == switch[3] -> {
                if (calendar != null) {
                    val second = calendar.dates[1].month.getDisplayName(TextStyle.FULL, Locale("ru"))
                    if (second != switch[1]) return null
                    item.boundary = true
                }
                Signal(Cause.PERIOD)
            }
            replyTo != null -> parse(body)
            else -> null
        } ?: return null
        val repeated = item.facts.any { it.probe == signal.cause.ordinal && it.yes == signal.yes }
        if (repeated && switch == null) return null
        if (!repeated) item.facts.add(Fact(signal.cause.ordinal, signal.yes, origin.toString()))
        item.snapshot = item.assessDates()
        return item.snapshot
    }

    /** Контроль приходит отдельным событием. Доскам разрешено сверяться
     * с ним лишь после открытого отбора. Ответ не угадываем из паузы. */
    fun verify(at: Long, key: StreamKey, replyTo: Long, origin: Long?,
               left: Observation, right: Observation): Snapshot? {
        advance(at)
        val item = index[Target(key, replyTo)]?.singleOrNull() ?: return null
        if (item.calendar != null || item.closed() || item.control != null || origin != at) return null
        val cause = left.compare(right) ?: return null
        item.control = Fact(axes.size + cause.ordinal, true, origin.toString())
        item.snapshot = item.assess()
        return item.snapshot
    }

    private fun Case.closed() = snapshot.step in setOf(Step.VERIFIED, Step.ABSTAIN)
}
