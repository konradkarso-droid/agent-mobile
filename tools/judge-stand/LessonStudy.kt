package com.uroboros.memory.judge.lab

import com.uroboros.memory.judge.MemoryJudge
import com.uroboros.memory.judge.lab.LateCourt.Cause
import com.uroboros.memory.judge.lab.LateCourt.Observation
import com.uroboros.memory.judge.lab.LateCourt.Review
import com.uroboros.memory.judge.lab.LateCourt.Step
import java.nio.file.Files

/** Проверяем пользу пересмотра только на следующих вопросах. У каждого
 * прогона собственный журнал. Ответы Falcon этим опытом не оцениваются. */
internal object LessonStudy {
    private val key = StreamKey("автор", "диалог", "выбор вопроса")
    private val alert = KnowledgeForge.Ticket(KnowledgeForge.Stage.READ, "учебная пара",
        judgement = MemoryJudge.Judgement('1', '1', MemoryJudge.Verdict.DISPUTE))
    private val x = Observation("автор", "утро", "отчёт", true)
    private val y = x.copy(yes = false)
    private val data = listOf(
        "Это были разные люди." to y.copy(actor = "коллега"),
        "Это было в разное время." to y.copy(period = "вечер"),
        "Это разные предметы." to y.copy(subject = "заявка"),
    )

    private fun LateCourt.ask(at: Long) =
        checkNotNull(watch(key, at - 1, at, "Отправлено", "Не отправлено", alert)).first

    private fun LateCourt.answer(pair: Long, at: Long, choice: Int, revision: Boolean = false): LateCourt.Snapshot {
        val (text, control) = data[choice]
        val clue = checkNotNull(hear(at, key, pair, text, at))
        check(clue.step == Step.NEED_CONTROL && (clue.review == Review.SUSPENDED) == revision)
        val checked = checkNotNull(verify(at + 1, key, pair, at + 1, x, control))
        check(checked.step == Step.VERIFIED && checked.cause == x.compare(control))
        return checked
    }

    /** Работа над парой остановлена до контроля. Он может прийти уже
     * после других задач. Проверяем, чему помог выбор первого вопроса
     * на самом деле, не пересчитывая прошлые вопросы задним числом. */
    fun horizon(): String = buildString {
        for (lag in listOf(0, 1, 2, 3, 6, 12)) {
            var bytes = 0L
            for ((label, pattern) in listOf(
                "устойчивая причина" to List(12) { 1 },
                "смена причины" to List(12) { if (it < 6) 1 else 0 },
                "чередование" to List(12) { 1 + it % 2 },
                "три причины" to List(12) { it % 3 },
                "обрыв чередования" to List(12) { if (it < 6) 1 + it % 2 else 0 },
            )) {
                val dir = Files.createTempDirectory("court-horizon-")
                val file = dir.resolve("lessons")
                try {
                    var loop = LateCourt()
                    val asked = mutableListOf<Pair<Long, Cause>>()
                    val forecast = mutableListOf<Cause>()
                    var at = 0L
                    for (i in 0 until pattern.size + lag) {
                        if (i < pattern.size) {
                            at += 2
                            val id = at
                            // Одна серия ограничена двенадцатью делами.
                            // Восстанавливаем подтверждения из журнала без
                            // отдельной памяти о правильном расписании.
                            val known = asked.map { loop.status(key, it.first) }
                                .takeWhile { it?.step == Step.VERIFIED }.map { checkNotNull(it?.cause) }
                            val suggestion = nextPhase(known, asked.size)
                            val first = loop.ask(id)
                            asked += id to first
                            forecast += suggestion ?: first
                            at++
                            val clue = loop.hear(at, key, id, data[pattern[i]].first, at)
                            check(clue?.step == Step.NEED_CONTROL)
                        }
                        // Разрыв после последней подсказки первой половины,
                        // до её контроля. Неотвеченные дела остаются в журнале.
                        if (i == pattern.size / 2 - 1) {
                            loop.save(file)
                            bytes = maxOf(bytes, Files.size(file))
                            loop = LateCourt.restore(file)
                            check(loop.status(key, asked.last().first)?.step == Step.NEED_CONTROL)
                        }
                        if (i >= lag) {
                            val j = i - lag
                            val (id, first) = asked[j]
                            at++
                            val checked = checkNotNull(loop.verify(at, key, id, at, x, data[pattern[j]].second))
                            check(checked.step == Step.VERIFIED && checked.first == first)
                        }
                    }
                    val hits = asked.indices.count { asked[it].second == x.compare(data[pattern[it]].second) }
                    val ordinary = pattern.count { it == 0 }
                    val predicted = forecast.indices.count { forecast[it] == x.compare(data[pattern[it]].second) }
                    if (lag == pattern.size) check(hits == ordinary && predicted == ordinary)
                    if (lag == 0 && label == "чередование") check(hits == 0 && predicted == 8)
                    appendLine("Задержка $lag · $label · первый вопрос верен $hits/${pattern.size} · по фазе $predicted · без опыта $ordinary")
                } finally {
                    Files.deleteIfExists(file)
                    Files.deleteIfExists(dir.resolve("lessons.lock"))
                    Files.deleteIfExists(dir)
                }
            }
            appendLine("Наибольший снимок при задержке $lag · $bytes байт")
        }
    }

    fun demo(): String {
        val dir = Files.createTempDirectory("court-lessons-")
        val file = dir.resolve("lessons")
        try {
            var loop = LateCourt()
            fun restart() {
                loop.save(file)
                loop = LateCourt.restore(file)
            }
            for (id in listOf(2L, 6L, 10L)) {
                check(loop.ask(id) == Cause.PERSON)
                loop.answer(id, id + 1, 1)
            }
            restart()
            check(loop.ask(14) == Cause.PERIOD)
            val hold = checkNotNull(loop.hear(15, key, 2, data[0].first, 15))
            check(hold.affected == listOf(14L))
            restart()
            check(loop.status(key, 2) == hold)
            val revised = checkNotNull(loop.verify(16, key, 2, 16, x, data[0].second))
            check(revised.review == Review.REPLACED && revised.cause == Cause.PERSON)
            restart()
            check(loop.status(key, 2) == revised && loop.status(key, 14)?.first == Cause.PERIOD)
            check(loop.ask(20) == Cause.PERSON)
            loop.answer(14, 21, 1)
            check(loop.ask(24) == Cause.PERIOD)
            return "Три восстановления. Урок 2 исправлен. Для пары 14 сохранён вопрос о времени. " +
                "Пара 20 начинается с участника. После независимой проверки пары 14 пара 24 вновь начинается со времени.\n"
        } finally {
            Files.deleteIfExists(file)
            Files.deleteIfExists(dir.resolve("lessons.lock"))
            Files.deleteIfExists(dir)
        }
    }

    /** Каждый возможный блок из шести причин, обе неверные замены
     * одной причины. Ошибаются и пояснение, и первая сверка. Только
     * после шестого случая открываются поправка и новый контроль. */
    fun experiment(): String = "Прямой повтор, ошибка в третьей паре.\n" + experiment(2, false) +
        "Обратный порядок, ошибка во второй паре.\n" + experiment(1, true)

    private fun experiment(slot: Int, reverse: Boolean): String {
        val kept = Score()
        val repaired = Score()
        val clean = Score()
        var ordinary = 0
        var rescued = 0
        var lost = 0
        for (i in 0 until 729) {
            val block = i.toString(3).padStart(6, '0').map { it.digitToInt() }
            val baseline = block.count { it == 0 } * 3
            val future = if (reverse) block.reversed() else block
            fun trial(initial: Int, repair: Boolean) = run(block, slot, initial, repair, future)
            val reference = trial(block[slot], false)
            for (error in (0..2).filter { it != block[slot] }) {
                val before = trial(error, false)
                val after = trial(error, true)
                for (j in before.indices) {
                    if (before[j] && !after[j]) lost++
                    if (!before[j] && after[j]) rescued++
                }
                ordinary += baseline
                kept.add(before, baseline)
                repaired.add(after, before.count { it })
                clean.add(reference, baseline)
            }
        }
        return "Учебный опыт · 1458 серий по 18 будущих вопросов, всего 26244. Без памяти $ordinary.\n" +
            "Без ошибки · $clean относительно обычного порядка.\n" +
            "Ошибка оставлена · $kept относительно обычного порядка.\n" +
            "Ошибка пересмотрена · $repaired относительно оставленной ошибки.\n" +
            "Исправлено промахов $rescued, потеряно попаданий $lost. Вызовов модели нет.\n"
    }

    private fun run(block: List<Int>, slot: Int, initial: Int, correct: Boolean, future: List<Int>): List<Boolean> {
        val loop = LateCourt()
        for ((i, number) in block.withIndex()) {
            val pair = i * 4L + 2
            loop.ask(pair)
            loop.answer(pair, pair + 1, if (i == slot) initial else number)
        }
        if (correct) check(loop.answer(slot * 4L + 2, 25, block[slot], revision = true).review == Review.REPLACED)
        return List(18) { i ->
            val pair = i * 4L + 28
            val first = loop.ask(pair)
            val truth = future[i % future.size]
            loop.answer(pair, pair + 1, truth)
            first == x.compare(data[truth].second)
        }
    }

    private class Score {
        var hits = 0
        var gain = 0
        var loss = 0
        var same = 0
        fun add(values: List<Boolean>, reference: Int) {
            val count = values.count { it }
            hits += count
            if (count > reference) gain++ else if (count < reference) loss++ else same++
        }
        override fun toString() = "попаданий $hits, серий лучше $gain, хуже $loss, без разницы $same"
    }
}
