package com.uroboros.will.forge

/**
 * L1. Конечный поиск по заменам и позициям шаблона. Для замен начало преобразует входы, окончание
 * хранит образ каждого символа. Потеря различия необратима только в этом языке.
 * Ни модель, ни исходник Kotlin здесь не исполняются. Все пределы объявленные.
 */
internal object ForgeCore {
    enum class Profile(val maxSteps: Int, val budget: Int, val cache: Int) {
        MOBILE(2, 43, 0), DESKTOP(7, 50_000, 256)
    }

    /** Каждая пара в rules — исходный и конечный символ одной разрешённой замены. */
    data class Task(val alphabet: String, val input: String, val goal: String, val rules: String, val steps: Int) {
        init {
            require(alphabet.length in 1..8 && alphabet.toSet().size == alphabet.length)
            require(alphabet.none { it.isSurrogate() })
            require(input.length in 1..8 && input.length == goal.length)
            require(input.toSet().size == input.length)
            require(rules.length in 2..24 && rules.length % 2 == 0)
            require((input + goal + rules).all { it in alphabet })
            require(steps in 0..7)
        }
    }

    enum class Status { MATCH, EXHAUSTED, BUDGET }
    data class Failure(val input: Char, val expected: Char, val actual: Char)
    data class Result(
        val status: Status,
        val program: List<String>,
        val nodes: Int,
        val checks: Int,
        val rejected: Int,
        val reused: Int,
        val forward: Int,
        val backward: Int,
        val failures: List<Failure>,
    )

    private data class Position(val start: String, val end: String, val gap: Int)

    /** Для слитых входов должна остаться единая цель. Каждый класс, ещё
     * не попавший в свой прообраз, требует хотя бы одной отдельной операции. */
    private fun possible(task: Task, goal: String, start: String, end: String, gap: Int): Boolean {
        var need = 0
        for (i in start.indices) {
            val x = start[i]
            val target = goal[i]
            val first = start.indexOf(x)
            if (first != i) {
                if (goal[first] != target) return false
            } else {
                if (target !in end) return false
                if (end[task.alphabet.indexOf(x)] != target && ++need > gap) return false
            }
        }
        return true
    }

    /**
     * На телефоне все условия доступны сразу. В расширенном режиме можно
     * начать с одного и возвращать первое расхождение следующему проходу.
     * Результат MATCH ограничен переданными парами. Нужна отдельная приёмка.
     */
    fun solve(task: Task, profile: Profile, budget: Int = profile.budget,
              feedback: Boolean = profile == Profile.DESKTOP): Result {
        require(task.steps <= profile.maxSteps && budget in 0..profile.budget)
        require(profile != Profile.MOBILE || (!feedback && task.rules.length <= 12))
        val rules = task.rules.chunked(2)
        val path = IntArray(task.steps)
        var nodes = 0
        var checks = 0
        var rejected = 0
        var reused = 0
        var forward = 0
        var backward = 0
        var cut = false
        val failures = mutableListOf<Failure>()
        fun finish(status: Status) = Result(status,
            if (status == Status.MATCH) path.map { rules[it] } else emptyList(),
            nodes, checks, rejected, reused, forward, backward, failures.toList())

        var known = if (feedback) 1 else (1 shl task.input.length) - 1
        while (true) {
            val input = task.input.filterIndexed { i, _ -> known and (1 shl i) != 0 }
            val goal = task.goal.filterIndexed { i, _ -> known and (1 shl i) != 0 }
            // Новое требование меняет смысл ключа. Область таблицы — один проход.
            val left = input.length < task.input.length
            val dead = if (profile.cache > 0) HashSet<Position>() else null
            fun visit(start: String, end: String, gap: Int): Boolean {
                if (nodes >= budget) { cut = true; return false }
                nodes++
                if (!possible(task, goal, start, end, gap)) { rejected++; return false }
                if (gap == 0) return true
                val key = if (dead != null) Position(start, end, gap) else null
                if (dead != null && key != null && key in dead) { reused++; return false }
                if (left) forward++ else backward++
                for ((i, rule) in rules.withIndex()) {
                    path[if (left) task.steps - gap else gap - 1] = i
                    val found = if (left) {
                        visit(start.replace(rule[0], rule[1]), end, gap - 1)
                    } else {
                        // При добавлении x → y перед окончанием S меняется только S[x].
                        val to = end[task.alphabet.indexOf(rule[1])]
                        val next = end.toCharArray()
                        next[task.alphabet.indexOf(rule[0])] = to
                        visit(start, String(next), gap - 1)
                    }
                    if (found || cut) return found
                }
                // Бюджет и незавершённый обход никогда не дают опровержения.
                if (dead != null && key != null && dead.size < profile.cache) dead.add(key)
                return false
            }
            if (!visit(input, task.alphabet, task.steps))
                return finish(if (cut) Status.BUDGET else Status.EXHAUSTED)
            checks++
            var actual = task.input
            for (i in path) actual = actual.replace(rules[i][0], rules[i][1])
            val bad = actual.indices.firstOrNull { actual[it] != task.goal[it] }
                ?: return finish(Status.MATCH)
            check(known and (1 shl bad) == 0)
            failures += Failure(task.input[bad], task.goal[bad], actual[bad])
            known = known or (1 shl bad)
        }
    }

    /**
     * L1. Сравнение двух проведённых проб при смене одного условия.
     * Ключ задаёт общую задачу, редакцию и способ наблюдения. Вызывающая
     * сторона перечисляет все переменные условия. Скрытых различий этот
     * расчёт обнаружить не может. Источники и исходные пробы сохраняются.
     */
    object MatchedProbe {
        data class Trial<K : Any, F : Any>(
            val key: K, val source: String, val conditions: Map<F, String>, val failed: Boolean?,
        )

        enum class Effect { INCOMPARABLE, UNOBSERVED, BOTH_PASS, BOTH_FAIL, APPEARED, CLEARED }

        fun <K : Any, F : Any> compare(a: Trial<K, F>, b: Trial<K, F>, change: F): Effect {
            if (a.key != b.key || a.source.isBlank() || b.source.isBlank() || a.source == b.source ||
                a.conditions.keys != b.conditions.keys || change !in a.conditions ||
                a.conditions.values.any { it.isBlank() } || b.conditions.values.any { it.isBlank() } ||
                a.conditions[change] == b.conditions[change] ||
                a.conditions.any { (key, value) -> key != change && b.conditions[key] != value })
                return Effect.INCOMPARABLE
            if (a.failed == null || b.failed == null) return Effect.UNOBSERVED
            return when {
                a.failed && b.failed -> Effect.BOTH_FAIL
                a.failed -> Effect.CLEARED
                b.failed -> Effect.APPEARED
                else -> Effect.BOTH_PASS
            }
        }
    }

    /** Опыт живёт в одном сеансе. Сравнение запоминает предложение до
     * поступления ответа, даже если его пока нельзя применять. Вызывающий
     * код отвечает за независимость и однократность свидетельств. */
    class LessonPriority<K : Any, T : Any>(private val teachable: Set<T>) {
        private val experience = mutableMapOf<K, T>()
        private data class Comparison<K, T>(val key: K, val axes: List<T>, val suggested: T)
        private val wins = mutableMapOf<Comparison<K, T>, Int>()
        // Два выигрыша — условие опыта по образцу библиотеки каскадов P05.
        private val requiredWins = 2

        inner class Turn(private val key: K, private val axes: List<T>) {
            private val comparison: Comparison<K, T>?
            val order: List<Int>
            init {
                // Один ранний ход при равном отсеве. Сам вопрос подсказку
                // не продлевает. На другой теме опыт не расходуется.
                val hint = experience[key]?.takeIf { axes.size > 1 && it in axes }
                if (hint != null) experience.remove(key)
                comparison = hint?.takeIf { it != axes.first() }?.let { Comparison(key, axes, it) }
                val first = comparison?.takeIf { wins.getOrDefault(it, 0) >= requiredWins }?.suggested
                order = axes.indices.sortedBy { axes[it] != first }
            }

            fun verified(cause: T?, startedEmpty: Boolean): Boolean {
                // Если к первому вопросу уже были ответы, сравнение нечестное.
                comparison?.takeIf { startedEmpty }?.let { choice ->
                    when (cause) {
                        axes.first() -> wins.remove(choice)
                        choice.suggested -> wins[choice] = (wins.getOrDefault(choice, 0) + 1).coerceAtMost(requiredWins)
                        else -> Unit
                    }
                }
                if (cause !in teachable) return false
                experience[key] = checkNotNull(cause)
                return true
            }

            fun veto() {
                experience.remove(key)
                comparison?.let { wins.remove(it) }
            }
        }
    }

    enum class Decision { UNIQUE, AMBIGUOUS, EXHAUSTED, BUDGET }
    data class Selection(val decision: Decision, val picks: List<Int>, val nodes: Int, val rejected: Int)

    private data class Pool(
        val options: List<List<Int>>, val nodes: Int, val rejected: Int, val cut: Boolean,
    ) {
        fun selection(left: List<List<Int>> = options, incomplete: Boolean = cut): Selection {
            val decision = when {
                incomplete -> Decision.BUDGET
                left.isEmpty() -> Decision.EXHAUSTED
                left.size == 1 -> Decision.UNIQUE
                else -> Decision.AMBIGUOUS
            }
            return Selection(decision, if (decision == Decision.UNIQUE) left.single() else emptyList(),
                nodes, rejected)
        }
    }

    /** Без проверяющего второе решение уже устанавливает неоднозначность. */
    fun select(widths: List<Int>, profile: Profile, budget: Int = profile.budget,
               possible: (List<Int>) -> Boolean): Selection =
        enumerate(widths, profile, budget, 2, possible).selection()

    private fun enumerate(widths: List<Int>, profile: Profile, budget: Int, stopAt: Int,
                          possible: (List<Int>) -> Boolean): Pool {
        require(widths.size in 1..7 && widths.all { it in 1..12 })
        require(budget in 0..profile.budget)
        var nodes = 0
        var rejected = 0
        var cut = false
        val options = mutableListOf<List<Int>>()
        fun visit(prefix: List<Int>) {
            if (nodes >= budget) { cut = true; return }
            nodes++
            if (!possible(prefix)) {
                rejected++
                return
            }
            if (prefix.size == widths.size) {
                options += prefix
                return
            }
            for (i in 0 until widths[prefix.size]) {
                visit(prefix + i)
                if (cut || options.size >= stopAt) return
            }
        }
        visit(emptyList())
        return Pool(options, nodes, rejected, cut)
    }

    /** Оценка относится к оставшейся части обхода. Только когда все встречи
     * обязательны и им заведомо тесно, оплачиваем дополнительные условия
     * из того же остатка. Отказ условия должен доказывать невозможность. */
    data class Review(
        val required: Int, val available: Int, val cost: Int, val excluded: Int, val reserve: Int = 0,
        val observed: Boolean = false,
    ) {
        val tooMany get() = required - excluded > available - cost
    }

    class Remaining(val count: Int, val deferred: ((Int, Int) -> Boolean)? = null,
                    val possible: (Int, Int) -> Boolean)

    class Screen private constructor(val review: Review, val possible: (Int, Int) -> Boolean,
                                     val deferred: ((Int, Int) -> Boolean)?) {
        companion object {
            /** Для повторных переходов число исключений известно заранее.
             * Меняем способ проверки только при строгой экономии узлов. */
            fun observed(required: Int, available: Int, cost: Int, excluded: Int,
                         possible: (Int, Int) -> Boolean): Screen? {
                require(required >= 0 && available >= 0 && cost >= 0 && excluded in 0..required)
                if (excluded <= cost || cost > available) return null
                return Screen(Review(required, available, cost, excluded, observed = true), possible, null)
            }

            fun prepare(required: Int, available: Int, cost: Int, reserve: Int = 0, build: () -> Remaining): Screen? {
                require(required >= 0 && cost > 0 && reserve >= 0)
                // Резерв влияет на выбор способа, но не вычитается из оплаты
                // реальных действий и не увеличивает общий предел.
                if (required <= available - reserve || cost > available) return null
                val rest = build()
                require(rest.count in 0..required)
                return Screen(Review(required, available, cost, required - rest.count, minOf(available, reserve)),
                    rest.possible, rest.deferred)
            }
        }
    }

    data class Witness<I, A>(val input: I, val answers: List<A>, val required: A, val left: Int)
    data class Trial<I, A>(
        val selection: Selection, val candidates: Int, val probes: Int, val evaluations: Int,
        val witnesses: List<Witness<I, A>>, val review: Review? = null,
    )

    data class Meeting<I, A>(
        val trial: Trial<I, A>, val forward: Int, val backward: Int, val fromInput: Boolean,
        val question: I?,
    )

    /**
     * Две половины программы задаются номерами. Меньшая сторона первой строит
     * индекс, встречная читает только совпавшие ключи. Ключ — необходимое условие.
     * Каждая принятая пара проходит полную сверку. Единица бюджета — построение половины,
     * сверка пары или прогноз одного ответа на различающем входе.
     */
    fun <K, I : Any, A : Any> meet(
        starts: Int, ends: Int, profile: Profile, budget: Int = profile.budget,
        screen: Screen? = null, keepEnd: ((Int) -> Boolean)? = null,
        endKey: ((Int) -> K?)? = null,
        forward: (Int) -> K, backward: (Int) -> K, accepts: (Int, Int) -> Boolean,
        inputs: Sequence<I>, predict: (Int, Int, I) -> A,
    ): Meeting<I, A> {
        require(starts in 0..profile.budget && ends in 0..profile.budget && budget in 0..profile.budget)
        val fromInput = starts <= ends
        val index = HashMap<K, MutableList<Int>>()
        val pairs = mutableListOf<List<Int>>()
        var left = 0
        var right = 0
        var nodes = screen?.review?.cost ?: 0
        require(nodes <= budget)
        var rejected = 0
        fun collect(): Boolean {
            if (starts == 0 || ends == 0) return true
            // Отсев уже оплачен. Пустое множество встреч не требует двух индексов.
            if (screen?.review?.excluded == starts * ends) {
                rejected = starts * ends
                return true
            }
            if (screen != null && screen.review.tooMany) {
                rejected = screen.review.excluded
                return false
            }
            for (building in listOf(true, false)) {
                val front = building == fromInput
                for (i in 0 until (if (front) starts else ends)) {
                    // Прямой индекс уже полон. Платим только за окончания,
                    // для которых ещё возможна встреча с этим индексом.
                    if (!building && !front && keepEnd?.invoke(i) == false) {
                        rejected += starts
                        continue
                    }
                    // Прямой проход иногда уже получил точный ключ окончания.
                    // Каждую встречу по-прежнему оплачиваем и проверяем отдельно.
                    val ready = if (!building && !front) endKey?.invoke(i) else null
                    val key = ready ?: run {
                        if (nodes >= budget) return false
                        nodes++
                        if (front) { left++; forward(i) } else { right++; backward(i) }
                    }
                    if (building) {
                        index.getOrPut(key) { mutableListOf() }.add(i)
                        continue
                    }
                    val hits = index[key].orEmpty()
                    rejected += (if (front) ends else starts) - hits.size
                    for (j in hits) {
                        val a = if (front) i else j
                        val b = if (front) j else i
                        if (screen != null && !screen.possible(a, b)) {
                            rejected++
                            continue
                        }
                        if (nodes >= budget) return false
                        nodes++
                        if (accepts(a, b)) pairs.add(listOf(a, b)) else rejected++
                    }
                }
            }
            return true
        }
        val complete = collect()
        var question: I? = null
        val trial = resolve(Pool(pairs, nodes, rejected, !complete), budget, inputs,
            { picks, x -> predict(picks[0], picks[1], x) },
            { x -> question = x; null }, stopOnUnknown = true)
        return Meeting(trial.copy(review = screen?.review), left, right, fromInput, question)
    }

    /**
     * Когда оплаченный индекс точно задал все совпадения, для вопроса
     * достаточно независимо сверить два из них. Выбор программы здесь
     * запрещён. Прежним вопросам оставляем ровно прежний срок, включая
     * возможное расхождение посреди неполной последней пробы.
     */
    internal fun <I : Any, A : Any> confirmedQuestion(
        options: List<List<Int>>, review: Review, fromInput: Boolean, budget: Int,
        accepts: (Int, Int) -> Boolean, inputs: Sequence<I>, extra: I,
        predict: (Int, Int, I) -> A,
    ): Meeting<I, A> {
        require(options.size >= 2 && options.size == review.required - review.excluded)
        val room = review.available - review.cost - options.size
        val witnesses = listOf(options.first(), options.last())
        val verify = if (room >= 2) options else witnesses
        val nodes = review.cost + verify.size
        require(nodes + maxOf(0, room) + 2 <= budget)
        fun finish(decision: Decision, probes: Int, evaluations: Int, question: I?) =
            Meeting(Trial<I, A>(Selection(decision, emptyList(), nodes, review.excluded),
                options.size, probes, evaluations, emptyList(), review), 0, 0, fromInput, question)
        if (!verify.all { accepts(it[0], it[1]) }) return finish(Decision.BUDGET, 0, 0, null)
        var used = 0
        var probes = 0
        fun answer(p: List<Int>, x: I) = predict(p[0], p[1], x)
        if (room >= 2) {
            var question: I? = null
            val prior = resolve(Pool(options, nodes, review.excluded, false), nodes + room, inputs,
                ::answer, { x -> question = x; null }, stopOnUnknown = true)
            if (question != null) return Meeting(prior.copy(review = review), 0, 0, fromInput, question)
            used = prior.evaluations
            probes = prior.probes
        }
        val ask = extra.takeIf { answer(options.first(), it) != answer(options.last(), it) }
        return finish(Decision.AMBIGUOUS, probes + 1, used + 2, ask)
    }

    /**
     * Проверяющая сторона получает только варианты, прошедшие первичный отсев.
     * Один узел, один прогноз одного варианта и один запрос к правилу стоят по
     * единице общего бюджета. Правило запрашиваем только при расхождении.
     * null означает отсутствие ответа. Уже исключённые варианты не возвращаются.
     * Для вопроса в чате stopOnUnknown останавливает поиск на первом расхождении.
     * В этом режиме required только сохраняет вопрос и не сообщает ответ.
     */
    fun <I, A : Any> distinguish(
        widths: List<Int>, profile: Profile, budget: Int = profile.budget,
        possible: (List<Int>) -> Boolean, inputs: Sequence<I>,
        predict: (List<Int>, I) -> A, required: (I) -> A?,
        stopOnUnknown: Boolean = false,
    ): Trial<I, A> {
        val pool = enumerate(widths, profile, budget, Int.MAX_VALUE, possible)
        return resolve(pool, budget, inputs, predict, required, stopOnUnknown)
    }

    /**
     * Пары полностью проверены и отвергнуты как готовые ответы. Для каждой
     * сохранённой пары оплачиваем только продолжения. Неполный обход никогда
     * не даёт UNIQUE, даже если на последнем доступном узле был успех.
     */
    internal fun <I, A : Any> extendPairs(
        pairs: Trial<I, A>, prefixes: List<List<Int>>, width: Int, profile: Profile, budget: Int,
        idempotent: Set<Int>, screen: Screen?,
        accepts: (List<Int>) -> Boolean, inputs: Sequence<I>, predict: (List<Int>, I) -> A,
        required: (I) -> A?, refuted: ((List<Int>, Int) -> Boolean)? = null,
        known: ((List<Int>, I) -> A?)? = null,
    ): Trial<I, A> {
        require(pairs.selection.decision == Decision.EXHAUSTED && pairs.evaluations == 0)
        require(width in 1..12 && pairs.selection.nodes == 1 + width + width * width)
        require(budget in pairs.selection.nodes..profile.budget)
        require(prefixes.size <= width * width && prefixes.distinct().size == prefixes.size &&
            prefixes.all { it.size == 2 && it.all { index -> index in 0 until width } })
        var nodes = pairs.selection.nodes + (screen?.review?.cost ?: 0)
        require(nodes <= budget)
        var rejected = pairs.selection.rejected
        val options = mutableListOf<List<Int>>()
        var review = screen?.review
        val deferred = mutableListOf<List<Int>>()
        fun finish(cut: Boolean) = resolve(Pool(options, nodes, rejected, cut), budget,
            inputs, predict, required, stopOnUnknown = true, known = known).copy(review = review)
        if (screen != null && screen.review.tooMany) {
            rejected += screen.review.excluded
            return finish(true)
        }
        for ((index, prefix) in prefixes.withIndex()) for (i in 0 until width) {
            // Такая тройка в точности равна уже отвергнутой паре.
            if (i == prefix.last() && i in idempotent) continue
            if (screen != null && !screen.possible(index, i)) {
                rejected++
                continue
            }
            val path = prefix + i
            if (screen?.deferred?.invoke(index, i) == true || refuted?.invoke(prefix, i) == true) {
                deferred += path
                continue
            }
            if (nodes == budget) return finish(true)
            nodes++
            if (accepts(path)) options += path else rejected++
        }
        // Для отложенных продолжений уже доказано несовпадение.
        // Когда остался шанс выдачи, сохраняем и сами прежние сравнения
        // для повтора по архиву. При ничьей пробы остаются на вопрос.
        if (options.size >= 2 && deferred.isNotEmpty()) {
            rejected += deferred.size
            review = review?.let { it.copy(excluded = it.excluded + deferred.size) }
        } else for (path in deferred) {
            if (nodes == budget) return finish(true)
            nodes++
            if (accepts(path)) options += path else rejected++
        }
        return finish(false)
    }

    private fun <I, A : Any> resolve(
        pool: Pool, budget: Int, inputs: Sequence<I>, predict: (List<Int>, I) -> A,
        required: (I) -> A?, stopOnUnknown: Boolean, known: ((List<Int>, I) -> A?)? = null,
    ): Trial<I, A> {
        var left = pool.options
        val witnesses = mutableListOf<Witness<I, A>>()
        var probes = 0
        var evaluations = 0
        fun finish(cut: Boolean) = Trial(pool.selection(left, cut), pool.options.size,
            probes, evaluations, witnesses.toList())
        if (pool.cut || left.size < 2) return finish(pool.cut)
        val iterator = inputs.iterator()
        while (left.size > 1) {
            if (!stopOnUnknown && budget - pool.nodes - evaluations < left.size) return finish(true)
            if (!iterator.hasNext()) break
            val input = iterator.next()
            probes++
            // Для вопроса достаточно первого расхождения. При известном ответе
            // нужны все прогнозы, чтобы оставить все подходящие варианты.
            val answers = ArrayList<A>(left.size)
            for (picks in left) {
                // На постоянном участке значение уже получено за прежнюю
                // пробу. Новый прогноз по-прежнему требует свободного места.
                val answer = known?.invoke(picks, input) ?: run {
                    if (pool.nodes + evaluations >= budget) return finish(true)
                    evaluations++
                    predict(picks, input)
                }
                if (stopOnUnknown && answers.isNotEmpty() && answer != answers.first()) {
                    required(input)
                    return finish(false)
                }
                answers.add(answer)
            }
            if (answers.all { it == answers.first() }) continue
            if (pool.nodes + evaluations >= budget) return finish(true)
            evaluations++
            val target = required(input) ?: continue
            left = left.filterIndexed { i, _ -> answers[i] == target }
            witnesses += Witness(input, answers.distinct(), target, left.size)
        }
        return finish(false)
    }
}

/** Один вопрос для всех ещё возможных решений. Источник проб задаёт
 * конечный список, предметная область вычисляет прогноз или возвращает
 * null, если его нет или цена ответа неприемлема. Ответ владельца,
 * правильное решение и контрольные числа сюда не передаются. */
internal object ForgeQuestions {
    data class Coverage<I>(val input: I, val pairs: Int)

    /** Любопытство из GapCycle. Вопрос может отделить лишь часть версий.
     * Равный охват сохраняет порядок. Нет прогноза — нет основания
     * приписывать этому входу различие. Скрытого ответа здесь нет. */
    fun <R, I : Any, A : Any> byCoverage(
        live: List<R>, inputs: Iterable<I>, predict: (R, I) -> A?,
    ): Coverage<I>? {
        if (live.size < 2) return null
        var best: Coverage<I>? = null
        next@ for (x in inputs) {
            val counts = mutableMapOf<A, Int>()
            for (rule in live) {
                val answer = predict(rule, x) ?: continue@next
                counts[answer] = (counts[answer] ?: 0) + 1
            }
            val pairs = (live.size * live.size - counts.values.sumOf { it * it }) / 2
            if (pairs > (best?.pairs ?: 0)) best = Coverage(x, pairs)
        }
        return best
    }

    fun <Rule, Input : Any, Answer : Any> separate(
        live: List<Rule>, inputs: List<Input>, occupied: Set<Input> = emptySet(),
        budget: Int = Int.MAX_VALUE, predict: (Rule, Input) -> Answer?
    ): Input? {
        require(budget >= 0)
        if (live.size < 2) return null
        var left = budget
        val tried = occupied.toMutableSet()
        for (x in inputs) {
            if (!tried.add(x)) continue
            if (left < live.size) return null
            val seen = hashSetOf<Answer>()
            if (live.all { rule ->
                    left--
                    val answer = predict(rule, x)
                    answer != null && seen.add(answer)
                }) return x
        }
        return null
    }
}
