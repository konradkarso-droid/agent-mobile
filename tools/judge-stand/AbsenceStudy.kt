package com.uroboros.memory.judge.lab

import com.uroboros.memory.judge.lab.CourtBoards.Fact
import com.uroboros.memory.judge.lab.CourtBoards.Stop
import com.uroboros.memory.judge.lab.ShadowCourt.Schedule
import com.uroboros.memory.nav.PersonKey
import java.time.LocalDate

/** Учебный журнал с обязательной отметкой о каждой смене.
 * В чате такой гарантии нет. Никаких записей в память и вызовов модели.
 */
internal object AbsenceStudy {
    private data class Sheet(
        val subject: PersonKey, val activity: String, val date: LocalDate,
        val required: Boolean, val closed: Boolean, val readable: Boolean, val marked: Boolean,
    )

    // Пустая ячейка допустима только для проверяемого дня. Отсутствие
    // самого листа, ошибка чтения и пустая ячейка — три разных события.
    private fun missing(s: Schedule, row: Sheet): Fact? {
        val i = s.dates.indexOf(row.date)
        if (row.marked || !row.required || !row.closed || !row.readable || i !in s.open ||
            row.subject != s.subject || row.activity != s.pattern) return null
        return Fact(i, false, "табель-${row.date}")
    }

    private enum class Rule { POSITIVE_ONLY, SILENCE, CHECKED, ASK_ONE, ASK_REST }
    private class Counts {
        var cases = 0
        var lost = 0
        var asked = 0
        var correct = 0
        var wrong = 0
        var veto = 0
        var left = 0
        override fun toString() = "случаев $cases, версий в сумме $left, вопросов $asked, " +
            "прошли контроль верно $correct, ошибочно $wrong, вето $veto"
    }

    /** Только после единственного кандидата. Пропущенный ответ не заменяется
     * ни согласием, ни возражением. Контроль в подбор вопросов не входит. */
    private fun challenge(s: Schedule, facts: List<Fact>, limit: Int, counts: Counts,
                          answer: (Int) -> Fact?): List<Fact> {
        val tested = facts.toMutableList()
        val missing = s.open.filter { i -> facts.none { it.probe == i } }
        for (i in missing.take(limit)) {
            if (CourtBoards.examine(s.versions, s.open, tested).stop != Stop.NO_CONTROL) break
            counts.asked++
            val reply = answer(i) ?: break
            require(reply.probe == i)
            tested += reply
        }
        return tested
    }

    private fun tally(s: Schedule, trace: String, facts: List<Fact>, control: List<Fact>, counts: Counts) {
        val first = CourtBoards.examine(s.versions, s.open, facts)
        val truth = s.versions.singleOrNull { it.answers == trace }
        counts.cases++
        counts.left += first.remaining.size
        if (truth != null && truth.name !in first.remaining) counts.lost++
        if (first.stop != Stop.NO_CONTROL) return
        val tested = CourtBoards.examine(s.versions, s.open, facts, control)
        when (tested.stop) {
            Stop.FIT -> if (tested.remaining.single() == truth?.name) counts.correct++ else counts.wrong++
            Stop.VETO -> counts.veto++
            else -> error("Ожидалась отдельная проверка версии")
        }
    }

    fun run(court: ShadowCourt): String = buildString {
        val s = checkNotNull(court.read(CourtStudy.row(1, CourtStudy.FIRST),
            CourtStudy.row(2, CourtStudy.SECOND), "44", CourtStudy.may).schedule)
        val day = Sheet(s.subject, s.pattern, s.dates.first(), true, true, true, false)
        val other = checkNotNull(court.read(CourtStudy.row(1, CourtStudy.FIRST).copy(speaker = "tg:user:72"),
            CourtStudy.row(2, CourtStudy.SECOND).copy(speaker = "tg:user:72"), "44", CourtStudy.may).schedule)
        check(other.subject != s.subject)
        for (invalid in listOf(day.copy(subject = other.subject), day.copy(activity = "Дежурство"),
            day.copy(date = s.dates[4]), day.copy(date = day.date.plusDays(1)), day.copy(required = false),
            day.copy(closed = false), day.copy(readable = false), day.copy(marked = true))) {
            check(missing(s, invalid) == null)
        }
        // Явные фразы проходит обычный разбор. Две последние субботы
        // приходят из отдельного контроля, в табель не заглядывают.
        fun evidence(i: Int, yes: Boolean): Fact {
            val text = "Я " + (if (yes) "" else "не ") + "работал ${s.dates[i]}."
            return checkNotNull(court.evidence(s, CourtStudy.row(10L + i, text), control = i !in s.open))
        }
        val present = s.open.associateWith { evidence(it, true) }
        val partial = listOf(present.getValue(2), present.getValue(3))
        val unanswered = Counts()
        check(challenge(s, partial, s.open.size, unanswered) { null } == partial && unanswered.asked == 1)
        check(CourtBoards.examine(s.versions, s.open, listOf(present.getValue(0),
            checkNotNull(missing(s, day)))).stop == Stop.CONFLICT)
        val stats = Rule.entries.associateWith { Counts() }
        val outside = Rule.entries.associateWith { Counts() }
        val followup = s.open.associateWith { i -> listOf(evidence(i, false), evidence(i, true)) }
        for (bits in 0..63) {
            val trace = bits.toString(2).padStart(6, '0')
            val known = s.versions.any { it.answers == trace }
            val control = listOf(4, 5).map { evidence(it, trace[it] == '1') }
            for (mask in 0..15) {
                val sheets = s.open.filter { mask and (1 shl it) != 0 }
                    .map { day.copy(date = s.dates[it], marked = trace[it] == '1') }
                val hits = sheets.filter { it.marked }.map { present.getValue(s.dates.indexOf(it.date)) }
                val checked = hits + sheets.mapNotNull { missing(s, it) }
                val group = if (known) stats else outside
                val silence = hits + s.open.filter { i -> hits.none { it.probe == i } }
                    .map { Fact(it, false, "домысел-$it") }
                tally(s, trace, hits, control, group.getValue(Rule.POSITIVE_ONLY))
                tally(s, trace, silence, control, group.getValue(Rule.SILENCE))
                tally(s, trace, checked, control, group.getValue(Rule.CHECKED))

                // В опыте ответ всегда доступен, даже если листа не было.
                for (rule in listOf(Rule.ASK_ONE, Rule.ASK_REST)) {
                    val count = group.getValue(rule)
                    val limit = if (rule == Rule.ASK_ONE) 1 else s.open.size
                    val further = challenge(s, checked, limit, count) { i ->
                        followup.getValue(i)[trace[i].digitToInt()]
                    }
                    tally(s, trace, further, control, count)
                }
            }
        }
        val checked = stats.getValue(Rule.CHECKED)
        check(checked.lost == 0 && checked.wrong == 0 && checked.veto == 0)
        check(checked.correct > stats.getValue(Rule.POSITIVE_ONLY).correct)
        check(stats.getValue(Rule.SILENCE).lost > 0)
        check(stats.getValue(Rule.ASK_ONE).correct == checked.correct)
        check(stats.getValue(Rule.ASK_REST).correct == checked.correct)
        check(outside.getValue(Rule.ASK_REST).wrong == 0)
        check(outside.getValue(Rule.ASK_ONE).wrong in 1 until outside.getValue(Rule.CHECKED).wrong)
        for ((key, count) in stats) appendLine("$key · $count, верная исключена ${count.lost}")
        for ((key, count) in outside) appendLine("Вне пяти версий · $key · $count")

        // Отдельный вопрос о равенстве двух дней. Доски знают даты,
        // но не знают ни одного ответа «работал / нет».
        var same = 0
        var fewer = 0
        var unique = 0
        val probe = s.dates.size
        for (x in s.open) for (y in s.open.filter { it > x }) {
            val versions = s.versions.map { v ->
                v.copy(answers = v.answers + if (v.predicts(x) == v.predicts(y)) '1' else '0')
            }
            for (truth in s.versions) {
                if (truth.predicts(x) != truth.predicts(y)) continue
                same++
                val result = CourtBoards.examine(versions, s.open + probe, listOf(Fact(probe, true, "сравнение")))
                check(truth.name in result.remaining)
                if (result.remaining.size < versions.size) fewer++
                if (result.remaining.size == 1) unique++
            }
        }
        check(same == 18 && fewer == same && unique == 0)
        appendLine("Подтверждена неизменность · $same, сократили выбор $fewer, осталась одна версия $unique")
    }
}
