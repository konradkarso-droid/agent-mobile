package com.uroboros.memory.judge.lab

import com.uroboros.memory.Sticker
import com.uroboros.memory.judge.lab.ContextReview.Axis
import com.uroboros.memory.judge.lab.CourtBoards.Fact
import com.uroboros.memory.judge.lab.CourtBoards.Stop
import com.uroboros.memory.judge.lab.ShadowCourt.Reason
import com.uroboros.util.TextFold
import java.time.YearMonth

/** Автор, разговор и тема задаются стендом, не выводятся из слов «я» и «ты».
 * Начало другого разговора или смена темы требует нового ключа. */
internal data class StreamKey(val author: String, val conversation: String, val topic: String) {
    init { require(listOf(author, conversation, topic).none { it.isBlank() }) }
}

/** Проверяем, относятся ли две фразы к одной ситуации. Никакое показание
 * досок не может записать, отменить или подменить вердикт MemoryJudge. */
internal class ForgeReview(private val court: ShadowCourt) {
    enum class Check(val question: String) {
        LINK("К какому именно утверждению относится эта реплика?"),
        CLAIM("Обе записи относятся к одному и тому же утверждению?"),
        SOURCE(Axis.SOURCE.question), WHO(Axis.WHO.question), WHEN("Речь об одном и том же моменте или периоде?"),
        WHAT(Axis.WHAT.question), PART(Reason.PART.message), PLACE(Reason.PLACE.message),
        UNIQUE(PersonReview.Note.UNIQUE.message),
    }

    data class Proof(val check: Check, val same: Boolean, val source: Long)
    data class Report(
        val result: CourtBoards.Result, val question: Check?, val previousQuestion: Boolean,
        val learned: Boolean = false, val hinted: Boolean = false,
    )

    // Указательное слово оставляет ссылку открытой. Соседство само по себе
    // не удостоверяет ответ на сообщение и не меняет вход модели.
    private val reference = Regex(
        """(?<![\p{L}\p{M}\p{N}_])(этого|такого|об этом|о том|такое|это)(?![\p{L}\p{M}\p{N}_])"""
    )

    fun inspect(a: Sticker, b: Sticker, votes: String, month: YearMonth, sameDay: Boolean): List<Check> {
        if (votes.length != 2 || votes.any { it !in '1'..'4' }) return emptyList()
        if (votes == "11" || '4' in votes) {
            if (listOf(a, b).any { depends(it) }) return listOf(Check.CLAIM)
        }
        if ('4' in votes) return when (court.read(a, b, votes, month).reason) {
            Reason.WHO -> listOf(Check.WHO)
            Reason.SOURCE -> listOf(Check.SOURCE)
            Reason.TIME -> listOf(Check.WHEN)
            Reason.PART -> listOf(Check.PART)
            Reason.PLACE -> listOf(Check.PLACE)
            Reason.SUBJECT -> listOf(Check.WHAT)
            else -> emptyList()
        }
        if (!sameDay) court.missingContext(a, b, votes)?.let { return listOf(Check.valueOf(it.name)) }
        val axes = court.questions(a, b, votes, sameDay)
        if (axes.isNotEmpty()) return axes.map { Check.valueOf(it.name) }
        if (votes == "11" && (court.actionTimeChallenge(a, b, votes, sameDay) != null ||
                court.timeChallenge(a, b, month) != null)) return listOf(Check.WHEN)
        return when (court.personNote(a, b, votes)) {
            PersonReview.Note.ASK -> listOf(Check.WHO)
            PersonReview.Note.UNIQUE -> listOf(Check.UNIQUE)
            else -> emptyList()
        }
    }

    /** Общее основание ищем среди соседей, а не по сходству фраз.
     * Пара и её разворот дают одно ребро. При двух общих концах
     * неоднозначность остаётся, через цепочку адрес не переносим. */
    class Links {
        private val neighbors = mutableMapOf<Pair<StreamKey, Long>, MutableSet<Long>>()

        fun add(a: Long, b: Long, key: StreamKey) {
            neighbors.getOrPut(key to a) { mutableSetOf() }.add(b)
            neighbors.getOrPut(key to b) { mutableSetOf() }.add(a)
        }

        fun shared(a: Long, b: Long, key: StreamKey): Long? =
            listOf(a, b).singleOrNull { (neighbors[key to it]?.size ?: 0) > 1 }
    }

    /** Одна и та же точка входа для сохранённых цифр на телефоне
     * и опыта с моделью на стенде. Доступа к двигателю здесь нет. */
    fun open(a: Sticker, b: Sticker, votes: String, month: YearMonth, sameDay: Boolean,
             key: StreamKey, shared: Long?): Inquiry? {
        val axes = inspect(a, b, votes, month, sameDay)
        if (axes.isEmpty()) return null
        val root = if (axes == listOf(Check.CLAIM)) {
            val links = listOf(a, b).filter(::depends)
            links.singleOrNull()?.id ?: shared?.takeIf { id -> links.any { it.id == id } }
        } else null
        return Inquiry(key, setOf(a.id, b.id), axes, root)
    }

    private fun depends(row: Sticker) = reference.containsMatchIn(TextFold.fold(row.content))

    private data class Origin(val key: StreamKey, val id: Long)
    private val asked = mutableSetOf<Origin>()
    private val anchors = mutableMapOf<Origin, Long>()
    private val used = mutableSetOf<Long>()
    private val priority = Priority(setOf(Check.WHO, Check.WHEN, Check.WHAT))

    /** Опыт живёт в одном сеансе. Сравнение запоминает предложение до
     * поступления ответа, даже если его пока нельзя применять. Вызывающий
     * код отвечает за независимость и однократность свидетельств. */
    class Priority<T : Any>(private val teachable: Set<T>) {
        private val experience = mutableMapOf<StreamKey, T>()
        private data class Comparison<T>(val key: StreamKey, val axes: List<T>, val suggested: T)
        private val wins = mutableMapOf<Comparison<T>, Int>()
        // Два выигрыша — условие опыта по образцу библиотеки каскадов P05.
        private val requiredWins = 2

        inner class Turn(private val key: StreamKey, private val axes: List<T>) {
            private val comparison: Comparison<T>?
            val order: List<Int>
            init {
                // Один ранний ход при равном отсеве. Сам вопрос подсказку
                // не продлевает. На другой теме опыт не расходуется.
                val hint = experience[key]?.takeIf { axes.size > 1 && it in axes }
                if (hint != null) experience.remove(key)
                comparison = hint?.takeIf { it != axes.first() }?.let { Comparison(key, axes, it) }
                val first = comparison?.takeIf { wins.getOrDefault(it, 0) >= requiredWins }?.suggested
                order = axes.indices.sortedBy { axes[it] != first }
            }

            fun verified(cause: T?, startedEmpty: Boolean): Boolean {
                // Если к первому вопросу уже были ответы, сравнение нечестное.
                comparison?.takeIf { startedEmpty }?.let { choice ->
                    when (cause) {
                        axes.first() -> wins.remove(choice)
                        choice.suggested -> wins[choice] = (wins.getOrDefault(choice, 0) + 1).coerceAtMost(requiredWins)
                        else -> Unit
                    }
                }
                if (cause !in teachable) return false
                experience[key] = checkNotNull(cause)
                return true
            }

            fun veto() {
                experience.remove(key)
                comparison?.let { wins.remove(it) }
            }
        }
    }

    /** Для каждой оси возможны оба ответа, в том числе несколько различий
     * сразу или ни одного. Вторая половина вектора отведена независимой
     * проверке. Она открывается лишь при единственной версии. */
    inner class Inquiry(
        private val key: StreamKey, private val ids: Set<Long>, private val axes: List<Check>,
        val link: Long? = null,
    ) {
        private val answers = mutableMapOf<Long, Proof>()
        private val questions = mutableSetOf<Int>()
        private val root = link?.let { Origin(key, it) }

        /** Только явная связь из того же разговора. Выбор соседней записи
         * по близости времени сюда не передаётся. Две зависимые пары
         * узнают адрес, но ответ про тождество у каждой остаётся своим. */
        fun locate(statementId: Long) {
            val origin = requireNotNull(root)
            require(statementId > 0 && statementId != link)
            require(anchors[origin] == null || anchors[origin] == statementId)
            anchors[origin] = statementId
        }

        val statementId: Long? get() = root?.let { anchors[it] }
        private val turn: Priority<Check>.Turn
        private var startedEmpty = false
        private var done: Report? = null
        private val versions: List<CourtBoards.Version>
        private val order: List<Int>

        init {
            require(axes.size in 1..3 && axes.distinct() == axes && ids.size == 2)
            require(link == null || (link in ids && axes == listOf(Check.CLAIM)))
            versions = (0 until (1 shl axes.size)).map { i ->
                val bits = i.toString(2).padStart(axes.size, '0')
                val differences = axes.filterIndexed { k, _ -> bits[k] == '0' }
                CourtBoards.Version(differences.joinToString().ifEmpty { "Одна ситуация" }, bits + bits)
            }
            turn = priority.Turn(key, axes)
            order = turn.order
        }

        /** Все номера источников в сеансе принадлежат одной системе координат.
         * Ответ, независимая сверка и исходные записи должны быть разными. */
        fun next(open: List<Proof> = emptyList(), control: List<Proof> = emptyList()): Report {
            done?.let { return it }
            val pending = root != null && statementId == null
            val combined = answers.values + open
            require(!pending || (open.isEmpty() && control.isEmpty()))
            require(combined.none { it.source == statementId } && control.none { it.source == statementId })
            require(control.size <= axes.size && combined.size <= 128 && (combined + control).all {
                it.check in axes && it.source > 0 && it.source !in ids
            })
            require(combined.distinct().distinctBy { it.source }.size == combined.distinct().size)
            for (p in open) answers[p.source] = p
            val facts = answers.values.map { Fact(axes.indexOf(it.check), it.same, it.source.toString()) }
            val complete = control.map { it.check }.toSet() == axes.toSet() &&
                control.size == axes.size && control.distinctBy { it.source }.size == control.size && control.none { it.source in answers }
            val hidden = if (!complete) emptyList() else control.map {
                Fact(axes.size + axes.indexOf(it.check), it.same, it.source.toString())
            }
            if (questions.isEmpty() && facts.isEmpty() && control.isEmpty()) startedEmpty = true
            val repeated = pending && root in asked
            val r = CourtBoards.examine(versions, order, facts, hidden, questions)
            val question = r.question?.let { index ->
                if (pending) {
                    asked.add(checkNotNull(root))
                    Check.LINK.takeUnless { repeated }
                } else {
                    questions.add(index)
                    axes[index]
                }
            }
            val sources = ids + answers.keys + control.map { it.source } + listOfNotNull(statementId)
            var learned = false
            if (r.stop == Stop.FIT && sources.none { it in used }) {
                used.addAll(sources)
                // Только независимо подтверждённое одиночное различие.
                // Пара, использующая общее основание, второго голоса не даёт.
                val cause = control.singleOrNull { !it.same }?.check
                learned = turn.verified(cause, startedEmpty)
            }
            if (r.stop in setOf(Stop.CONFLICT, Stop.VETO, Stop.REFUTED)) turn.veto()
            val report = Report(r, question, repeated && r.question != null, learned, order.first() != 0)
            if (r.stop in setOf(Stop.FIT, Stop.VETO, Stop.CONFLICT, Stop.REFUTED, Stop.LIMIT)) done = report
            return report
        }
    }
}
