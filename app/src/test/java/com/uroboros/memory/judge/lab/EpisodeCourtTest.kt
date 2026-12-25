package com.uroboros.memory.judge.lab

import com.uroboros.memory.SourceKind
import com.uroboros.memory.Sticker
import com.uroboros.memory.judge.lab.EpisodeCourt.Change
import com.uroboros.memory.judge.lab.EpisodeCourt.State
import com.uroboros.memory.judge.lab.EpisodeCourt.Turn
import com.uroboros.memory.nav.Episodes
import com.uroboros.memory.nav.TestVerbs
import org.junit.Test

class EpisodeCourtTest {
    private val court = EpisodeCourt(TestVerbs.lemmas)
    private val key = StreamKey("автор", "чат", "проект")
    private fun turn(id: Long, text: String, reply: Long? = null, origin: Long? = id, stream: StreamKey = key) =
        Turn(stream, Sticker(id = id, content = text, createdAt = id * 1000, speaker = stream.author), reply, origin)
    private fun inspect(rows: List<Turn>) = court.replay(rows, true)
    private val rule = turn(1, "Сборка №12. Если тест завершён, то отчёт готов.")
    private val start = turn(2, "Тест завершён.", 1)
    private val end = turn(3, "Отчёт не готов.", 2)
    private val episode = listOf(rule, start, end)
    private val change = turn(4, "Поправка. Отчёт готов.", 3, 3)

    @Test fun explicitLinksOnlyAndNoBorrowingFromNeighbouringTurns() {
        check(inspect(episode).last().state == State.VETO)
        check(inspect(listOf(rule, start, end.copy(replyTo = null))).last().state == State.WAIT)
        check(inspect(listOf(rule, start, turn(3, "Сборка №12. Отчёт не готов."))).last().state == State.VETO)
        for (stream in listOf(key.copy(author = "иной"), key.copy(conversation = "личка"), key.copy(topic = "архив"))) {
            val foreign = turn(3, end.row.content, 2, stream = stream)
            check(inspect(listOf(rule, start, foreign)).last().state == State.WAIT)
            check(inspect(episode + turn(4, change.row.content, 3, stream = stream)).last().state == State.VETO)
        }
        check(inspect(listOf(rule, start, turn(3, "Сборка №13. Отчёт не готов."))).last().state == State.WAIT)
        check(inspect(listOf(rule, start, turn(3, "Сборка №13. Отчёт не готов.", 2))).last().state == State.UNBOUND)
        check(inspect(listOf(rule, start, turn(3, "Сборка №12. Отчёт не готов.", 43))).last().state == State.UNBOUND)
        check(inspect(listOf(start, end)).last().state == State.NO_ANCHOR)
    }

    @Test fun aNecessaryConditionDoesNotPromiseTheConsequence() {
        fun run(condition: String, x: String, y: String) = inspect(listOf(
            turn(1, "Опыт №1. $condition"), turn(2, x, 1), turn(3, y, 2))).last().state
        val enough = "Лампа горит, если кабель подключён."
        val necessary = "Лампа горит только если кабель подключён."
        check(run(enough, "Кабель подключён.", "Лампа не горит.") == State.VETO)
        check(run(necessary, "Кабель подключён.", "Лампа не горит.") == State.UNKNOWN)
        check(run(necessary, "Лампа горит.", "Кабель не подключён.") == State.VETO)
        check(run(enough, "Лампа горит.", "Кабель не подключён.") == State.UNKNOWN)
        for (weak in listOf("Кабель подключён, поэтому лампа горит.",
            "Лампа обычно горит, если кабель подключён.", "Если кабель подключён, то лампа иногда горит.")) {
            check(run(weak, "Кабель подключён.", "Лампа не горит.") == State.UNREADABLE)
        }
    }

    @Test fun timeSourceAndOrderCannotBeRecoveredFromText() {
        check(court.replay(episode, false).single().state == State.INVALID)
        for (x in listOf(end.row.copy(id = 1), end.row.copy(createdAt = start.row.createdAt),
            end.row.copy(createdAt = 0))) {
            check(inspect(listOf(rule, start, end.copy(row = x))).last().state == State.INVALID)
        }
        for (x in listOf(end.row.copy(speaker = null), end.row.copy(speaker = "другой"),
            end.row.copy(source = SourceKind.AGENT_INFERRED.name), end.row.copy(reviewPending = true),
            end.row.copy(rejectedAt = 9000), end.row.copy(content = "«Отчёт не готов.»"),
            end.row.copy(content = "По словам Ивана, отчёт не готов."),
            end.row.copy(content = "Отчёт не готов?"), end.row.copy(content = "Он не готов."))) {
            check(inspect(listOf(rule, start, end.copy(row = x))).last().state == State.UNREADABLE) { x }
        }
        fun delayed(ms: Long) = end.copy(row = end.row.copy(createdAt = start.row.createdAt + ms))
        check(inspect(listOf(rule, start, delayed(Episodes.EPISODE_SILENCE_MS))).last().state == State.VETO)
        check(inspect(listOf(rule, start, delayed(Episodes.EPISODE_SILENCE_MS + 1))).last().state == State.CLOSED)
        check(inspect(listOf(rule, start, end.copy(closedBefore = true))).last().state == State.CLOSED)
        for (origin in listOf(1L, 2L, null))
            check(inspect(listOf(rule, start, end.copy(origin = origin))).last().state == State.OVERLAP)
    }

    @Test fun correctionAndControlAreDifferentEventsAndNeverRewriteHistory() {
        val early = inspect(episode)
        val pending = episode + change
        check(inspect(pending).last().state == State.SUSPENDED)
        for (origin in listOf(null, 1L, 2L, 3L)) {
            val repeat = turn(5, "Проверка. Отчёт готов.", 4, origin)
            check(inspect(pending + repeat).last().state == State.SUSPENDED)
        }
        val checked = pending + turn(5, "Проверил отдельно. Отчёт готов.", 4)
        val trace = inspect(checked)
        check(trace.take(early.size) == early)
        check(inspect(checked + turn(6, "Проверка. Отчёт готов.", 4)) == trace)
        check(inspect(checked + turn(6, "Проверка. Отчёт не готов.", 4)).last().state == State.CONTESTED)
        check(trace.last().let { it.state == State.FIT && it.change == Change.REPLACED &&
            it.basis == listOf(1, 2, 4) })
        check(inspect(checked + turn(6, "Я ошибся. Отчёт не готов.", 3)).last().state == State.STALE)
        val old = inspect(pending + turn(5, "Проверка. Отчёт не готов.", 4)).last()
        check(old.state == State.VETO && old.change == Change.RESTORED && old.basis == listOf(1, 2, 3))
        check(inspect(pending + turn(5, "Проверка. Договор подписан.", 4)).last().state == State.CONTESTED)
        check(inspect(pending + turn(5, "Проверка. Отчёт готов.", 3)).last().state == State.STALE)
        check(inspect(episode + change.copy(replyTo = null)).last().state == State.STALE)
        check(inspect(episode + change.copy(replyTo = 2)).last().state == State.STALE)
        check(inspect(episode + turn(4, "Отчёт готов.", 3)).last().state == State.UNBOUND)
    }

    @Test fun aCorrectedPremiseCanRemoveOrRevealAnAlarm() {
        val reverse = "Если отчёт готов, то тест завершён."
        val pending = episode + turn(4, "Исправляю, $reverse", 1)
        check(inspect(pending).last().state == State.SUSPENDED)
        val changed = pending + turn(5, "Проверила отдельно. $reverse", 4)
        check(inspect(changed).last().state == State.UNKNOWN)
        val repeat = changed + turn(6, "Я ошиблась. Отчёт готов, если тест завершён.", 4)
        check(inspect(repeat + turn(7, "Проверка. Если тест завершён, отчёт готов.", 6)).last().state == State.VETO)
        val wrongTarget = episode + turn(4, "Поправка. Если тест завершён, то дверь открыта.", 1)
        check(inspect(wrongTarget).last().state == State.STALE)
    }

    @Test fun collectUnorderedRulesWithoutReversingImplications() {
        val rows = listOf(
            turn(1, "Опыт №54. Отчёт готов, если тест завершён."),
            turn(2, "Опыт №79. Насос работает."),
            turn(3, "Опыт №54. Если сборка прошла, то тест завершён."),
            turn(4, "Сборка прошла.", 3), turn(5, "Отчёт не готов.", 1))
        check(inspect(rows).last().let { it.state == State.VETO && it.basis == listOf(1, 3, 4, 5) })
        check(inspect(rows.dropLast(1)).last().state == State.WAIT)
        val broken = rows.toMutableList().apply { set(2, turn(3, "Если сборка прошла, то тест не завершён.", 1)) }
        check(inspect(broken).last().state == State.UNKNOWN)
        val merelyLater = turn(1, "Опыт №54. После сборки тест завершён.")
        check(inspect(listOf(merelyLater) + rows.drop(1)).last().state == State.UNREADABLE)
    }

    @Test fun commandLineAndBrokenInput() {
        EpisodeStudy.verify(TestVerbs.lemmas)
        for (s in listOf("", "неверно", "1\t1\tа\tч\tт\t-\t0\t0\tТекст.")) {
            check(runCatching { EpisodeStudy.run(TestVerbs.lemmas, s) }.isFailure)
        }
    }
    /** Условия опыта задают истину снаружи. Её нет в пакете и она
     * не выводится из совпадения двух показаний. Ошибаются и оба. */
    @Test fun correctionsOnNewTopicsAndCostOfBadEvidence() {
        val scenes = listOf(
            Triple("Рейс №41", "самолёт прибыл", "табло обновлено"),
            Triple("Заказ №2", "товар оплачен", "чек напечатан"),
            Triple("Опыт №8", "клапан открыт", "вода течёт"),
            Triple("Испытание №6", "кабель подключён", "лампа горит"),
        )
        for ((label, start, finish) in scenes) {
            fun message(yes: Boolean) = (if (yes) finish else finish.replaceFirst(" ", " не ")) + "."
            fun expected(yes: Boolean) = if (yes) State.FIT else State.VETO
            for (original in listOf(false, true)) for (truth in listOf(false, true)) {
                val rows = listOf(
                    turn(1, "$label. Если $start, то $finish."),
                    turn(2, "Отдельный разговор без ссылки."),
                    turn(3, "$start.", 1),
                    turn(4, message(original), 1),
                    turn(5, "Я ошибся. " + message(!original), 4, 4))
                val before = inspect(rows)
                check(before.map { it.at } == listOf(1L, 3L, 4L, 5L))
                check(before[2].state == expected(original) && before.last().state == State.SUSPENDED) { "$label $before" }
                for (first in listOf(false, true)) for (second in listOf(false, true)) {
                    fun checkAt(id: Long, correct: Boolean, origin: Long = id) =
                        turn(id, "Проверка. " + message(if (correct) truth else !truth), 5, origin)
                    val one = rows + checkAt(6, first)
                    val single = inspect(one).last()
                    check((single.state == expected(truth)) == first)
                    val both = court.replay(one + checkAt(7, second), true, EpisodeCourt.Control.TWO)
                    check(both.take(before.size) == before)
                    check(both[both.lastIndex - 1].state == State.SUSPENDED)
                    val result = both.last()
                    if (first != second) check(result.state == State.CONTESTED && result.basis.isEmpty())
                    else check((result.state == expected(truth)) == first && result.state == single.state)
                    val repeat = court.replay(one + checkAt(7, second, 6), true, EpisodeCourt.Control.TWO)
                    check(repeat.last().state == State.SUSPENDED)
                }
            }
        }
    }
}
