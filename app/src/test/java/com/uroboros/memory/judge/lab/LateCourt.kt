package com.uroboros.memory.judge.lab

import com.uroboros.memory.SourceKind
import com.uroboros.memory.judge.MemoryJudge
import com.uroboros.memory.judge.lab.CourtBoards.Fact
import com.uroboros.memory.judge.lab.CourtBoards.Stop
import com.uroboros.memory.judge.lab.ForgeReview.Check
import com.uroboros.memory.judge.lab.KnowledgeForge.Stage
import com.uroboros.memory.judge.lab.LessonLog.Begin
import com.uroboros.memory.judge.lab.LessonLog.Evidence
import com.uroboros.memory.judge.lab.LessonLog.Kind
import com.uroboros.util.TextFold
import java.nio.file.Path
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

    enum class Review { SUSPENDED, RESTORED, REPLACED }

    data class Snapshot(
        val pair: Long, val first: Cause, val next: Cause?, val step: Step,
        val remaining: Int, val cause: Cause? = null, val finding: Finding? = null,
        val learned: Boolean = false,
        val causes: Set<Cause> = cause?.let { setOf(it) }.orEmpty(),
        val review: Review? = null, val previous: Set<Cause> = emptySet(),
        val affected: List<Long> = emptyList(),
    )

    /** Нормализованные координаты двух независимых наблюдений для одной
     * операции. Период задаётся явно. Дата сообщения его не заменяет. */
    data class Observation(val actor: String, val period: String, val subject: String, val yes: Boolean) {
        fun compare(other: Observation): Cause? = differences(other)?.singleOrNull()
        fun differences(other: Observation): Set<Cause>? {
            if (yes == other.yes) return null
            val different = mutableSetOf<Cause>()
            for ((x, y, cause) in listOf(Triple(actor, other.actor, Cause.PERSON),
                Triple(period, other.period, Cause.PERIOD), Triple(subject, other.subject, Cause.OBJECT))) {
                if (x.isBlank() || y.isBlank()) return null
                if (x != y) different.add(cause)
            }
            return different.ifEmpty { setOf(Cause.CONFLICT) }
        }
    }

    private data class Signal(val cause: Cause, val yes: Boolean = true)
    private data class Target(val key: String, val id: Long)
    private val log = LessonLog()
    private val histories = mutableMapOf<String, LessonHistory<Cause>>()
    private val axes = Cause.entries.map { it.axis }
    // Одно основное объяснение или неизвестное. Если появились две
    // разные причины, единственное объяснение принимать нельзя.
    private val versions = (axes.indices.toList() + -1).map { i ->
        val bits = axes.indices.joinToString("") { if (i == it) "1" else "0" }
        CourtBoards.Version(if (i < 0) "другое" else Cause.entries[i].label, bits + bits)
    }

    private inner class Case(val start: Begin, val history: LessonHistory<Cause>, val weekday: String?,
                             val calendar: ShadowCourt.Schedule?) {
        val id = start.at
        val order = history.open(id)
        var fresh = false
        var proposal: Set<Cause>? = null
        var compound: Set<Cause>? = null
        val dates = mutableMapOf<Int, Fact>()
        var boundary = false
        val facts = mutableListOf<Fact>()
        var control: Fact? = null
        var hint = false
        var snapshot = assess()

        fun abstain(): Snapshot {
            history.veto(id)
            return Snapshot(id, Cause.entries[order.first()], null, Step.ABSTAIN, 0)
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
            val result = CourtBoards.examine(versions, order, facts, listOfNotNull(control))
            val first = Cause.entries[order.first()]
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
                    finish(setOf(cause))
                }
                else -> abstain()
            }
        }

        private fun result(causes: Set<Cause>, learned: Boolean): Snapshot {
            val finding = when {
                Cause.CONFLICT !in causes -> if (start.alarm) Finding.FALSE_ALARM else Finding.AGREES
                start.stage == Stage.OUTSIDE -> Finding.QUEUE
                start.stage == Stage.DROP -> Finding.SIEVE
                !start.alarm -> Finding.MISSED
                else -> Finding.AGREES
            }
            return Snapshot(id, Cause.entries[order.first()], null, Step.VERIFIED, 1,
                causes.singleOrNull(), finding, learned, causes)
        }

        private fun finish(causes: Set<Cause>): Snapshot {
            // Даже две разные пары с общим основанием дают только один голос.
            fresh = start.left !in credited && id !in credited
            credited.add(start.left)
            credited.add(id)
            val axis = causes.singleOrNull()?.takeIf { fresh }
            return result(causes, history.finish(id, axis))
        }

        /** При расхождении изымаем поддержку. Нужен отдельный контроль
         * после поправки. Один и тот же контроль не открывает и не закрывает
         * пересмотр. Исходная квитанция и уже заданные вопросы неизменны. */
        private fun reconsider(e: Evidence): Snapshot? {
            val pending = snapshot.review == Review.SUSPENDED
            val old = if (pending) snapshot.previous else snapshot.causes
            val offered = when (e.kind) {
                Kind.YES -> causes(e.value).takeUnless { it == old } ?: return null
                Kind.NO -> {
                    val denied = Cause.entries[e.value]
                    if (denied !in old && denied !in proposal.orEmpty()) return null
                    if (pending && denied !in proposal.orEmpty()) return null
                    emptySet()
                }
                Kind.DATE -> if (old == setOf(Cause.PERIOD) &&
                    dates[e.value / 2]?.yes == (e.value % 2 == 0)) emptySet() else return null
                Kind.CONTROL -> {
                    val checked = causes(e.value)
                    if (!pending) {
                        if (old == checked) return null
                        emptySet()
                    } else {
                        if (checked != old && checked != proposal) return null
                        val changed = checked != old
                        val axis = checked.singleOrNull()?.takeIf { fresh }
                        val affected = history.resolve(id, changed, axis)
                        proposal = null
                        return result(checked, changed && axis != null && axis != Cause.CONFLICT)
                            .copy(review = if (changed) Review.REPLACED else Review.RESTORED,
                                previous = old, affected = affected)
                    }
                }
                else -> return null
            }
            if (pending && (proposal == offered || offered.isEmpty() && e.kind != Kind.NO)) return null
            proposal = offered
            return Snapshot(id, snapshot.first, null, Step.NEED_CONTROL, 0,
                review = Review.SUSPENDED, previous = old, causes = offered,
                affected = if (pending) emptyList() else history.suspendLesson(id))
        }

        fun accept(e: Evidence): Snapshot? {
            if (snapshot.step == Step.ABSTAIN) return null
            if (snapshot.step == Step.VERIFIED || snapshot.review == Review.SUSPENDED) return reconsider(e)
            when (e.kind) {
                Kind.HINT -> {
                    if (hint) return null
                    hint = true
                }
                Kind.DATE -> {
                    val fact = Fact(e.value / 2, e.value % 2 == 1, e.at.toString())
                    val previous = dates[fact.probe]
                    if (previous?.yes == fact.yes) return null
                    if (previous != null) return abstain()
                    dates[fact.probe] = fact
                }
                Kind.CONTROL -> {
                    if (calendar != null || control != null) return null
                    val checked = causes(e.value)
                    compound?.let { return if (checked == it) finish(it) else abstain() }
                    val cause = checked.singleOrNull() ?: return null
                    control = Fact(axes.size + cause.ordinal, true, e.at.toString())
                }
                Kind.YES, Kind.NO, Kind.BOUNDARY -> {
                    val yes = e.kind != Kind.NO
                    val values = when (e.kind) {
                        Kind.BOUNDARY -> setOf(Cause.PERIOD)
                        Kind.NO -> setOf(Cause.entries[e.value])
                        else -> causes(e.value)
                    }
                    // Не втискиваем несколько одновременных причин в одну
                    // ось. Принимаем только явно названный и сверенный набор.
                    if (values.size > 1 || compound != null) {
                        if (calendar != null || compound == values) return null
                        if (facts.isNotEmpty() || control != null || compound != null) return abstain()
                        compound = values
                        return snapshot.copy(step = Step.NEED_CONTROL, next = null, remaining = 1)
                    }
                    val cause = values.single()
                    val repeated = facts.any { it.probe == cause.ordinal && it.yes == yes }
                    if (repeated && (e.kind != Kind.BOUNDARY || boundary)) return null
                    if (e.kind == Kind.BOUNDARY) boundary = true
                    if (!repeated) facts.add(Fact(cause.ordinal, yes, e.at.toString()))
                }
            }
            return assessDates()
        }
    }

    private fun mask(values: Set<Cause>) = values.sumOf { 1 shl it.ordinal }
    private fun causes(mask: Int): Set<Cause> {
        val values = Cause.entries.filter { mask and (1 shl it.ordinal) != 0 }.toSet()
        require(values.isNotEmpty() && mask(values) == mask && (values.size == 1 || Cause.CONFLICT !in values))
        return values
    }

    private var last = 0L
    private val index = mutableMapOf<Target, MutableList<Case>>()
    private val schedules = mutableMapOf<String, MutableList<Case>>()
    private val cases = mutableMapOf<Long, Case>()
    private val credited = mutableSetOf<Long>()

    private fun advance(at: Long) {
        require(at > last) { "Повтор или нарушение хронологии" }
        log.checkRoom()
        last = at
    }

    /** Регистрируем и пары, на которых суд вообще не дошёл до чтения.
     * Пара подаётся при появлении второй записи. Разворот не новое дело. */
    fun watch(key: StreamKey, a: Long, b: Long, left: String, right: String,
              ticket: KnowledgeForge.Ticket, beginning: YearMonth? = null): Snapshot? {
        if (ticket.repeated) return null
        val stream = LessonLog.stream(key)
        require(a in 1 until b && (a > last || Target(stream, a) in index))
        advance(b)
        if (ticket.stage !in setOf(Stage.OUTSIDE, Stage.DROP, Stage.READ)) return null
        if (ticket.stage == Stage.READ && ticket.judgement?.verdict !in
            setOf(MemoryJudge.Verdict.DISPUTE, MemoryJudge.Verdict.NO_DISPUTE)) return null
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
        return begin(Begin(b, a, stream, ticket.stage, vote?.verdict == MemoryJudge.Verdict.DISPUTE,
            weekdays.indexOf(day), beginning.takeIf { schedule != null },
            if (schedule != null) "${vote?.forward}${vote?.backward}" else ""), schedule)
    }

    private fun begin(e: Begin, schedule: ShadowCourt.Schedule? = null): Snapshot {
        require(e.left in 1 until e.at && e.weekday in -1..weekdays.lastIndex)
        require(e.stream.matches(Regex("[A-Za-z0-9_-]{43}")) && e.stage in setOf(Stage.READ, Stage.OUTSIDE, Stage.DROP))
        val day = weekdays.getOrNull(e.weekday)
        // В календарь допускается только одна пара форм. Для повтора
        // восстанавливаем её по дню недели без хранения исходных строк.
        val calendar = schedule ?: e.month?.let {
            requireNotNull(day)
            requireNotNull(shadow?.read(CourtStudy.row(e.left, "Я работаю по $day."),
                CourtStudy.row(e.at, "Я не работаю по $day."), e.votes, it)?.schedule) {
                "Для повтора расписания нужен тот же календарь стенда"
            }
        }
        val history = histories.getOrPut(e.stream) {
            LessonHistory(StreamKey(e.stream, "стенд", "уроки"), Cause.entries,
                setOf(Cause.PERSON, Cause.PERIOD, Cause.OBJECT))
        }
        val item = Case(e, history, day, calendar)
        cases[e.at] = item
        for (number in listOf(e.left, e.at)) index.getOrPut(Target(e.stream, number)) { mutableListOf() }.add(item)
        if (day != null) schedules.getOrPut(e.stream) { mutableListOf() }.add(item)
        log.append(e)
        return item.snapshot
    }

    private fun apply(e: Evidence): Snapshot? {
        val item = cases.getValue(e.pair)
        val result = item.accept(e) ?: return null
        item.snapshot = result
        log.append(e)
        return result
    }

    fun status(key: StreamKey, replyTo: Long) =
        index[Target(LessonLog.stream(key), replyTo)]?.singleOrNull()?.snapshot

    fun save(file: Path) = log.save(file, last)

    companion object {
        fun restore(file: Path, shadow: ShadowCourt? = null): LateCourt = LateCourt(shadow).apply {
            last = log.read(file) { e ->
                advance(e.at)
                when (e) {
                    is Begin -> begin(e)
                    is Evidence -> requireNotNull(apply(e))
                }
            }
        }
    }

    private fun normal(text: String) = TextFold.fold(text.trim()).removeSuffix(".")
    private val weekdays = listOf("понедельникам", "вторникам", "средам", "четвергам", "пятницам", "субботам", "воскресеньям")
    private val day = weekdays.joinToString("|", "(", ")")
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
        val stream = LessonLog.stream(key)
        val item = if (replyTo != null) index[Target(stream, replyTo)]?.singleOrNull()
            else schedules[stream]?.singleOrNull { switch == null || it.weekday == switch[2] }
        if (item == null || item.snapshot.step == Step.ABSTAIN) return null
        val calendar = item.calendar
        if (calendar != null) {
            val held = shadow?.evidence(calendar, CourtStudy.row(at, text), control = true)
            if (held != null) return apply(Evidence(at, item.id, Kind.DATE,
                2 * held.probe + if (held.yes) 1 else 0))
        }
        if (item.weekday != null && clue.matches(body)) return apply(Evidence(at, item.id, Kind.HINT, 0))
        if (switch != null && switch[2] == item.weekday && switch[1] == switch[3]) {
            if (calendar != null && calendar.dates[1].month.getDisplayName(TextStyle.FULL, Locale("ru")) != switch[1])
                return null
            return apply(Evidence(at, item.id, Kind.BOUNDARY, 0))
        }
        if (replyTo == null) return null
        val claim = body.removePrefix("поправка, ")
        val whole = parse(claim)
        if (whole?.yes == false) return apply(Evidence(at, item.id, Kind.NO, whole.cause.ordinal))
        val values = if (whole != null) setOf(whole.cause) else {
            val parts = claim.split(" и ")
            if (parts.size !in 2..3) return null
            parts.map { parse(it)?.takeIf { s -> s.yes && s.cause != Cause.CONFLICT }?.cause ?: return null }
                .toSet().takeIf { it.size == parts.size } ?: return null
        }
        return apply(Evidence(at, item.id, Kind.YES, mask(values)))
    }

    /** Контроль приходит отдельным событием. Доскам разрешено сверяться
     * с ним лишь после открытого отбора. Ответ не угадываем из паузы. */
    fun verify(at: Long, key: StreamKey, replyTo: Long, origin: Long?,
               left: Observation, right: Observation): Snapshot? {
        advance(at)
        if (origin != at) return null
        val item = index[Target(LessonLog.stream(key), replyTo)]?.singleOrNull() ?: return null
        val values = left.differences(right) ?: return null
        return apply(Evidence(at, item.id, Kind.CONTROL, mask(values)))
    }
}
