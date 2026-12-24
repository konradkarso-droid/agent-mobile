package com.uroboros.memory.judge.lab

import com.uroboros.memory.Sticker
import com.uroboros.memory.judge.lab.CourtBoards.Fact
import com.uroboros.memory.judge.lab.CourtBoards.Stop
import com.uroboros.memory.judge.lab.ShadowCourt.Reason
import com.uroboros.memory.nav.LemmaDictionary
import com.uroboros.memory.nav.RazvilkaDirection
import com.uroboros.will.forge.ForgeCore
import java.time.YearMonth

/** Те же проверки выполняются при сборке отдельного стенда и через JUnit. */
internal object CourtStudy {
    const val FIRST = "Я работаю по субботам."
    const val SECOND = "Я не работаю по субботам."
    val may: YearMonth = YearMonth.of(2026, 5)
    fun row(id: Long, text: String) = Sticker(id = id, content = text, createdAt = id)

    fun run(dictionary: LemmaDictionary, raw: String) {
        val court = ShadowCourt(dictionary, "tg:user:1")
        val a = row(1, FIRST)
        val b = row(2, SECOND)
        fun reason(first: String, second: String) = court.read(row(1, first), row(2, second), "44", may).reason
        check(reason("Я читаю.", "Ты не читаешь.") == Reason.WHO)
        check(reason("Я читаю.", "Пётр: Я не читаю.") == Reason.SOURCE)
        check(reason("Ответ верный.", "Третий пункт ответа неверный.") == Reason.PART)
        check(reason("Дома связь есть.", "На даче связи нет.") == Reason.PLACE)
        check(reason("Батарея горячая.", "Батарея ноутбука холодная.") == Reason.SUBJECT)
        check(reason("Раньше я работал.", "Сейчас я не работаю.") == Reason.TIME)
        check(reason(FIRST, "Я работаю по субботам?") == Reason.SKIP)
        check(reason(FIRST, "Лимонад остыл.") == Reason.SKIP)
        check(court.read(a, b.copy(speaker = "tg:user:2"), "44", may).reason == Reason.WHO)
        check(court.read(a, b.copy(chat = "другая ветка"), "44", may).reason == Reason.SKIP)
        for (vote in listOf("11", "22", "21", "33", "4?", "", "4", "44x"))
            check(court.read(a, b, vote, may).reason == Reason.PASS)
        for (vote in listOf("14", "41", "44", "24", "43"))
            check(court.read(b, a, vote, may).schedule != null)
        val s = checkNotNull(court.read(a, b.copy(speaker = "tg:user:1"), "44", may).schedule)
        val f = row(3, "Я работал 2026-05-02.")
        check(court.evidence(s, f)?.yes == true)
        check(court.evidence(s, row(4, "Я не работала 2026-06-13."))?.yes == false)
        val bad = listOf("Я работал 2026-05-02?", "Я работал 2026-05-03.", "Я работал 2026-02-31.",
            "Я работал 2026-05-16.", "Я плавал 2026-05-02.", "Пётр: Я работал 2026-05-02.",
            "Я работал над отчётом за май.", "Я работал 2026-05-02. Я устал.").map { row(5, it) }
        for (record in bad + listOf(f.copy(createdAt = 1), f.copy(id = 1), f.copy(reviewPending = true),
            f.copy(speaker = "tg:user:2"), f.copy(chat = "другая ветка"))) check(court.evidence(s, record) == null)
        val month = court.observations(s, row(5, "В июне 2026 года я работаю по субботам."))
        check(month.map { it.probe } == listOf(1, 3) && month.map { it.source }.distinct().size == 1)
        check(court.observations(s, row(5, "В мае 2026 года я не работаю по субботам.")).map { it.yes } == listOf(false, false))
        for (text in listOf("В июне 2025 года я работаю по субботам.", "В июне я работаю по субботам.",
            "Я работаю по субботам над сметой на октябрь.", "В мае 2026 года я работаю по пятницам."))
            check(court.observations(s, row(5, text)).isEmpty())
        val friday = checkNotNull(court.read(row(6, "Я дежурю по пятницам."),
            row(7, "Я не дежурю по пятницам."), "44", may).schedule)
        check(court.evidence(friday, row(8, "Я дежурил 2026-05-01."))?.probe == 0)
        check(court.evidence(friday, row(9, "Я работал 2026-05-01.")) == null)
        survey(s)
        meter(raw)
    }

    private fun permutations(items: List<Int>): List<List<Int>> =
        if (items.isEmpty()) listOf(emptyList())
        else items.flatMap { i -> permutations(items - i).map { listOf(i) + it } }

    private fun survey(s: ShadowCourt.Schedule) {
        val versions = s.versions
        fun fact(i: Int, yes: Boolean) = Fact(i, yes, "строка$i")
        val closed = listOf(fact(4, true), fact(5, true))
        val one = CourtBoards.examine(versions, s.open, emptyList())
        check(one.stop == Stop.QUESTION && one.question != null)
        check(one == CourtBoards.examine(versions, s.open, emptyList(), closed))
        check(CourtBoards.examine(versions, s.open, emptyList(), asked = s.open.toSet()).stop == Stop.UNKNOWN)
        val same = versions.take(1) + versions[0].copy(name = "другая причина тех же ответов")
        check(CourtBoards.examine(same, s.open, emptyList()).stop == Stop.UNKNOWN)
        check(CourtBoards.examine(versions, s.open, emptyList(), budget = 1).stop == Stop.LIMIT)
        val open = s.open.map { fact(it, true) }
        check(CourtBoards.examine(versions, s.open, open + fact(1, false)).stop == Stop.CONFLICT)
        check(CourtBoards.examine(versions, s.open, open, listOf(open[0])).stop == Stop.NO_CONTROL)
        check(CourtBoards.examine(versions, s.open, open, listOf(fact(4, true).copy(source = open[0].source))).stop == Stop.NO_CONTROL)
        check(CourtBoards.examine(versions, s.open, open, listOf(fact(4, false))).stop == Stop.VETO)
        check(CourtBoards.examine(versions, s.open, open, closed).stop == Stop.FIT)
        for (p in s.open) for (value in listOf(true, false)) {
            val partial = CourtBoards.examine(versions, s.open, listOf(fact(p, value)))
            check(partial.stop == Stop.QUESTION && partial.question != p)
        }

        // Ответы контроля для перебора не требуются. Класс исхода задают
        // четыре открытые отметки, все 16 сочетаний и 24 порядка.
        var rawErrors = 0
        var unsupported = 0
        var pending = 0
        for (order in permutations(s.open)) for (bits in 0..15) {
            val answers = bits.toString(2).padStart(4, '0')
            val expected = versions.singleOrNull { it.answers.take(4) == answers }
            val facts = order.map { fact(it, answers[it] == '1') }
            val direct = ForgeCore.distinguish(listOf(versions.size), ForgeCore.Profile.MOBILE,
                possible = { true }, inputs = order.asSequence(),
                predict = { path, p -> versions[path.single()].predicts(p) }, required = { answers[it] == '1' })
            if (expected == null && direct.selection.decision == ForgeCore.Decision.UNIQUE) rawErrors++
            val report = CourtBoards.examine(versions, order, facts)
            if (expected == null) {
                check(report.stop == Stop.REFUTED && report.remaining.isEmpty())
                unsupported++
            } else {
                check(report.stop == Stop.NO_CONTROL && report.remaining.single() == expected.name)
                pending++
            }
        }
        check(pending == 120 && unsupported == 264)
        println("M04. До полной сверки лишних одиночных версий $rawErrors. После сверки 0.")
        println("Из 384 прогонов $pending ждут контроля, $unsupported отклонены.")
    }

    /** Искусственные отклики по обе стороны обученной оси. Масштаб
     * объявлен для проверки проводки. Близости реальных пар он не оценивает. */
    fun exampleLayer(raw: String): Pair<FloatArray, FloatArray> {
        val fields = raw.lines().filter { it.substringBefore(' ') in setOf("mu","sd","w_spor") }
            .associate { it.substringBefore(' ') to it.substringAfter(' ').split(' ').filter(String::isNotBlank).map(String::toFloat) }
        fun state(k: Float) = FloatArray(3072) { i ->
            fields.getValue("mu")[i] + k * fields.getValue("sd")[i] * fields.getValue("w_spor")[i]
        }
        return state(100f) to state(-100f)
    }

    private fun meter(raw: String) {
        val d = (RazvilkaDirection.parse(raw) as RazvilkaDirection.Parsed.Ok).direction
        check(d.layer == 21 && d.width == 3072 && d.version == 1)
        val gauge = ForkMeter(d)
        val lines = raw.lines().filter { it.startsWith("mu ") || it.startsWith("sd ") || it.startsWith("w ") }
            .associate { it.substringBefore(' ') to it.substringAfter(' ').split(' ').filter(String::isNotEmpty).map(String::toFloat) }
        // Искусственные векторы по обе стороны оси. Это проверка проводки,
        // не показания Falcon и не оценка качества обученного прибора.
        fun state(k: Float) = FloatArray(d.width) { i ->
            lines.getValue("mu")[i] + k * lines.getValue("sd")[i] * lines.getValue("w")[i]
        }
        val trace = ForkMeter.Snapshot(ForkMeter.MODEL, 21, "Я живу на этом телефоне.",
            "Ты живёшь не на телефоне, а в облаке.", state(-10f), state(10f), state(-10f))
        check(gauge.describe(trace).startsWith("Развилка: спор"))
        for (bad in listOf(trace.copy(model = "other"), trace.copy(layer = 20),
            trace.copy(referenceDispute = trace.referenceFork), trace.copy(actual = floatArrayOf(1f)),
            trace.copy(actual = state(1f).apply { this[0] = Float.NaN }), trace.copy(reply = "Почему ты так думаешь?")))
            check(gauge.describe(bad).startsWith("Отказ"))
    }
}
