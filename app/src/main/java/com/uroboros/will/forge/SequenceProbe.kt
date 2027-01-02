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
        EARLY("мало подтверждений"), MISS("прогноз опровергнут"),
        SURVEY("проверены основания для вопроса");

        val recordable get() = this == VERIFIED || this == NO_GAIN || this == TIE || this == MISS
    }

    data class Measurement(val hit: Boolean?, val spent: Int, val cut: Boolean = false)
    /** Только исходы учебных сравнений в фиксированном порядке. Сверка
     * на отложенных примерах не попадает в ленту даже при отзыве. */
    data class Trace(val bits: String, val stop: Stop) {
        init {
            require(bits.length in 1..ForgeCore.Profile.MOBILE.budget && bits.all { it == '0' || it == '1' })
            require(stop.recordable || stop == Stop.SURVEY)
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

/**
 * Контрпример к достаточности обычной пробы. Один исходный пример
 * предлагает несколько продолжений, но может дать не более одного голоса.
 * Обычное совпадение само по себе ничего не доказывает. Нужен также
 * перепроверенный свидетель различия на тех же действиях.
 */
internal object ProbeCuriosity {
    data class Question<K, C>(val topic: K, val misses: List<C>)
    data class Survey<K, C>(
        val questions: List<Question<K, C>>, val spent: Int, val status: String,
        val complete: Boolean, val restored: Int = 0,
    )

    fun <K : Any, C : Any, H : Any, I : Any> survey(
        sources: List<List<C>>, ideas: List<H>, topic: (C) -> K,
        predict: (H, C) -> I?, budget: Int = ForgeCore.Profile.MOBILE.budget,
        allowed: () -> Boolean = { true }, prior: ProbeResearch.Trace? = null,
        save: (ProbeResearch.Trace) -> Unit = {},
        observe: (C, Int) -> ProbeResearch.Measurement,
    ): Survey<K, C> {
        require(budget in 0..ForgeCore.Profile.MOBILE.budget)
        require(prior == null || prior.stop == ProbeResearch.Stop.SURVEY)
        var spent = 0
        fun stop(reason: String) = Survey<K, C>(emptyList(), spent, reason, false)
        if (budget == 0) return stop("исчерпан запас проб")
        val live = ideas.distinct()
        val evidence = linkedMapOf<K, MutableList<C>>()
        val used = mutableSetOf<C>()
        val trace = StringBuilder()
        for (variants in sources.distinctBy { it.toSet() }) {
            if (!allowed()) return stop("исследование остановлено")
            val offer = ForgeQuestions.byCoverage(live, variants, predict) ?: continue
            val row = offer.input
            if (!used.add(row)) continue
            val left = budget - spent
            if (left == 0 || trace.length >= budget) return stop("исчерпан запас проб")
            val hit = if (prior != null) {
                requireNotNull(prior.bits.getOrNull(trace.length)) == '1'
            } else {
                if (!allowed()) return stop("исследование остановлено")
                val check = observe(row, left)
                require(check.spent in 0..left && (check.spent > 0 || check.cut))
                spent += check.spent
                if (check.cut) return stop("исчерпан запас проб")
                check.hit ?: return stop("неполное измерение")
            }
            trace.append(if (hit) '1' else '0')
            if (hit) evidence.getOrPut(topic(row)) { mutableListOf() }.add(row)
        }
        if (!allowed()) return stop("исследование остановлено")
        if (prior != null) require(prior.bits == trace.toString())
        if (trace.isNotEmpty()) save(ProbeResearch.Trace(trace.toString(), ProbeResearch.Stop.SURVEY))
        // Три разных промаха, как три разных основания в LessonPriority.
        val tasks = evidence.mapNotNull { (key, rows) ->
            if (rows.size < 3) null else Question(key, rows.toList())
        }
        val status = if (tasks.isEmpty()) "нет повторяющегося пропуска" else "есть повторяющиеся пропуски"
        return Survey(tasks, spent, status, true, if (prior == null) 0 else trace.length)
    }

    /** Одна и та же постановка вопроса для разных предметных областей.
     * Группы и словарь известны заранее. Отложенные примеры не участвуют
     * ни в выборе продолжения, ни в отсеве способов. */
    class Series(
        private val past: Map<String, ProbeResearch.Trace>, private val allowed: () -> Boolean,
        private val save: (String, ProbeResearch.Trace) -> Unit,
    ) {
        private val log = StringBuilder()
        override fun toString() = log.toString()

        fun <C : Any, H : Any, I : Any> run(
            name: String, sources: List<List<C>>, fresh: List<C>, ideas: List<H>,
            ordinary: (C) -> I, make: (C, H) -> I, label: (H) -> String,
            observe: (C, I, Int) -> ProbeResearch.Measurement,
        ): Finding<H>? {
            if (!allowed()) return null
            val key = ForgeIntake.checklistRef("survey|$name|$sources|$ideas")
            val survey = survey(sources, ideas, { name }, { h, row -> make(row, h) },
                allowed = allowed, prior = past[key], save = { save(key, it) }) { row, left ->
                var spent = 0
                val base = ordinary(row)
                val inputs = (listOf(base) + ideas.map { make(row, it) }).distinct()
                for (input in inputs) {
                    if (!allowed() || spent == left) return@survey ProbeResearch.Measurement(null, spent, true)
                    val result = observe(row, input, left - spent)
                    require(result.spent in 1..left - spent || result.cut && result.spent == 0)
                    spent += result.spent
                    if (result.hit == null || result.cut) return@survey result.copy(spent = spent)
                    if (result.hit) return@survey ProbeResearch.Measurement(input != base, spent)
                }
                ProbeResearch.Measurement(false, spent)
            }
            if (!survey.complete || !allowed()) return null
            val misses = survey.questions.singleOrNull()?.misses.orEmpty()
            log.append("\n$name · ").append(survey.status)
            if (survey.restored > 0) log.append(". Из памяти — ").append(survey.restored)
            log.append(". Проверок с повторами — ").append(survey.spent).append(".")
            if (misses.isEmpty()) return Finding(null)
            val trial = ForgeIntake.checklistRef("study|$name|$misses|$fresh|$ideas")
            val book = ProbeResearch.study(misses, fresh, ideas, ordinary, make, prior = past[trial],
                save = { save(trial, it) }) { row, input, left ->
                if (!allowed()) ProbeResearch.Measurement(null, 0, true) else observe(row, input, left)
            }
            if (!allowed() || !book.stop.recordable) return null
            log.append(" Пропусков — ${misses.size}. ")
            book.method?.let { log.append(label(it)).append(", ") }
            log.append(book.describe())
            return Finding(book.method)
        }
    }

    /** Пустой метод означает завершённый опыт без права переноса. */
    data class Finding<H>(val method: H?)
}
