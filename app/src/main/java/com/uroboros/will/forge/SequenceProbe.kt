package com.uroboros.will.forge

/**
 * Ищем опровержения сразу нескольких допущений о цепочке. Меняем только
 * одно условие за раз. Наблюдатель каждый раз начинает с исходного состояния
 * и работает только на данных. Не вызываем рабочие действия и не выдаём допуск.
 */
internal object SequenceProbe {
    enum class Change { SWAP, OMIT, REPEAT }
    data class Edit(val kind: Change, val index: Int) {
        fun <S> apply(steps: List<S>) = steps.toMutableList().apply {
            when (kind) {
                Change.SWAP -> add(index, removeAt(index + 1))
                Change.OMIT -> removeAt(index)
                Change.REPEAT -> add(index, get(index))
            }
        }
    }

    data class Witness<I, O>(val edit: Edit, val input: I, val before: O, val after: O)
    data class Report<I, O>(
        val found: List<Witness<I, O>>, val spent: Int, val cut: Boolean, val unknown: Int,
        val forecast: RepairMirror.Check? = null,
    ) {
        fun measurement() = ProbeResearch.Measurement(
            found.isNotEmpty().takeIf { unknown == 0 && !cut }, spent, cut)
    }

    /** Не более одного свидетельства на вид изменения. Одинаковые ответы
     * на выбранных входах никогда не дают права выкинуть или переставить шаг. */
    fun <S, I : Any, O : Any> inspect(
        steps: List<S>, inputs: List<I>, kinds: Set<Change>,
        budget: Int = ForgeCore.Profile.MOBILE.budget,
        relevant: (Edit) -> Boolean = { true },
        observe: (List<S>, I) -> O?
    ): Report<I, O> {
        require(budget in 0..ForgeCore.Profile.MOBILE.budget)
        var spent = 0
        var unknown = 0
        val found = linkedMapOf<Change, Witness<I, O>>()
        fun finish(cut: Boolean) = Report(found.values.toList(), spent, cut, unknown)
        if (steps.isEmpty() || inputs.isEmpty() || kinds.isEmpty()) return finish(false)
        if (steps.size > budget) return finish(true)
        val edits = steps.indices.flatMap { i ->
            kinds.mapNotNull { kind ->
                if (kind == Change.SWAP && i == steps.lastIndex) null else Edit(kind, i).takeIf(relevant)
            }
        }
        if (edits.isEmpty()) return finish(false)
        val possible = edits.map { it.kind }.toSet()
        for (input in inputs) {
            if (spent >= budget) return finish(true)
            spent++
            val before = observe(steps, input)
            if (before == null) { unknown++; continue }
            for (edit in edits) {
                if (edit.kind in found) continue
                if (spent >= budget) return finish(true)
                spent++
                val changed = edit.apply(steps)
                val after = observe(changed, input)
                if (after == null) { unknown++; continue }
                if (before == after) continue
                // Перепроверяем обе стороны. Обрыв пары не считается свидетельством.
                if (budget - spent < 2) return finish(true)
                spent += 2
                val repeatBefore = observe(steps, input)
                val repeatAfter = observe(changed, input)
                if (before != repeatBefore || after != repeatAfter) { unknown++; continue }
                found[edit.kind] = Witness(edit, input, before, after)
                if (found.keys.containsAll(possible)) return finish(false)
            }
        }
        return finish(false)
    }
}

/**
 * Ищем дополнительную пробу на серии пропусков. C — независимый учебный случай,
 * H — способ построить пробу, I — её вход. Измеритель работает только на модели
 * и учитывает повтор. Ни входы заказа, ни его контроль сюда не передаются.
 * Результат пригоден для той же задачи наблюдения в этой версии процесса.
 */
internal object ProbeResearch {
    enum class Stop(val note: String) {
        VERIFIED("прогноз подтвердился"), DUPLICATE("примеры повторяются"),
        LIMIT("не хватило проб"), UNKNOWN("неполное измерение"),
        NO_GAIN("нет устойчивого выигрыша"), TIE("осталось несколько способов"),
        EARLY("мало подтверждений"), MISS("прогноз опровергнут");

        val recordable get() = this == VERIFIED || this == NO_GAIN || this == TIE || this == MISS
    }

    data class Measurement(val hit: Boolean?, val spent: Int, val cut: Boolean = false)
    /** Только исходы учебных сравнений в фиксированном порядке. Сверка
     * на отложенных примерах не попадает в ленту даже при отзыве. */
    data class Trace(val bits: String, val stop: Stop) {
        init {
            require(bits.length in 1..ForgeCore.Profile.MOBILE.budget && bits.all { it == '0' || it == '1' })
            require(stop.recordable)
        }
    }

    data class Book<H : Any>(
        val method: H?, val rejected: Set<H>, val checks: List<RepairMirror.Check>,
        val spent: Int, val stop: Stop, val restored: Int = 0,
    ) {
        fun describe() = stop.note + (if (restored > 0) ". Из памяти — " + restored else "") + ". Замеров с повторами — " + spent +
            ", отклонено способов — " + rejected.size + "." +
            if (checks.isEmpty()) " До сверки не дошло." else " Сверка на новых примерах — " +
                checks.count { it.verdict == "MATCH" } + " из " + checks.size + "."
    }

    /** Случаи сравниваем по содержимому. Один вход для нескольких гипотез
     * на одной задаче измеряем один раз. Он не даёт ещё одного голоса.
     * Предел относится ко всей серии, включая обычную пробу и сверку. */
    fun <C : Any, H : Any, I : Any> study(
        train: List<C>, fresh: List<C>, ideas: List<H>, standard: (C) -> I, make: (C, H) -> I,
        budget: Int = ForgeCore.Profile.MOBILE.budget,
        prior: Trace? = null, save: (Trace) -> Unit = {}, measure: (C, I, Int) -> Measurement,
    ): Book<H> {
        require(budget in 0..ForgeCore.Profile.MOBILE.budget)
        var spent = 0
        val rejected = linkedSetOf<H>()
        val checks = mutableListOf<RepairMirror.Check>()
        val training = StringBuilder()
        fun finish(stop: Stop, method: H? = null): Book<H> {
            // Порядок измерений нужен для восстановления. Равенство выводов
            // на переставленном словаре от порядка измерений не зависит.
            if (stop.recordable && training.isNotEmpty()) {
                val trace = Trace(training.toString(), stop)
                if (prior != null) {
                    require(prior.bits == trace.bits)
                    require(stop == prior.stop || (prior.stop == Stop.VERIFIED && stop == Stop.MISS))
                }
                save(trace)
            }
            return Book(method, rejected.toSet(), checks.toList(), spent, stop,
                if (prior == null) 0 else training.length)
        }
        if (ideas.size > budget || train.size > budget || fresh.size > budget) return finish(Stop.LIMIT)
        if (train.isEmpty() || fresh.isEmpty()) return finish(Stop.EARLY)
        if (ideas.isEmpty()) return finish(Stop.NO_GAIN)
        if ((train + fresh).distinct().size != train.size + fresh.size) return finish(Stop.DUPLICATE)
        val active = ideas.distinct().toMutableList()
        val priority = ForgeCore.LessonPriority<H, Boolean>(setOf(true))
        val choices = listOf(false, true)
        var failure = Stop.UNKNOWN
        fun read(row: C, x: I): Boolean? {
            val left = budget - spent
            if (left == 0) { failure = Stop.LIMIT; return null }
            val result = measure(row, x, left)
            require(result.spent in 0..left && (result.spent > 0 || result.cut))
            spent += result.spent
            if (result.cut) { failure = Stop.LIMIT; return null }
            return result.hit
        }

        fun lesson(row: C, x: I): Boolean? {
            if (training.length >= budget) { failure = Stop.LIMIT; return null }
            val hit = if (prior == null) read(row, x) ?: return null
                else requireNotNull(prior.bits.getOrNull(training.length)) == '1'
            training.append(if (hit) '1' else '0')
            return hit
        }

        for (row in train) {
            val base = standard(row)
            val known = lesson(row, base) ?: return finish(failure)
            if (known) continue
            val seen = mutableMapOf(base to false)
            val it = active.iterator()
            while (it.hasNext()) {
                val method = it.next()
                val turn = priority.Turn(method, choices)
                val x = make(row, method)
                val hit = seen.getOrPut(x) { lesson(row, x) ?: return finish(failure) }
                turn.verified(hit, startedEmpty = true)
                if (!hit) {
                    rejected.add(method)
                    it.remove()
                }
            }
            if (active.isEmpty()) return finish(Stop.NO_GAIN)
        }
        // Закрываем выбор до первого нового наблюдения. При промахе
        // не подбираем другую гипотезу на той же проверочной серии.
        val winner = active.singleOrNull() ?: return finish(Stop.TIE)
        // Отзыв относится к тому же словарю и тем же примерам. Нельзя
        // получить ещё один голос, просто открыв приложение заново.
        if (prior?.stop == Stop.MISS) {
            rejected.add(winner)
            return finish(Stop.MISS)
        }
        for (row in fresh) {
            val turn = priority.Turn(winner, choices)
            val forecast = choices[turn.order.first()]
            if (!forecast) return finish(Stop.EARLY)
            val base = standard(row)
            val old = read(row, base)
            val actual = when (old) {
                null -> null
                true -> false
                false -> make(row, winner).let { if (it == base) false else read(row, it) }
            }
            checks += RepairMirror.Check(forecast, actual)
            if (actual == null) { turn.veto(); return finish(failure) }
            turn.verified(actual, startedEmpty = true)
            if (!actual) {
                rejected.add(winner)
                return finish(Stop.MISS)
            }
        }
        return finish(Stop.VERIFIED, winner)
    }
}
