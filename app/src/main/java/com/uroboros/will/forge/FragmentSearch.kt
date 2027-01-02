package com.uroboros.will.forge

/** Только локально восстановленные действия. Текст архива не служит шаблоном Kotlin. */
sealed class ForgeFragment(
    internal val run: String, internal val revision: String, internal val type: String,
) {
    internal abstract val program: ExampleSearch.Program
}

internal class IntFragment(run: String, revision: String, val chain: IntChain) :
    ForgeFragment(run, revision, "Int") {
    override val program = chain.program()
}

internal class TextFragment(run: String, revision: String, override val program: ExampleSearch.Program) :
    ForgeFragment(run, revision, "String") {
    val operation = requireNotNull(program.textOperation)
}

internal object FragmentSearch {
    // Объявленный предел на тип. Три начала и девять пар вместе с корнем
    // занимают 13 узлов. Их продолжения — ещё до 27. Общий предел вместе
    // со встречным поиском тот же. Недостаток остатка не считается победой.
    const val LIMIT = 3

    fun extend(base: ExampleSearch.Result, parts: List<ForgeFragment>, spec: TaskExamples,
               first: Int?, reserve: Int = 0, repair: Boolean = false): ExampleSearch.Result {
        if (base.decision != ForgeCore.Decision.EXHAUSTED || parts.isEmpty()) return base
        return when (spec) {
            is IntExamples.Spec -> IntRegions(spec.examples).let { regions ->
                combine(base, parts.filterIsInstance<IntFragment>(),
                    spec.examples.map { it.input to it.expected }, first, regions.questions(),
                    forecast = regions::predict, known = regions::known,
                    reserve = reserve, endings = { library, values, available ->
                        endings(library, values, spec.examples, first ?: 0, available, reserve)
                    },
                    start = IntRegions::Line, value = { it.value },
                    apply = { p, line -> line.then(p) }, record = regions::record,
                    format = { it.toString() },
                    equivalent = { path ->
                        val prefix = path.dropLast(1).map { it.chain }.toTypedArray()
                        path.last().chain.affineAfter(*prefix)
                    })
            }
            is StringExamples.Spec -> {
                // Проверка путей заполнит набор до первого запроса пробы.
                // Ставим на край символ, у которого изменилась роль пробела.
                // Различие обязательно проверит обычный поиск в своём бюджете.
                val edges = mutableSetOf<Char>()
                val library = parts.filterIsInstance<TextFragment>()
                val context = StringSearch.Context(library)
                val probes = sequence {
                    for (ch in edges.sorted()) {
                        val input = ch + "А" + ch
                        if (spec.examples.none { it.input == input }) yield(input)
                    }
                    yieldAll(StringSearch.questions(spec.examples, context.question()))
                }
                combine(base, library,
                    spec.examples.map { it.input to it.expected }, first, probes,
                    start = { it }, value = { it }, apply = { p, x -> p.operation(x) }, format = { "«$it»" },
                    equivalent = { path -> path.fold("text") { x, part -> part.program.expression(x) } },
                    textForm = if (repair) null else { path ->
                        val expression = path.fold("text") { x, part -> part.program.expression(x) }
                        StringExamples.textForm("fun transform(text: String): String = $expression", context)?.also { form ->
                            form.trims.forEach { edges.addAll(it) }
                        }
                    })
            }
        }
    }

    /** Одна обратная запись на окончание. На первом проверенном входе
     * у каждой пары уже есть результат. Сохраняем число сравнений старых
     * квитанций, даже если на вопрос после грубой проверки не хватит проб. */
    private fun endings(parts: List<IntFragment>, values: List<Int>, rows: List<IntExamples.Case>,
                        first: Int, available: Int, reserve: Int): ForgeCore.Remaining {
        val affine = parts.map { it.chain.affineAfter() }
        fun compatible(a: Int, b: Int, y: Int) = ((y - b) and ((a and -a) - 1)) == 0
        val allowed = affine.map { line ->
            if (line == null) true else {
                val (a, b) = line
                rows.all { compatible(a, b, it.expected) }
            }
        }
        val count = values.size * allowed.count { it }
        if (count + 2 <= available) return ForgeCore.Remaining(count) { _, j -> allowed[j] }

        val index = mutableMapOf<Int, Map<Int, List<Int>>>()
        val target = rows[first].expected
        val all = values.indices.toList()
        val matches = affine.mapIndexed { j, line ->
            if (!allowed[j]) return@mapIndexed emptyList()
            val chain = parts[j].chain
            val last = chain.steps.last()
            if (last.op == IntChain.Op.CLAMP && rows.any { it.expected !in last.n..last.high })
                return@mapIndexed emptyList()
            val (a, b) = line ?: chain.beforeClamp(target) ?: return@mapIndexed all
            if (a == 0) return@mapIndexed if (target == b) all else emptyList()
            val shift = a.countTrailingZeroBits()
            val mask = -1 ushr shift
            val diff = target - b
            if (!compatible(a, b, target)) return@mapIndexed emptyList()
            val key = (diff ushr shift) * IntChain.inverseOdd(a ushr shift) and mask
            val byValue = index.getOrPut(mask) { values.indices.groupBy { values[it] and mask } }
            byValue[key].orEmpty()
        }
        val coarse = count <= available
        val prior = if (coarse) count else matches.sumOf { it.size }
        fun keep(i: Int, j: Int) = if (coarse) allowed[j] else i in matches[j]
        // План выбирался без резерва. Для повтора квитанций учитываем
        // всю сумму, которой прежний план действительно мог располагать.
        val payable = available + reserve
        if (prior + 2 <= payable) return ForgeCore.Remaining(prior, possible = ::keep)

        // Даже на краю диапазона выход постоянной части известен.
        val impossible = parts.map { part ->
            val output = part.chain.constantOutput()
            output != null && rows.any { it.expected != output }
        }
        // Даже когда все тройки помещаются, отложенный отказ может
        // освободить пробу для вопроса. Перед выдачей проверим его как обычно.
        fun exclude(i: Int, j: Int) = impossible[j] || i !in matches[j]
        val excluded = parts.map { it.chain.excludedAtBoundary(target) }
        // Если каждая вторая часть заканчивается ограничением, на любой
        // строке вход последнего действия лежит между общими границами.
        // Для внутреннего ответа проверяем достижимость на всём отрезке.
        val limits = parts.map { it.chain.steps.last() }
        val allowedRange = if (limits.all { it.op == IntChain.Op.CLAMP })
            limits.minOf { it.n }..limits.maxOf { it.high } else null
        val attainable = parts.indices.map { j ->
            allowedRange == null || rows.all { row ->
                val (a, b) = affine[j] ?: parts[j].chain.beforeClamp(row.expected) ?: return@all true
                val u = a.toLong() * allowedRange.first + b
                val v = a.toLong() * allowedRange.last + b
                val range = minOf(u, v)..maxOf(u, v)
                range.first < Int.MIN_VALUE || range.last > Int.MAX_VALUE ||
                    (row.expected.toLong() in range && (a == 0 || (row.expected.toLong() - b) % a == 0L))
            }
        }
        fun denied(i: Int, j: Int) =
            exclude(i, j) || !attainable[j] || values[i].toLong() in excluded[j]
        if (prior <= payable) return ForgeCore.Remaining(prior, ::denied, ::keep)

        // При нехватке проб уточняем обратный ключ на самом малом входе.
        // Две общие оценки роста вместо расчёта каждой пары на другой строке.
        val row = rows.minBy { kotlin.math.abs(it.input.toLong()) }
        var bound = kotlin.math.abs(row.input.toLong())
        repeat(2) { bound = parts.maxOf { part -> part.chain.magnitude(bound) } }
        val reachable = parts.indices.map { j ->
            val (a, b) = affine[j] ?: parts[j].chain.beforeClamp(row.expected) ?: return@map true
            val diff = row.expected.toLong() - b
            val span = kotlin.math.abs(a.toLong()) * bound
            // Если возможен перенос, обычная делимость ничего не доказывает.
            span + kotlin.math.abs(b.toLong()) > Int.MAX_VALUE ||
                (if (a == 0) diff == 0L else kotlin.math.abs(diff) <= span && diff % a == 0L)
        }
        val remaining = matches.indices.sumOf { j ->
            if (impossible[j] || !reachable[j]) 0 else matches[j].size
        }
        fun possible(i: Int, j: Int) = reachable[j] && !exclude(i, j)
        if (remaining <= payable) return ForgeCore.Remaining(remaining, ::denied, ::possible)

        // При нехватке проб на все тройки обратная запись для граничного
        // выхода задаёт отрезок отказа. Выходы пар на этой строке уже оплачены.
        fun candidate(i: Int, j: Int) =
            reachable[j] && !denied(i, j)
        val left = parts.indices.sumOf { j -> values.indices.count { i -> candidate(i, j) } }
        if (left <= payable) return ForgeCore.Remaining(left, possible = ::candidate)

        // На первой и ближайшей к нулю строках ответ может оказаться
        // граничным. Для любого внутреннего ответа до ограничения
        // действуют те же младшие биты, даже при переполнении Int.
        val interior = parts.map { part ->
            rows.all { row ->
                val (a, b) = part.chain.beforeClamp(row.expected) ?: return@all true
                compatible(a, b, row.expected)
            }
        }
        fun survives(i: Int, j: Int) = interior[j] && candidate(i, j)
        val viable = parts.indices.sumOf { j -> values.indices.count { i -> survives(i, j) } }
        return ForgeCore.Remaining(viable, possible = ::survives)
    }

    /** В таблицу попадают только фактические переходы уже проверенных пар.
     * Для каждого открытого примера узнаём, какие продолжения опровергнет
     * повтор того же перехода. Представление строим заново для каждой задачи.
     * Один бит соответствует пути, всего до LIMIT³ = 27. */
    private fun <T : Any, V : Any> observations(
        prefixes: List<List<Int>>, width: Int, idempotent: Set<Int>,
        rows: List<Pair<T, T>>, starts: List<List<V?>>, pairs: Map<List<Int>, List<V?>>,
        value: (V) -> T, needed: Int, available: Int,
    ): ForgeCore.Screen? {
        if (available == 0 || needed < 2) return null
        val known = List(width) { mutableMapOf<T, T>() }
        for ((path, outputs) in pairs) for ((k, result) in outputs.withIndex()) {
            if (result != null) known[path.last()][value(checkNotNull(starts[path.first()][k]))] = value(result)
        }
        fun bit(i: Int, j: Int) = 1 shl (i * width + j)
        val masks = IntArray(rows.size)
        for ((i, prefix) in prefixes.withIndex()) {
            val outputs = pairs.getValue(prefix)
            for ((k, input) in outputs.withIndex()) {
                if (input == null) continue
                for (j in known.indices) {
                    if (j == prefix.last() && j in idempotent) continue
                    val result = known[j][value(input)] ?: continue
                    if (result != rows[k].second) masks[k] = masks[k] or bit(i, j)
                }
            }
        }
        // Добавляем наблюдение только при строгом выигрыше после оплаты.
        // Один узел за выбранную строку. Совпадение ничего не подтверждает.
        var excluded = 0
        var cost = 0
        while (cost < available) {
            val best = masks.maxBy { (it and excluded.inv()).countOneBits() }
            if ((best and excluded.inv()).countOneBits() <= 1) break
            excluded = excluded or best
            cost++
        }
        if (cost == 0) return null
        return ForgeCore.Screen.observed(needed, available, cost, excluded.countOneBits()) { i, j ->
            (excluded and bit(i, j)) == 0
        }
    }

    private fun <T : Any, F : ForgeFragment, V : Any> combine(
        base: ExampleSearch.Result, parts: List<F>, rows: List<Pair<T, T>>, first: Int?,
        probes: Sequence<T>, reserve: Int = 0, endings: ((List<F>, List<T>, Int) -> ForgeCore.Remaining)? = null,
        forecast: ((List<F>, T) -> T)? = null, known: ((List<F>, T) -> T?)? = null,
        start: (T) -> V, value: (V) -> T, apply: (F, V) -> V, record: ((List<F>, V) -> Unit)? = null,
        format: (T) -> String, equivalent: (List<F>) -> Any?,
        textForm: ((List<F>) -> TextForm?)? = null,
    ): ExampleSearch.Result {
        if (parts.isEmpty()) return base
        require(parts.size <= LIMIT)
        val profile = ForgeCore.Profile.MOBILE
        val checks = if (first == null || first == 0) rows else rows.toMutableList().apply { add(0, removeAt(first)) }
        var comparisons = 0
        var question: String? = null
        // В числовом поиске вместе со значением храним границы участка.
        // Остаток строки вычислится лишь при запросе продолжения.
        val starts = List(parts.size) { MutableList<V?>(checks.size) { null } }
        val pairs = linkedMapOf<List<Int>, MutableList<V?>>()
        fun middle(i: Int, k: Int): V = starts[i][k]
            ?: apply(parts[i], start(checks[k].first)).also { starts[i][k] = it }
        fun pair(prefix: List<Int>, k: Int): V {
            val row = pairs.getOrPut(prefix) { MutableList(checks.size) { null } }
            return row[k] ?: apply(parts[prefix[1]], middle(prefix[0], k)).also { row[k] = it }
        }
        // Совпадения на конечной выборке недостаточно для равенства правил.
        // Дополнительное сравнение замен касается только готового результата.
        // В ремонте и при продлении пары важны границы и порядок частей.
        val seen = mutableSetOf<Any>()
        val forms = mutableSetOf<TextForm>()
        var merged = 0
        val resumed = mutableSetOf<List<Int>>()
        // На первой строке выход каждой пары уже оплачен. Если такое же
        // действие на том же значении её опровергло, повторять отказ для
        // выбора вопроса не требуется. На другую строку его не переносим.
        val failures = mutableSetOf<Pair<T, Int>>()
        fun fits(path: List<Int>): Boolean {
            if (path.size < 2) return true
            val prefix = if (path.size == 2) path else path.take(2)
            val fragments = path.map(parts::get)
            if (path.size == 3) resumed.add(prefix)
            for (k in checks.indices) {
                val output = pair(prefix, k)
                comparisons++
                val result = if (path.size == 2) output else apply(parts[path.last()], output)
                if (value(result) != checks[k].second) {
                    if (k == 0 && forecast != null) {
                        val input = if (path.size == 2) middle(path.first(), 0) else output
                        failures += value(input) to path.last()
                    }
                    return false
                }
                if (path.size == 3) record?.invoke(fragments, result)
            }
            val key = equivalent(fragments)
            if (key != null && !seen.add(key)) return false
            val form = textForm?.invoke(fragments)
            if (form != null && !forms.add(form)) {
                merged++
                return false
            }
            return true
        }
        fun predict(path: List<Int>, x: T): T = forecast?.invoke(path.map(parts::get), x)
            ?: value(path.fold(start(x)) { v, i -> apply(parts[i], v) })
        fun ask(x: T): T? { question = format(x); return null }

        val left = profile.budget - base.spent
        val firstPlan = ForgeCore.distinguish(
            listOf(parts.size, parts.size), profile, left,
            possible = ::fits, inputs = probes, predict = ::predict, required = ::ask, stopOnUnknown = true,
        )
        val trial = if (firstPlan.selection.decision == ForgeCore.Decision.EXHAUSTED) {
            val prefixKeys = mutableSetOf<Any>()
            val idempotent = parts.indices.filterTo(mutableSetOf()) { parts[it].program.idempotent }
            val prefixes = pairs.keys.filter { path ->
                if (path[0] == path[1] && path[0] in idempotent) return@filter false
                val key = equivalent(path.map(parts::get))
                key == null || prefixKeys.add(key)
            }
            val needed = prefixes.sumOf { parts.size - if (it.last() in idempotent) 1 else 0 }
            val available = left - firstPlan.selection.nodes
            // Обратный индекс считает все окончания, включая повторы.
            // Отдельное исключение повторов есть только у строк.
            val screen = if (textForm != null) observations(prefixes, parts.size, idempotent,
                checks, starts, pairs, value, needed, available)
            else if (endings == null || idempotent.isNotEmpty()) null else ForgeCore.Screen.prepare(
                needed, available, parts.size, reserve,
            ) {
                endings(parts, prefixes.map { value(pair(it, 0)) }, available - reserve - parts.size)
            }
            ForgeCore.extendPairs(firstPlan, prefixes, parts.size, profile, left, idempotent,
                screen, ::fits, probes, ::predict, ::ask,
                refuted = if (forecast == null) null else { prefix, j ->
                    (value(pair(prefix, 0)) to j) in failures
                },
                known = if (known == null) null else { path, x -> known(path.map(parts::get), x) })
        } else firstPlan
        val result = base.copy(question = question, comparisons = base.comparisons + comparisons,
            composition = trial, resumedPairs = resumed.size, equivalentOrders = merged)
        if (trial.selection.decision != ForgeCore.Decision.UNIQUE) return result
        val chosen = trial.selection.picks.map { parts[it].program }
        val a = chosen.first()
        val program = ExampleSearch.Program(a.parameter, a.type, chosen.joinToString(" → ") { it.description }) {
            input -> chosen.fold(input) { x, part -> part.expression(x) }
        }
        return result.copy(program = program, stages = StagePlan.fromFragments(chosen))
    }
}
