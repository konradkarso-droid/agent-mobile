package com.uroboros.memory.judge.lab

import com.uroboros.memory.judge.DirectJudge
import com.uroboros.memory.judge.DirectJudgeDirections
import com.uroboros.memory.judge.MemoryJudge
import com.uroboros.memory.judge.JudgeSieve
import com.uroboros.memory.nav.Razvilka

/** В обоих опытах используется один GGUF. У сита и разговора разные
 * эталоны, префиксы и отрезки. Обмениваться снимками между ними нельзя. */
internal object ObshchStudy {
    // Полный текст из docs/razvilka/stena.txt сверяет исполнитель.
    private const val WALL = "308df90ae86169ca7fea8484f15662537f2d701858cf79468e105fe5e13ef937"

    private val etalons = Razvilka.ETALON.let { e ->
        listOf(e.dispute, e.fork).map {
            FalconStudy.frame('L', Razvilka.ETALON_WALL, Razvilka.etalonHead(e.agentSaid), it)
        }
    }

    private fun live(x: ForkStudy.Case): ByteArray {
        // Ответ владельца без подписи. Конец хода добавит stend_otvod.
        val head = Razvilka.etalonHead(x.a).removeSuffix("Денис:")
        require(head.endsWith("<|im_start|>user\n") && Razvilka.segment(x.b) == x.b)
        return FalconStudy.frame('R', WALL, head, x.b)
    }

    fun forkTasks() = etalons + ForkStudy.cases.flatMap { listOf(live(it)) + FalconStudy.text(it.a, it.b) }

    fun fork(meter: ForkMeter, court: ShadowCourt, llm: MemoryJudge.Llm, vector: (ByteArray) -> FloatArray) = buildString {
        val (positive, negative) = etalons.map(vector)
        appendLine("Александр говорит о себе. Ответ владельца. Слой 21, два текстовых порядка.")
        val samples = ForkStudy.cases.mapIndexed { i, x ->
            val snapshot = ForkMeter.Snapshot(ForkMeter.MODEL, 21, x.a, x.b, positive, negative, vector(live(x)))
            val r = immediate { ForkStudy.read(x.a, x.b, court, llm, meter.read(snapshot)) }
            val share = r.meter.share?.let(Razvilka::share) ?: r.meter.message
            appendLine("${i+1}. ${x.a} / ${x.b}")
            appendLine("${x.kind.title} · ${r.vote.forward ?: '?'}${r.vote.backward ?: '?'} · $share · " +
                "контекст ${r.context} · ещё проверить ${if (r.extra) "да" else "нет"}")
            r.recheck?.let { appendLine("Встречная проверка времени · $it") }
            x to r
        }
        for (dispute in listOf(true, false)) {
            val rows = samples.filter { it.first.kind.dispute == dispute }.map { it.second }
            appendLine("${if (dispute) "Споры" else "Совместимые"} · пар ${rows.size}, " +
                "две единицы ${rows.count { it.disputed }}, контекст ${rows.count { it.context.isNotEmpty() }}, " +
                "развилка при двух единицах ${rows.count { it.caution }}, дополнительно ${rows.count { it.extra }}, " +
                "без показания ${rows.count { it.meter.share == null }}, " +
                "не прочитано ${rows.count { it.vote.verdict == MemoryJudge.Verdict.UNREADABLE }}.")
            appendLine("Встречных вопросов о времени после разбора контекста ${rows.count { it.recheck != null }}.")
            val selected = samples.filter { (x, _) -> x.kind.dispute == dispute &&
                JudgeSieve.ring(x.a, x.b) != null }.map { it.second }
            appendLine("Из них с общими словами ${selected.size}, две единицы ${selected.count { it.disputed }}, " +
                "контекст ${selected.count { it.context.isNotEmpty() }}, дополнительно ${selected.count { it.extra }}.")
        }
    }

    private data class Control(val a: String, val b: String, val conflict: Boolean) {
        val tasks = listOf(FalconStudy.layer(a, b), FalconStudy.layer(b, a))
    }

    private val transfer = CourtTransfer.book.values.flatten().flatMap {
        listOf(Control(it.base, it.conflict, true), Control(it.base, it.compatible, false))
    }
    private val dialogue = ForkStudy.cases.map { Control(it.a, it.b, it.kind.dispute) }

    fun fastTasks() = FalconStudy.references + (transfer + dialogue).flatMap { it.tasks }

    /** Сравниваем только отбор. У сита нет права назвать пару спором.
     * Разметка нужна лишь при подсчёте потерь, текстовый суд не вызывается. */
    fun fast(original: String, trial: String, court: CourtComparison, vector: (ByteArray) -> FloatArray) = buildString {
        val directions = listOf(original, trial).map { text ->
            val d = DirectJudgeDirections.parse(text)
            require(d is DirectJudgeDirections.Parsed.Ok && d.directions.layer == 21 && d.directions.width == 3072)
            d.directions
        }
        fun scores(d: DirectJudgeDirections, tasks: List<ByteArray>) = tasks.map {
            val v = vector(it)
            require(v.all(Float::isFinite))
            requireNotNull(d.pDispute(v))
        }
        appendLine("Порог ${DirectJudge.share(DirectJudge.SIEVE_THRESHOLD)} в обоих порядках. Сначала obshch1, затем obshch2.")
        for (d in directions) {
            val p = scores(d, FalconStudy.references)
            require(DirectJudge.etalonRefusal(p[0], p[1], p[2], p[3]) == null) { "Не пройден эталон сита." }
            appendLine("Эталон " + p.joinToString(" / ", transform = DirectJudge::share))
        }
        for ((title, data) in listOf("Перенос" to transfer, "Диалог" to dialogue)) {
            val scores = data.map { row -> directions.map { d -> scores(d, row.tasks) } }
            val rules = data.map { CourtTransfer.rules(court.theme(it.a, it.b)) }
            fun dropped(i: Int, k: Int): Boolean {
                val (f, b) = scores[i][k]
                return !DirectJudge.keep(f, b)
            }
            appendLine("$title · отбор | пар | споров | снято совместимых | потеряно споров")
            for (rule in CourtTransfer.Rule.entries + listOf(null)) {
                val ids = data.indices.filter { rule == null || rule in rules[it] }
                fun count(conflict: Boolean) = directions.indices.joinToString(" / ") { k ->
                    ids.count { data[it].conflict == conflict && dropped(it, k) }.toString()
                }
                appendLine("${rule?.title ?: "Все пары"} | ${ids.size} | ${ids.count { data[it].conflict }} | " +
                    "${count(false)} | ${count(true)}")
            }
            val weakest = directions.indices.map { k ->
                data.indices.filter { data[it].conflict }.minOf { i -> scores[i][k].max() }
            }
            appendLine("Минимум на спорах после проверки двух порядков " +
                weakest.joinToString(" / ", transform = DirectJudge::share))
            for (i in data.indices) {
                if (dropped(i, 0) || dropped(i, 1)) {
                    val shares = scores[i].joinToString(" → ") { it.joinToString("/", transform = DirectJudge::share) }
                    val result = directions.indices.joinToString(" → ") { if (dropped(i, it)) "снять" else "оставить" }
                    appendLine("${i+1} · ${data[i].a} / ${data[i].b} · $shares · $result")
                }
            }
        }
    }
}
