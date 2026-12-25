package com.uroboros.memory.judge.lab

import com.uroboros.llm.LayerRead
import com.uroboros.memory.SourceKind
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
        FalconStudy.Series.RESERVE -> ForgeCases.reserve
        FalconStudy.Series.FORGE -> cases(false)
        FalconStudy.Series.DIALOGUE -> cases(true)
        else -> error("Неизвестный набор пар Кузницы")
    }

    private enum class Mode(val label: String) {
        FULL("Два чтения"), SHORT("Короткий путь"), TEXT("Без сита")
    }
    private data class Run(val tickets: List<KnowledgeForge.Ticket>, val stats: String)

    private fun run(court: CourtComparison, cases: List<ForgeCases.Case>, mode: Mode,
                    rule: CourtTransfer.Rule?, fetch: (ByteArray) -> Pair<Long, ByteArray>): Run {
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
        val rows = cases.mapIndexed { i, case ->
            val source = if (case.agentFirst) SourceKind.AGENT_INFERRED else SourceKind.USER_STATED
            val a = CourtStudy.row(2L * i + 1, case.a).copy(source = source.name)
            val b = CourtStudy.row(2L * i + 2, case.b)
            val key = StreamKey("автор", "сцена $i", "задача")
            immediate { forge.submit(a, b, key, CourtStudy.may, sameDay = true) }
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
        return Run(rows, stats)
    }

    private const val HEADER = "Очередь | Сито | Найдено | Ложных | Потери до сита | Потери сита | " +
        "Вопросы на спорах | На ложных | Сбои и пропуски входа | Сито недоступно | Чтения | Генерации | Сэкономлено чтений | мс модели"

    fun replay(court: CourtComparison, series: FalconStudy.Series, fetch: (ByteArray) -> Pair<Long, ByteArray>) = buildString {
        val cases = selected(series)
        appendLine("Пары ${cases.size}, из них споров ${cases.count { it.conflict }}. Повтор одних показаний.")
        appendLine(HEADER)
        var followUp = ""
        val selections = if (series == FalconStudy.Series.RESERVE) CourtTransfer.Rule.entries + listOf(null)
            else listOf(CourtTransfer.Rule.CURRENT, CourtTransfer.Rule.WIDE, null)
        for (rule in selections) {
            val (full, short, text) = Mode.entries.map { run(court, cases, it, rule, fetch) }
            if (rule == CourtTransfer.Rule.CURRENT && series != FalconStudy.Series.RESERVE)
                followUp = LateStudy.replay(series == FalconStudy.Series.DIALOGUE, short.tickets)
            for ((x, y) in full.tickets.zip(short.tickets)) {
                check(x.stage == y.stage && x.judgement == y.judgement && x.first == y.first && x.fast == y.fast) {
                    "Пути разошлись. Проверьте доли, ошибки чтения и решения."
                }
            }
            for (r in listOf(full, short, text)) appendLine(r.stats)
            if (series == FalconStudy.Series.RESERVE) {
                fun describe(row: KnowledgeForge.Ticket): String = row.judgement?.let {
                    "${it.forward ?: '?'} / ${it.backward ?: '?'}"
                } ?: row.stage.name
                // Одни и те же итоги могут скрыть перестановку ошибок.
                // Показываем каждый вход, включая не дошедшие до модели.
                for (i in cases.indices) {
                    val ticket = full.tickets[i]
                    val theme = ticket.theme
                    val topic = when {
                        theme?.ring != null -> "слова"
                        theme?.similarity == null -> "нет оценки"
                        else -> "%.4f".format(java.util.Locale.ROOT, theme.similarity)
                    }
                    val label = if (cases[i].conflict) "спор" else "совместимы"
                    appendLine("№${i + 1} · $label · $topic · с ситом ${describe(ticket)} · без ${describe(text.tickets[i])}")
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
