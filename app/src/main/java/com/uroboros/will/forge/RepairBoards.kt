package com.uroboros.will.forge

/**
 * Один исполнитель. Первая стратегия пробует минимальные правки по тексту.
 * Резервная начинает с опровергшего входа, при необходимости забирает
 * полезную замену первой. Общие только номера открытых примеров и текст правок.
 * Каждый новый вариант заново проходит все обязательные примеры.
 */
internal object RepairBoards {
    enum class Mode { SOLO, OPEN, RELAY }
    enum class Stop { MATCH, EXHAUSTED, BUDGET }
    data class Move(val board: String, val mask: Int, val first: Int, val spent: Int, val failed: Int?)
    /** Пункты графа — проверки на опровержение. Закрыть пункт может любая
     * доска по номеру открытого примера. Пропущенная проверка остаётся в плане. */
    data class Review(val pending: List<String>, val outcome: DebateOutcome) {
        val stalled get() = outcome == DebateOutcome.NO_PROGRESS || outcome == DebateOutcome.BOTH_EMPTY
    }

    fun review(previous: List<String>, a: Map<String, Int?>, b: Map<String, Int?>): Review {
        fun graph(probes: Map<String, Int?>) = ChecklistGraph.Graph(probes.map { (id, example) ->
            ChecklistGraph.Item(id, example != null, ChecklistGraph.Gate.TEST, evidence = example?.let { "№$it" })
        })
        val agreed = ChecklistGraph.reconcile(graph(a), graph(b))
        val next = previous.filterNot { it in agreed.closed }
        return Review(next, DebateRound.outcome(previous, next))
    }

    // В цепочке проверяем все сокращённые планы, в том числе если одна
    // доска не смогла вычислить промежуточное значение.
    private fun shorter(a: Map<String, Int?>, b: Map<String, Int?>): Review {
        val plan = (a.keys + b.keys).toList()
        return review(plan, plan.associateWith { a[it] }, plan.associateWith { b[it] })
    }

    data class Trial(val draft: String?, val moves: List<Move>, val stop: Stop, val limit: Int,
                     val revisions: List<String> = emptyList()) {
        val spent get() = moves.sumOf { it.spent }
        fun describe() = buildString {
            append("Ремонт по примерам · проверок $spent/$limit")
            for (move in moves) {
                val kind = when (move.mask) { 1 -> "первая"; 2 -> "вторая"; else -> "обе" }
                append(" · ${move.board} ($kind), с №${move.first + 1}")
                if (move.failed != null) append(", отказ №${move.failed + 1}")
            }
            for (note in revisions) append(" · $note")
            append(when (stop) {
                Stop.MATCH -> " · кандидат на сборку"
                Stop.BUDGET -> " · лимит проверок"
                Stop.EXHAUSTED -> " · нет решения"
            })
        }
    }

    /** Две одиночные правки одной цепочки. Номера относятся только к открытым
     * входам. Успех на всех входах ещё не доказывает правильность одной правки. */
    data class Joint(val firstFailed: Int?, val secondFailed: Int?, val compensated: Int?,
                     val evaluations: Int, val preferred: Boolean, val review: Review) {
        val bothRefuted get() = firstFailed != null && secondFailed != null
    }

    fun <T : Any> linked(
        rows: List<Pair<T, T>>, original: List<(T) -> T?>, planned: List<(T) -> T>,
        first: Int, second: Int, explicit: Boolean,
        witnesses: Pair<Int, Int>? = null, preferSeparate: Boolean = false,
    ): Joint {
        require(first in original.indices && second in original.indices && first < second)
        require(original.size == planned.size)
        var evaluations = 0
        // Для каждой строки сохраняем значения до и после каждого шага. Если
        // после замены вернулись в ту же точку, оставшийся путь уже известен.
        val traces = rows.mapIndexed { i, row ->
            original.runningFold(row.first) { value, op ->
                evaluations++
                requireNotNull(op(value)) { "Исходную цепочку нельзя проверить на примере №${i + 1}." }
            }
        }
        val failed = rows.indices.filter { traces[it].last() != rows[it].second }
        fun wrong(i: Int, step: Int): Boolean {
            val trace = traces[i]
            evaluations++
            var value = planned[step](trace[step])
            for (j in step + 1 until original.size) {
                if (value == trace[j]) return trace.last() != rows[i].second
                evaluations++
                // Неопределённый ответ не доказывает расхождение.
                value = original[j](value) ?: return false
            }
            return value != rows[i].second
        }

        // После замены первой части уязвимой остаётся вторая и наоборот.
        // Номера берём из текущей задачи. Опыт выбирает лишь порядок проб.
        val distinct = witnesses?.takeIf { (x, y) -> x != y && x in failed && y in failed }
        val preferred = preferSeparate && distinct != null
        fun refute(step: Int, start: Int?): Int? {
            if (start != null && wrong(start, step)) return start
            return failed.firstOrNull { it != start && wrong(it, step) }
        }
        val a = refute(first, distinct?.second.takeIf { preferred })
        val b = refute(second, if (preferred) distinct?.first else a)

        // На верных ответах проверяем, не скрывают ли две ошибки друг друга.
        // Для явного плана сохраняем первое такое место даже при двух отказах.
        var left = a
        var right = b
        var compensation: Int? = null
        for (i in rows.indices) {
            if (traces[i].last() != rows[i].second) continue
            val losesLeft = wrong(i, first)
            if (losesLeft && left == null) left = i
            if (!losesLeft && right != null) continue
            if (wrong(i, second)) {
                if (right == null) right = i
                if (losesLeft) {
                    compensation = i + 1
                    break
                }
            }
        }
        val review = shorter(mapOf("only:$first" to left?.plus(1)), mapOf("only:$second" to right?.plus(1)))
        require(explicit || (failed.isNotEmpty() && review.pending.isEmpty())) {
            "Примеры не подтверждают необходимость обеих правок. Уточните порядок действий или добавьте пример."
        }
        return Joint(left?.plus(1), right?.plus(1), compensation, evaluations, preferred, review)
    }

    data class Chain(val singles: List<Int?>, val omissions: List<Int?>, val evaluations: Int, val review: Review)

    /** А пробует по одной замене в исходнике, Б возвращает по одному старому
     * выражению в исправленную цепочку. Всего 2N вариантов. Для тройки из
     * библиотеки это все непустые собственные подмножества. Более длинные
     * цепочки допустимы только при заданных владельцем промежуточных шагах. */
    fun <T : Any> chain(
        rows: List<Pair<T, T>>, original: List<(T) -> T?>, planned: List<(T) -> T>,
        changed: List<Int>, witnesses: List<Int>, explicit: Boolean,
    ): Chain {
        require(original.size == planned.size && changed.size >= 3 && (explicit || changed.size == 3))
        require(changed == changed.distinct().sorted() && changed.all { it in original.indices })
        require(witnesses.size == changed.size && witnesses.all { it in rows.indices })
        var evaluations = 0
        fun trace(ops: List<(T) -> T?>) = rows.mapIndexed { i, row ->
            ops.runningFold(row.first) { value, op ->
                evaluations++
                requireNotNull(op(value)) { "Не удалось проверить цепочку на примере №${i + 1}." }
            }
        }
        val before = trace(original)
        val after = trace(planned)
        require(rows.indices.all { after[it].last() == rows[it].second })
        val failure = rows.indices.firstOrNull { before[it].last() != rows[it].second }
        fun refute(step: Int, first: Int, omit: Boolean): Int? {
            val traces = if (omit) after else before
            val base = if (omit) planned else original
            val replacement = if (omit) original[step] else planned[step]
            // Повторно считаем только изменившийся участок. Неопределённый
            // результат не служит доказательством отказа на этом входе.
            fun wrong(i: Int): Boolean {
                val path = traces[i]
                evaluations++
                var value = replacement(path[step]) ?: return false
                for (j in step + 1 until base.size) {
                    if (value == path[j]) return path.last() != rows[i].second
                    evaluations++
                    value = base[j](value) ?: return false
                }
                return value != rows[i].second
            }
            return if (wrong(first)) first + 1 else rows.indices.firstOrNull { it != first && wrong(it) }?.plus(1)
        }
        val singles = mutableListOf<Int?>()
        val omissions = mutableListOf<Int?>()
        var start = failure ?: witnesses.first()
        for (i in changed.indices) {
            singles += refute(changed[i], start, false)
            val j = changed.lastIndex - i
            val veto = refute(changed[j], witnesses[j], true)
            omissions += veto
            // Передаём А контрпример от противоположного конца цепочки.
            start = veto?.minus(1) ?: failure ?: witnesses[i]
        }
        omissions.reverse()
        val review = shorter(changed.indices.associate { "only:${changed[it]}" to singles[it] },
            changed.indices.associate { "except:${changed[it]}" to omissions[it] })
        require(explicit || (failure != null && review.pending.isEmpty())) {
            "Примеры не подтверждают необходимость трёх правок. Уточните порядок действий или добавьте пример."
        }
        return Chain(singles, omissions, evaluations, review)
    }

    /** Встречная проверка от требуемого ответа. Только для StringExamples.pair.
     * Добавление второй правки может изменить лишь оставшуюся букву. Отмена
     * первой может вернуть лишь её собственную букву. Смотрим на уже полученный
     * ответ, без вычисления новой функции и без доступа к контрольным входам. */
    private fun contradicts(actual: String, expected: String, fixed: Char, other: Char): Set<Int> {
        if (actual.length != expected.length) return setOf(1, 2, 3)
        var joint = true
        for (i in actual.indices) {
            if (actual[i] == expected[i] || actual[i] == other) continue
            if (expected[i] != fixed) return setOf(1, 2, 3)
            joint = false
        }
        return if (joint) emptySet() else setOf(3)
    }

    /** null означает, что применим прежний поиск одной замены. Вход first
     * получен при проверке оригинала. Стоимость — одно вычисление на одном
     * открытом примере. Компиляции и независимый контроль остаются у ForgeRun. */
    fun trial(code: String, examples: List<StringExamples.Case>, first: Int,
              mode: Mode = Mode.RELAY, budget: Int = 3 * examples.size): Trial? {
        require(examples.size in 1..12 && first in examples.indices && budget in 0..3 * examples.size)
        val positions = StringExamples.pair(code) ?: return null
        val moves = mutableListOf<Move>()
        val notes = mutableListOf<String>()
        fun finish(stop: Stop, draft: String? = null) = Trial(draft, moves, stop, budget, notes)
        var pending = listOf("1", "2", "3")
        val a = pending.associateWithTo(linkedMapOf<String, Int?>()) { null }
        val b = pending.associateWithTo(linkedMapOf<String, Int?>()) { null }
        var remaining = budget
        var mask = 1
        var start = if (mode == Mode.SOLO) 0 else first
        var reserve = false
        while (mask <= 3) {
            if (remaining == 0) return finish(Stop.BUDGET)
            val board = if (reserve) "Б" else "А"
            val chars = code.trim().toCharArray()
            for ((bit, pos) in positions.withIndex()) {
                if (mask and (1 shl bit) != 0) chars[pos] = chars[pos].lowercaseChar()
            }
            val candidate = String(chars)
            val operation = StringExamples.parse(candidate) ?: return finish(Stop.EXHAUSTED)
            val before = remaining
            var failed: Int? = null
            var excluded = emptySet<Int>()
            // Выносим один вопрос вперёд. Остальные идут в порядке владельца.
            for (i in examples.indices) {
                if (remaining == 0) {
                    if (before > 0) moves += Move(board, mask, start, before, null)
                    return finish(Stop.BUDGET)
                }
                val next = if (i == 0) start else if (i <= start) i - 1 else i
                val sample = examples[next]
                remaining--
                val actual = operation(sample.input)
                if (actual != sample.expected) {
                    if (mode == Mode.RELAY && mask != 3) {
                        excluded = contradicts(actual, sample.expected,
                            chars[positions[mask - 1]], chars[positions[2 - mask]].lowercaseChar())
                    }
                    failed = next
                    break
                }
            }
            moves += Move(board, mask, start, before - remaining, failed)
            if (failed == null) return finish(Stop.MATCH, candidate)
            if (mode != Mode.RELAY) {
                mask++
                continue
            }

            val direct = if (reserve) b else a
            val reverse = if (reserve) a else b
            direct[mask.toString()] = failed + 1
            for (id in excluded) reverse[id.toString()] = failed + 1
            // Первая правка устранила исходную ошибку. Вторая в одиночку
            // не меняет ту же букву и не может устранить эту ошибку.
            if (mask == 1 && failed != first) reverse["2"] = first + 1
            val review = review(pending, a, b)
            val next = review.pending
            val reason = when {
                review.stalled -> "нет новых свидетельств"
                next.isEmpty() -> "все варианты опровергнуты"
                next.first() == "3" -> "одной правки мало, осталась совместная"
                "3" !in next -> "обе правки вместе не подходят на №${failed + 1}"
                else -> "остались другая одиночная правка и совместная"
            }
            notes += "Чеклист ${pending.size} → ${next.size} · $reason"
            if (review.stalled || next.isEmpty()) break
            pending = next
            mask = next.first().toInt()
            reserve = !reserve
            start = failed
        }
        return finish(Stop.EXHAUSTED)
    }
}
