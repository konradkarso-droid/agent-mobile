package com.uroboros.memory.judge.lab

import com.uroboros.llm.LayerRead
import com.uroboros.memory.SourceKind
import com.uroboros.memory.judge.CourtSeats
import com.uroboros.memory.judge.CourtStates
import com.uroboros.memory.nav.LemmaDictionary
import com.uroboros.memory.judge.MemoryJudge
import com.uroboros.memory.judge.SieveDecision
import com.uroboros.memory.judge.lab.KnowledgeForge.Stage
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Полный замер вызывает модель даже на отброшенных парах для подсчёта
 * потерь. В живом прогоне наружу уходит только номер нужного запроса. */
internal object ForgeBench {
    fun cases(dialogue: Boolean) = if (!dialogue) ForgeCases.cases else ForkStudy.cases.map {
        ForgeCases.Case(it.kind.dispute, it.a, it.b, agentFirst = true)
    }

    fun tasks(series: FalconStudy.Series) = FalconStudy.references + selected(series).flatMap {
        listOf(FalconStudy.layer(it.a, it.b), FalconStudy.layer(it.b, it.a)) + FalconStudy.text(it.a, it.b)
    }

    private fun selected(series: FalconStudy.Series) = when (series) {
        FalconStudy.Series.RETELLING -> ForgeCases.retelling
        FalconStudy.Series.RESERVE -> ForgeCases.reserve
        FalconStudy.Series.FORGE -> cases(false)
        FalconStudy.Series.DIALOGUE -> cases(true)
        else -> error("Неизвестный набор пар Кузницы")
    }

    private enum class Mode(val label: String) {
        FULL("Два чтения"), SHORT("Короткий путь"), TEXT("Без сита")
    }
    private data class Run(val tickets: List<KnowledgeForge.Ticket>, val stats: String, val costs: List<String>)

    // Объявленный предел опыта. Только дополнения расходуют места,
    // в исходном порядке, до чтения разметки или ответов судей.
    private const val EXTRA = 2
    private val queues = CourtTransfer.Rule.entries + listOf(null)
    private class Selection(court: CourtComparison, cases: List<ForgeCases.Case>) {
        val rules = cases.map { case ->
            val probe = immediate { court.compare(case.a, case.b, CourtStudy.may, null, null) }
            probe.theme?.let { CourtTransfer.rules(it) }
        }
        fun extras(rule: CourtTransfer.Rule?) = rules.indices.filter { i ->
            val choices = rules[i] ?: return@filter false
            CourtTransfer.Rule.CURRENT !in choices && (rule == null || rule in choices)
        }
    }

    /** Доступен и без весов. Ни один кандидат здесь не считается ответом. */
    fun selection(court: CourtComparison) = buildString {
        val cases = ForgeCases.retelling
        val order = Selection(court, cases)
        val current = order.rules.indices.filter { order.rules[it]?.contains(CourtTransfer.Rule.CURRENT) == true }
        appendLine("До сита, без модели. Штатные номера ${current.map { it + 1 }}. Лимит дополнений $EXTRA.")
        appendLine("Не прошли вход ${order.rules.indices.filter { order.rules[it] == null }.map { it + 1 }}.")
        for (rule in queues) {
            val more = order.extras(rule)
            for (limit in listOf(null, EXTRA)) {
                val added = if (limit == null) more else more.take(limit)
                val ids = current + added
                val hits = ids.filter { cases[it].conflict }
                val conditional = hits.count { it + 1 in ForgeCases.conditional }
                appendLine("${rule?.title ?: "Все пары"} | ${limit ?: "без лимита"} | пар ${ids.size} | " +
                    "споров по разметке ${hits.size} из 8, из них условных $conditional | добавлены ${added.map { it + 1 }}")
            }
        }
    }

    /** Время и разметку открываем только после выбора. Циклические
     * сдвиги проверяют порядок, это не новые независимые примеры. */
    fun stateSelection(court: CourtComparison, words: LemmaDictionary) = buildString {
        val states = CourtStates(words)
        fun measure(name: String, rows: List<ForgeCases.Case>) {
            val rules = Selection(court, rows).rules
            val regular = rules.indices.filter { rules[it]?.contains(CourtTransfer.Rule.CURRENT) == true }
            val hints = rows.map {
                val hint = states.match(it.a, it.b)?.person
                check(hint == states.match(it.b, it.a)?.person)
                hint == "мне"
            }
            val choices = rows.indices.map { offset ->
                val seats = CourtSeats()
                for (j in rows.indices) {
                    val i = (j + offset) % rows.size
                    val available = rules[i] ?: continue
                    if (CourtTransfer.Rule.CURRENT !in available)
                        seats.offer(i, CourtTransfer.Rule.WIDE in available, hints[i])
                }
                listOf(seats.wide, seats.fill, seats.reserve, seats.first)
            }
            fun hits(ids: List<Int>) = ids.count { rows[it].conflict }
            appendLine("$name · сдвигов ${rows.size} · штатно ${hits(regular)} из ${rows.count { it.conflict }} за ${regular.size} пар.")
            for ((k, mode) in listOf("Широкий", "На свободные", "Сохранить первую", "Состояния первыми").withIndex()) {
                var gained = 0
                var lost = 0
                var compatible = 0
                var pairs = 0
                for (order in choices) {
                    val extra = order[k]
                    check(extra.size <= EXTRA && extra.distinct() == extra && extra.none { it in regular })
                    if (k == 1) check(extra.take(order[0].size) == order[0])
                    pairs += extra.size
                    compatible += extra.size - hits(extra)
                    gained += hits(extra - order[0])
                    lost += hits(order[0] - extra)
                }
                val all = hits(regular) * rows.size + pairs - compatible
                appendLine("$mode · всего попаданий $all · добавочных пар $pairs · совместимых $compatible " +
                    "· приобретено $gained · потеряно $lost · первый порядок ${choices.first()[k].map { it + 1 }}")
            }
        }
        measure("Пересказы", ForgeCases.retelling)
        val study = PredicateStudy(words)
        val background = CourtTransfer.book.filterKeys { it != CourtTransfer.Group.NOUNLESS }.values.flatten()
        val mixed = study.cases.indices.flatMap { i ->
            val rows = background.subList(2 * i, 2 * i + 2)
            listOf(ForgeCases.Case(true, study.cases[i].first, study.cases[i].second),
                   ForgeCases.Case(false, study.controls[i].first, study.controls[i].second)) +
                rows.flatMap { listOf(ForgeCases.Case(true, it.base, it.conflict), ForgeCases.Case(false, it.base, it.compatible)) }
        }
        measure("Смешанный набор", mixed)
        // Два мира с одним и тем же текстом. Вторая отметка времени
        // дана проверяющему. Новая форма не подбирается по словарю.
        val fresh = listOf("ясно", "безопасно", "выгодно", "знакомо", "понятно", "ловко", "страшно", "приятно")
        for (same in listOf(true, false)) {
            val pairs = fresh.flatMap { listOf(ForgeCases.Case(same, "Мне $it.", "Мне не$it."),
                ForgeCases.Case(false, "Мне $it.", "Тебе не$it.")) }
            val title = if (same) "Общий момент" else "Разные моменты"
            measure("$title без фона", pairs)
            measure("$title с фоном", pairs.zip(ForgeCases.reserve).flatMap { listOf(it.first, it.second) })
        }
    }

    private fun run(court: CourtComparison, cases: List<ForgeCases.Case>, mode: Mode,
                    rule: CourtTransfer.Rule?, deferred: Set<Int> = emptySet(), fetch: (ByteArray) -> Pair<Long, ByteArray>): Run {
        var time = 0L
        fun get(task: ByteArray): ByteArray {
            val (ms, bytes) = fetch(task)
            time += ms
            return bytes
        }
        val llm = object : MemoryJudge.Llm {
            override suspend fun answer(system: String, request: String) =
                get(FalconStudy.frame('T', system, request)).decodeToString(throwOnInvalidSequence = true)
        }
        val layer: LayerReader = { wall, head, tail, index ->
            require(index == 21)
            val bytes = get(FalconStudy.frame('L', wall, head, tail))
            if (bytes.isEmpty()) LayerRead.Failed("пустое чтение") else {
                require(bytes.size == 3072 * 4)
                val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                LayerRead.Read(FloatArray(3072) { buf.float })
            }
        }
        val forge = KnowledgeForge(court, ForkMeter.MODEL, llm, layer.takeUnless { mode == Mode.TEXT },
            shortcut = mode == Mode.SHORT, selection = rule)
        val costs = mutableListOf<String>()
        val rows = cases.mapIndexed { i, case ->
            if (i in deferred) {
                costs.add("0/0")
                return@mapIndexed KnowledgeForge.Ticket(Stage.OUTSIDE, "Лимит дополнений")
            }
            val layers = forge.layers
            val texts = forge.texts
            val source = if (case.agentFirst) SourceKind.AGENT_INFERRED else SourceKind.USER_STATED
            val a = CourtStudy.row(2L * i + 1, case.a).copy(source = source.name)
            val b = CourtStudy.row(2L * i + 2, case.b)
            val key = StreamKey("автор", "сцена $i", "задача")
            immediate { forge.submit(a, b, key, CourtStudy.may, sameDay = true) }
                .also { costs.add("${forge.layers - layers}/${forge.texts - texts}") }
        }
        fun count(truth: Boolean, test: (KnowledgeForge.Ticket) -> Boolean) =
            rows.indices.count { cases[it].conflict == truth && test(rows[it]) }
        fun dispute(t: KnowledgeForge.Ticket) = t.judgement?.verdict == MemoryJudge.Verdict.DISPUTE
        fun questioned(t: KnowledgeForge.Ticket) = dispute(t) && t.first?.question != null
        val stats = listOf(rule?.title ?: "Все пары", mode.label, count(true, ::dispute),
            count(false, ::dispute), count(true) { it.stage == Stage.OUTSIDE },
            count(true) { it.stage == Stage.DROP }, count(true, ::questioned), count(false, ::questioned),
            rows.count { it.stage in setOf(Stage.STOP, Stage.INVALID, Stage.UNREADABLE) },
            rows.count { it.fast is SieveDecision.Off }, forge.layers, forge.texts, forge.saved, time).joinToString(" | ")
        return Run(rows, stats, costs)
    }

    private const val HEADER = "Очередь | Сито | Найдено | Ложных | Потери до сита | Потери сита | " +
        "Вопросы на спорах | На ложных | Сбои и пропуски входа | Сито недоступно | Чтения | Генерации | Сэкономлено чтений | мс модели"

    fun replay(court: CourtComparison, series: FalconStudy.Series, fetch: (ByteArray) -> Pair<Long, ByteArray>) = buildString {
        val cases = selected(series)
        appendLine("Пары ${cases.size}, из них споров ${cases.count { it.conflict }}. Повтор одних показаний.")
        val extraSeries = series == FalconStudy.Series.RETELLING
        val detailed = extraSeries || series == FalconStudy.Series.RESERVE
        val order = if (extraSeries) Selection(court, cases) else null
        if (extraSeries) append(selection(court))
        appendLine(HEADER)
        var followUp = ""
        val selections = if (detailed) queues
            else listOf(CourtTransfer.Rule.CURRENT, CourtTransfer.Rule.WIDE, null)
        for (limited in if (extraSeries) listOf(false, true) else listOf(false)) {
            if (extraSeries) appendLine(if (limited) "До $EXTRA дополнительных пар" else "Без лимита дополнений")
            for (rule in selections) {
                val deferred = if (limited) checkNotNull(order).extras(rule).drop(EXTRA).toSet() else emptySet()
                val (full, short, text) = Mode.entries.map { run(court, cases, it, rule, deferred, fetch) }
                if (rule == CourtTransfer.Rule.CURRENT && !detailed)
                    followUp = LateStudy.replay(series == FalconStudy.Series.DIALOGUE, short.tickets)
                for ((x, y) in full.tickets.zip(short.tickets)) {
                    check(x.stage == y.stage && x.judgement == y.judgement && x.first == y.first && x.fast == y.fast) {
                        "Пути разошлись. Проверьте доли, ошибки чтения и решения."
                    }
                }
                for (r in listOf(full, short, text)) appendLine(r.stats)
                if (detailed) {
                    fun describe(row: KnowledgeForge.Ticket): String = row.judgement?.let {
                        "${it.forward ?: '?'} / ${it.backward ?: '?'}"
                    } ?: row.stage.name
                    // Одни и те же итоги могут скрыть перестановку ошибок.
                    // Показываем каждый вход, включая не дошедшие до модели.
                    for (i in cases.indices) {
                        val ticket = full.tickets[i]
                        val theme = ticket.theme
                        val topic = when {
                            i in deferred -> "лимит"
                            theme?.ring != null -> "слова"
                            theme?.similarity == null -> "нет оценки"
                            else -> "%.4f".format(java.util.Locale.ROOT, theme.similarity)
                        }
                        val label = if (cases[i].conflict) "спор" else "совместимы"
                        val cost = if (extraSeries) " · слой/текст по режимам ${full.costs[i]}, ${short.costs[i]}, ${text.costs[i]}" else ""
                        appendLine("№${i + 1} · $label · $topic · с ситом ${describe(ticket)} · без ${describe(text.tickets[i])}$cost")
                    }
                } else if (rule == CourtTransfer.Rule.CURRENT) {
                    val errors = cases.indices.filter { i ->
                        cases[i].conflict != (full.tickets[i].judgement?.verdict == MemoryJudge.Verdict.DISPUTE)
                    }
                    val (missed, falseAlarms) = errors.partition { cases[it].conflict }
                    fun numbers(ids: List<Int>) = ids.joinToString { (it + 1).toString() }.ifEmpty { "нет" }
                    appendLine("Штатная очередь, номера с единицы · пропущены ${numbers(missed)} · ложные ${numbers(falseAlarms)}")
                }
            }
        }
        append(followUp)
    }

    /** Строгий обмен с локальным исполнителем. У обоих одна таблица подач.
     * Пустое состояние слоя отключает сито, обрыв канала прерывает опыт. */
    fun live(court: CourtComparison, input: DataInputStream, out: DataOutputStream,
             modeName: String, reserve: String?) {
        val series = if (reserve == null) FalconStudy.Series.FORGE else FalconStudy.Series.RESERVE
        val rule = when (reserve) {
            null, "current" -> CourtTransfer.Rule.CURRENT
            "lemma" -> CourtTransfer.Rule.LEMMA
            "person" -> CourtTransfer.Rule.PERSON
            "wide" -> CourtTransfer.Rule.WIDE
            "all" -> null
            else -> error("Неизвестная очередь")
        }
        val index = tasks(series).mapIndexed { i, bytes -> bytes.toList() to i }.toMap()
        val mode = Mode.entries.single { it.name.lowercase() == modeName }
        val run = run(court, selected(series), mode, rule) { task ->
            val id = index.getValue(task.toList())
            out.writeInt(id)
            out.flush()
            require(input.readInt() == id)
            val ms = input.readLong()
            val n = input.readInt()
            require(ms in 0..3_600_000 && if (task.first() == 'L'.code.toByte()) n == 12288 || n == 0 else n in 0..2048)
            ms to ByteArray(n).also { input.readFully(it) }
        }
        out.writeInt(-1)
        out.write(("$HEADER\n${run.stats}\n").toByteArray())
        out.flush()
    }
}
