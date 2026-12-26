package com.uroboros.memory.judge.lab

import com.uroboros.memory.judge.lab.AdvanceQueue.Kind
import com.uroboros.memory.judge.lab.AdvanceQueue.Mode
import com.uroboros.memory.judge.lab.AdvanceQueue.Outcome
import com.uroboros.memory.judge.lab.AdvanceQueue.PairId
import com.uroboros.memory.judge.lab.AdvanceQueue.Past

/** Повторные разбиения одного набора, не поток с телефона. Между
 * разбиениями нет общей истории. Учитываем только дополнения к очереди. */
internal object AdvanceStudy {
    private data class Example(val row: PairId, val conflict: Boolean)

    suspend fun report(court: CourtComparison, study: PredicateStudy, ground: PairGround, cost: Boolean = false, context: Boolean = false): String {
        val cases = buildList {
            for ((x, y) in study.cases.zip(study.controls)) {
                add(ForgeCases.Case(true, x.first, x.second))
                add(ForgeCases.Case(false, y.first, y.second))
            }
            addAll(ForgeCases.reserve)
            addAll(ForgeCases.retelling)
            for (row in CourtTransfer.book.values.flatten()) {
                add(ForgeCases.Case(true, row.base, row.conflict))
                add(ForgeCases.Case(false, row.base, row.compatible))
            }
        }.distinctBy { listOf(it.a, it.b).sorted() }
        // Дополнительная серия с другими предметами. Условие опыта
        // фиксирует один объект, единицы, автора и момент в каждой паре.
        val unseen = listOf(
            ForgeCases.Case(false, "Длина 8 м.", "Длина не меньше 8 м."),
            ForgeCases.Case(true, "Замок исправен.", "Замок неисправен."),
            ForgeCases.Case(false, "Груз лёгкий.", "Груз не промок."),
            ForgeCases.Case(true, "Ширина 2,5 м.", "Ширина меньше 2,50 м."),
            ForgeCases.Case(false, "Срок не истёк.", "Срок продлён."),
            ForgeCases.Case(true, "Мне приятно.", "Мне неприятно."),
            ForgeCases.Case(true, "Высота больше 4 м.", "Высота не больше 4 м."),
            ForgeCases.Case(false, "Объём меньше 9 л.", "Объём больше 3 л."),
            ForgeCases.Case(false, "Платёж принят.", "Платёж небольшой."),
            ForgeCases.Case(true, "Пропуск действителен.", "Пропуск недействителен."),
            ForgeCases.Case(true, "Масса 2 кг.", "Масса 3 кг."),
            ForgeCases.Case(false, "Трос 5 м.", "Трос 500 см."),
            ForgeCases.Case(true, "Мне комфортно.", "Мне некомфортно."),
            ForgeCases.Case(false, "Отчёт готов.", "Отчёт не отправлен."),
            ForgeCases.Case(false, "Глубина не больше 3 м.", "Глубина не меньше 3 м."),
            ForgeCases.Case(true, "Билет доступен.", "Билет недоступен."),
            // Короткое имя часто проходит мимо штатного отбора по словам.
            ForgeCases.Case(false, "Суп горячий.", "Суп не остыл."),
            ForgeCases.Case(true, "Шов 8 см.", "Шов меньше 8 см."),
            ForgeCases.Case(false, "Куб 2 м.", "Куб не больше 2 м."),
            ForgeCases.Case(true, "Мне уютно.", "Мне неуютно."),
            ForgeCases.Case(false, "Мёд густой.", "Мёд не горчит."),
            ForgeCases.Case(true, "Чек верен.", "Чек неверен."),
            ForgeCases.Case(false, "Вал 3 м.", "Вал больше 2 м."),
            ForgeCases.Case(true, "Шаг 50 см.", "Шаг 60 см."),
            ForgeCases.Case(true, "Люк закрыт.", "Люк открыт."),
            ForgeCases.Case(false, "Дом пуст.", "Дом не горит."),
            ForgeCases.Case(true, "Мне легко.", "Мне нелегко."),
            ForgeCases.Case(false, "Лёд 8 см.", "Лёд не меньше 8 см."),
            ForgeCases.Case(true, "Кот спит.", "Кот бодрствует."),
            ForgeCases.Case(false, "Зал готов.", "Зал не занят."),
            ForgeCases.Case(false, "Брус 9 м.", "Брус меньше 10 м."),
            ForgeCases.Case(true, "Ток опасен.", "Ток неопасен."),
        )
        check(unseen.flatMap { listOf(it.a, it.b) }.toSet().size == 2 * unseen.size)
        check(unseen.none { test -> cases.any { setOf(it.a, it.b) == setOf(test.a, test.b) } })
        return compare(court, study, ground, cases, cost, context) + "Отдельная серия\n" +
            compare(court, study, ground, unseen, cost, context)
    }

    private suspend fun compare(court: CourtComparison, study: PredicateStudy, ground: PairGround,
                                cases: List<ForgeCases.Case>, cost: Boolean, context: Boolean): String {
        val extra = mutableListOf<Example>()
        var regular = 0
        for ((i, pair) in cases.withIndex()) {
            val theme = checkNotNull(court.compare(pair.a, pair.b, CourtStudy.may, null, null).theme)
            if (theme.ring != null) { regular++; continue }
            val key = StreamKey("автор", "диалог", "событие $i")
            fun line(text: String) = PredicateStudy.Line(text, key, "адресат")
            val kind = when {
                study.pick(line(pair.a), line(pair.b), true) == PredicateStudy.Pick.CANDIDATE -> Kind.STATE
                !theme.extra -> continue
                theme.sameNoun -> Kind.NOUN
                theme.bothFirstPerson -> Kind.PERSON
                else -> Kind.SIMILAR
            }
            val basis = ground.predict(line(pair.a), line(pair.b), sameMoment = true, sameObject = true)
            if (cost && basis != null && basis != PairGround.Basis.STATE) {
                check(ProbeOrder.compatible(pair.a, pair.b) && ProbeOrder.compatible(pair.b, pair.a))
            }
            check(basis == ground.predict(line(pair.b), line(pair.a), true, true))
            extra.add(Example(PairId(i + 1L, kind, basis), pair.conflict))
        }
        // Объявленная постановка. По четыре прошлых проверки и четыре
        // новых кандидата. Перебираем начало и все шаги без повтора в восьмёрке,
        // чтобы не вязать успех с единственным порядком исходного списка.
        check(extra.size >= 8)
        val truth = extra.associate { it.row.id to it.conflict }
        val results = Mode.entries.associateWith { Stats() }
        val fixedCost = if (cost) AdvanceCost(cases, ground) else null
        val changes = if (context) ContextChange(cases, ground) else null
        var possible = 0
        for (step in 1 until extra.size) {
            if ((1..7).any { it * step % extra.size == 0 }) continue
            for (start in extra.indices) {
                fun sample(i: Int) = extra[(start + i * step) % extra.size]
                // У двух строк из одной тройки бывает общая опорная
                // реплика. Такое окно не даёт восьми независимых задач.
                val claims = (0..7).flatMap {
                    val pair = cases[sample(it).row.id.toInt() - 1]
                    listOf(pair.a, pair.b)
                }
                if (claims.distinct().size != claims.size) continue
                val past = (0..3).map { sample(it).let { x -> Past(x.row.id, x.row.kind, x.conflict, x.row.basis) } }
                val windows = Mode.entries.associateWith { mode ->
                    AdvanceQueue.Window(AdvanceQueue.forecast(past, mode))
                }
                for (i in 4..7) {
                    val row = sample(i).row
                    windows.values.forEach { it.offer(row) }
                }
                val choices = windows.mapValues { it.value.finish() }
                val original = choices.getValue(Mode.FIFO).rows
                changes?.measure((4..7).map { sample(it).row })
                fixedCost?.measure((4..7).map { sample(it).row }, { past }, choices, truth)
                // Верхняя граница только для отчёта, после выбора всех очередей.
                if (!sample(5).conflict && (sample(6).conflict || sample(7).conflict)) possible++
                for ((mode, result) in choices) {
                    check(result.rows.size == 2 && result.rows.first() == original.first())
                    results.getValue(mode).add(original, result, truth)
                }
            }
        }
        // Отдельный опыт без готовой истории. При общем основании
        // оставляем только первую пару, даже если вторая интереснее.
        val seen = mutableSetOf<String>()
        val stream = extra.filter {
            val pair = cases[it.row.id.toInt() - 1]
            if (pair.a in seen || pair.b in seen) false else {
                seen.add(pair.a)
                seen.add(pair.b)
                true
            }
        }
        val rolling = Mode.entries.associateWith { Stats() }
        val rollingCost = if (cost) AdvanceCost(cases, ground) else null
        var rollingPossible = 0
        for (start in stream.indices) {
            val history = Mode.entries.associateWith { mutableListOf<Past>() }
            val order = stream.drop(start) + stream.take(start)
            for (batch in order.chunked(4)) {
                val choices = Mode.entries.associateWith { mode ->
                    val booked = AdvanceQueue.forecast(history.getValue(mode), mode)
                    val window = AdvanceQueue.Window(booked)
                    for (candidate in batch) window.offer(candidate.row)
                    window.finish()
                }
                val original = choices.getValue(Mode.FIFO).rows
                rollingCost?.measure(batch.map { it.row }, history::getValue, choices, truth)
                if (batch.size > 2 && !batch[1].conflict && batch.drop(2).any { it.conflict }) rollingPossible++
                for ((mode, result) in choices) {
                    check(result.rows.size == original.size && result.rows.first() == original.first())
                    rolling.getValue(mode).add(original, result, truth)
                    // Разметка видна только после фиксации всех очередей.
                    // У каждого варианта собственные ответы на выбранные пары.
                    for (row in result.rows) {
                        history.getValue(mode).add(Past(row.id, row.kind, truth.getValue(row.id), row.basis))
                    }
                }
            }
        }
        fun verify(rows: Map<Mode, Stats>, limit: Int) {
            val fifo = rows.getValue(Mode.FIFO)
            for (stats in rows.values) {
                check(stats.runs == fifo.runs && stats.outcomes.values.sum() == fifo.runs)
                check(stats.hits - fifo.hits == stats.gained - stats.lost)
                check(stats.better <= limit)
            }
        }
        verify(results, possible)
        verify(rolling, rollingPossible)
        if (changes != null && !cost) return changes.report()
        return buildString {
            appendLine("Всего ${cases.size} · штатных $regular · дополнений ${extra.size} · споров среди них ${truth.values.count { it }}")
            appendLine("Основания ${extra.groupingBy { it.row.basis }.eachCount()}")
            appendLine("Четыре прошлых проверки и четыре новые пары · улучшение возможно в $possible окнах")
            if (fixedCost != null) append(fixedCost.report())
            else for ((mode, stats) in results) appendLine("$mode · ${stats.describe()}")
            appendLine("С нуля · пар и сдвигов ${stream.size} · обратная связь только по выбранным · улучшение возможно в $rollingPossible окнах")
            if (rollingCost != null) append(rollingCost.report())
            else for ((mode, stats) in rolling) appendLine("$mode · ${stats.describe()}")
        }
    }

    private class Stats {
        var runs = 0
        var hits = 0
        var gained = 0
        var lost = 0
        var better = 0
        var worse = 0
        val outcomes = Outcome.entries.associateWith { 0 }.toMutableMap()

        fun add(base: List<PairId>, result: AdvanceQueue.Result, truth: Map<Long, Boolean>) {
            fun score(rows: List<PairId>) = rows.count { truth.getValue(it.id) }
            val change = score(result.rows) - score(base)
            runs++
            hits += score(result.rows)
            if (change > 0) better++
            if (change < 0) worse++
            gained += score(result.rows - base)
            lost += score(base - result.rows)
            outcomes[result.outcome] = outcomes.getValue(result.outcome) + 1
        }

        fun describe(): String {
            check(better - worse == gained - lost)
            return "окон $runs · споров $hits · добавлено $gained, вытеснено $lost · " +
                "лучше $better, хуже $worse · $outcomes"
        }
    }
}
