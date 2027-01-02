package com.uroboros.will.forge

import com.uroboros.will.forge.SequenceProbe.Change

/** Для каждого вида данных отдельно задаём, что можно менять и что наблюдаем.
 * Все выводы относятся к модели. Они не служат приёмкой и не меняют план. */
internal object SequenceReview {
    private val swap = setOf(Change.SWAP)

    private fun String.visible() = "«" + replace("\\", "\\\\").replace("␠", "\\␠").replace(" ", "␠") + "»"

    private fun safe(s: String) = s.length <= 80 && s.none { it.isISOControl() || it.category == CharCategory.FORMAT }

    // Перестановка может разрушить совпадение или создать его на стыке.
    // Проверяем вход и выход каждой замены против её собственного входа
    // (повтор) и против входов соседей (перестановка в обе стороны).
    private fun overlaps(steps: List<StringExamples.Operation>): List<String> = buildSet {
        for ((i, op) in steps.withIndex()) {
            val from = op.literal ?: continue
            val to = op.replacement ?: continue
            if (from == to) continue
            for (j in i - 1..i + 1) {
                val next = steps.getOrNull(j)?.literal ?: continue
                if (next.length != 2) continue
                if (to.last() == next.first() || (j != i && from.last() == next.first()))
                    add(from + next.last())
                if (to.first() == next.last() || (j != i && from.first() == next.last()))
                    add(next.first() + from)
            }
        }
    }.toList()

    // Два соседних совпадения могут создать третье между ними.
    // Например, aa → ba на aaaa даёт baba, посередине возникает ab.
    private fun joins(steps: List<StringExamples.Operation>): List<String> = buildSet {
        for ((left, right) in steps.zipWithNext()) {
            val a = left.literal ?: continue
            val b = right.literal ?: continue
            if (a.length == 2 && b.length == 2 && a != b) {
                add(a + a)
                add(b + b)
                add(a + b)
                add(b + a)
            }
        }
    }.toList()

    data class Prediction<I>(val input: I, val difference: Boolean?, val index: Int = 0)

    /** Сначала обычные пробы. Дополнительная получает лишь остаток
     * бюджета и проверяется на исходных действиях со своим повтором. */
    private fun <S, I : Any, O : Any> extend(
        report: SequenceProbe.Report<I, O>, steps: List<S>, inputs: List<I>,
        extra: () -> Prediction<I>?, observe: (List<S>, I) -> O?,
    ): SequenceProbe.Report<I, O> {
        if (report.cut || report.unknown != 0 || report.found.any { it.edit.kind == Change.SWAP }) return report
        val room = ForgeCore.Profile.MOBILE.budget - report.spent
        if (room < maxOf(4, steps.size)) return report
        val (x, expected, index) = extra() ?: return report
        if (x in inputs) return report
        // Различие на другой паре не подтверждает прогноз.
        val trial = SequenceProbe.inspect(steps, listOf(x), swap, room,
            relevant = { it.index == index }, observe = observe)
        val actual = trial.measurement().hit
        return SequenceProbe.Report(report.found + trial.found, report.spent + trial.spent,
            trial.cut, report.unknown + trial.unknown, RepairMirror.Check(expected, actual))
    }

    private fun transform(ops: List<StringExamples.Operation>, input: String): String? =
        if (!safe(input)) null else ops.fold(input) { text, op -> op.apply(text) }.takeIf(::safe)

    fun strings(steps: List<StringExamples.Operation>): SequenceProbe.Report<String, String> {
        val literals = steps.mapNotNull { it.literal }
        // Включаем входы конкретных замен, в том числе буквы совсем другого алфавита.
        val boundaries = overlaps(steps)
        val sample = (boundaries + literals).distinct().joinToString(" ")
        // Ранняя замена может поглотить все образцы до смены регистра.
        // Вместе даём исходную форму и ту, которую раскроет следующий шаг.
        val variants = listOf(sample, sample.uppercase(), sample.lowercase()).distinct()
        // Даже после обрезки по краям должен остаться внутренний пробел.
        val combined = " " + variants.joinToString(" ") + " а Б "
        // Для одной замены сразу показываем короткий пример на стыке.
        val first = if (steps.size == 1) boundaries else emptyList()
        // Если ни одна из замен не трогает пробел, он разделяет
        // образцы без влияния на соседнюю замену. До 16 слов по 4 символа.
        val pairs = joins(steps)
        val joined = if (steps.all { op -> op.literal?.contains(' ') == false &&
                op.replacement?.contains(' ') == false })
            pairs.chunked(16).map { it.joinToString(" ") } else pairs
        val inputs = (first + listOf(combined).filter(::safe) + boundaries + joined +
            variants + literals + listOf(" Ёж и ёж ", "")).distinct()
        // Как в FirstDraft.substitution, повтор замены одного символа
        // на один заведомо ничего не меняет. На пары этот вывод не переносится.
        val report = SequenceProbe.inspect(steps, inputs, Change.entries.toSet(), relevant = {
            it.kind != Change.REPEAT || steps[it.index].literal?.length != 1
        }, observe = ::transform)
        return extend(report, steps, inputs, {
            if (steps.size > 2) return@extend library.extendedText(steps)
            if (steps.size != 2 || steps.none { it.lower }) return@extend null
            val change = steps.singleOrNull { it.literal != null } ?: return@extend null
            val from = change.literal?.singleOrNull() ?: return@extend null
            val to = change.replacement?.singleOrNull() ?: return@extend null
            val symbols = FirstDraft.separatorSymbols
            if (from == to || from !in symbols || to !in symbols) return@extend null
            val current = library
            current.frame(from)?.let { Prediction(it, current.difference(from, to)) }
        }, ::transform)
    }

    fun text(code: String): String? {
        val steps = StringExamples.operations(code) ?: return null
        if (steps.isEmpty()) return "Выражение возвращает исходную строку. Код не запускал."
        val report = strings(steps)
        return buildString {
            append("Разбор строки без запуска. Проб с учётом перепроверки — ")
            append(report.spent).append(". Знак ␠ обозначает пробел.")
            for (hit in report.found) {
                val n = hit.edit.index + 1
                val change = when (hit.edit.kind) {
                    Change.SWAP -> "Перестановка шагов $n и " + (n + 1)
                    Change.OMIT -> "Пропуск шага $n"
                    Change.REPEAT -> "Повтор шага $n"
                }
                append("\n$change меняет результат для " + hit.input.visible() + ". Было " +
                    hit.before.visible() + ", стало " + hit.after.visible() + ".")
            }
            report.forecast?.let { append("\nИзменится ли результат при перестановке? Проба из библиотеки Кузницы · " + it.describe() + library.note) }
            if (report.cut) append("\nДостигнут предел проб.")
            if (report.unknown > 0) append("\nЧасть сравнений недоступна.")
            if (report.found.size < Change.entries.size)
                append("\nОтсутствие различий на этих входах не доказывает равносильность.")
        }
    }

    /** Важно, какой именно запрос отклонён. Одинаковый остаток может скрывать разные отказы. */
    data class Effect(val balance: Long, val refused: Set<Int>)

    private fun movement(order: List<IndexedValue<StockExample.Step>>, initial: Long): Effect? {
        var balance = initial
        val refused = mutableSetOf<Int>()
        for ((id, step) in order) {
            if (step.amount <= 0L || balance < 0L) return null
            if (step.incoming) {
                if (step.amount > Long.MAX_VALUE - balance) return null
                balance += step.amount
            } else if (step.amount > balance) refused += id else balance -= step.amount
        }
        return Effect(balance, refused)
    }

    /** Участок, прошедший без отказов даже при нулевом остатке,
     * сдвигает вход в следующую пару на его чистый итог. После отказа
     * эта поправка уже зависит от начального остатка. Там останавливаемся. */
    private fun shift(steps: List<StockExample.Step>, current: Library): Prediction<Long>? {
        var prefix = 0L
        for (i in 0 until steps.lastIndex) {
            val step = steps[i]
            if (!step.incoming || !steps[i + 1].incoming) {
                val input = current.discovered(steps.subList(i, steps.size), prefix)
                if (input != null) return Prediction(input, true, i)
            }
            // Обычная проба с нуля уже проверила величины и переполнение.
            if (!step.incoming && step.amount > prefix) break
            prefix += if (step.incoming) step.amount else -step.amount
        }
        return null
    }

    fun stock(sample: StockExample, current: Library = library): SequenceProbe.Report<Long, Effect> {
        val steps = sample.steps.withIndex().toList()
        val inputs = listOf(sample.initial, 0L).distinct()
        val report = SequenceProbe.inspect(steps, inputs, swap, observe = ::movement)
        return extend(report, steps, inputs, {
            current.stockInput(sample.steps)?.let { Prediction(it, true, steps.size - 2) }
                ?: shift(sample.steps, current)
        }, ::movement)
    }

    private fun stockNote(sample: StockExample): String {
        val report = stock(sample)
        val hit = report.found.firstOrNull() ?: return when {
            report.forecast != null -> "Проба из библиотеки Кузницы · " + report.forecast.describe() + library.note
            report.cut -> "Для сравнения порядка движений не хватило проб."
            report.unknown > 0 -> "Часть перестановок движений не удалось проверить."
            else -> "На проверенных перестановках соседних движений остаток и отказы совпали."
        }
        val n = hit.edit.index + 1
        val prefix = when (hit.input) {
            sample.initial -> "В модели примера"
            0L -> "В отдельной пробе с нулевым остатком"
            else -> "В отдельной пробе с начальным остатком " + hit.input
        }
        val effect = if (hit.before.balance != hit.after.balance)
            "остаток меняется с " + hit.before.balance + " на " + hit.after.balance
        else "остаток совпадает, но отказ относится к другой операции"
        val origin = if (n < sample.steps.lastIndex || sample.steps.take(n - 1).any { !it.incoming })
            " Любопытство Кузницы · " else " Проба из библиотеки Кузницы · "
        return "$prefix при обмене движений $n и " + (n + 1) + " местами $effect." +
            report.forecast?.let { origin + it.describe() + library.note }.orEmpty()
    }

    // Короткий опыт на текущей платформе. Состав пар задаёт порядок замеров.
    private val replacements = listOf('.' to ',', '-' to ' ', ',' to '_', '_' to ' ', ',' to '-')

    /** У пары из библиотеки появился соседний trim. Ищем, какой
     * разделитель поместить в уже найденное окружение слова. */
    private data class TextCase(val from: Char, val to: Char, val trimFirst: Boolean) {
        fun steps(): List<StringExamples.Operation> {
            val pair = ".lowercase().replace('$from','$to')"
            val code = if (trimFirst) ".trim()$pair" else "$pair.trim()"
            return checkNotNull(StringExamples.operations("fun f(x: String) = x$code"))
        }
    }

    private enum class Symbol(val label: String) {
        SOURCE("проверить исходный разделитель"), TARGET("проверить результат замены"), BOTH("проверить стык");

        fun input(from: Char, to: Char, frame: String) = frame.replace("#", when (this) {
            SOURCE -> from.toString()
            TARGET -> to.toString()
            BOTH -> "$from$to"
        })
    }

    /** Библиотека возможных способов одна для разных движений. Какой из них
     * работает, проверяем отдельно. На входе только положительные величины. */
    private enum class Start(val label: String) {
        FIRST("первая величина"), SECOND("вторая величина"), LESS("меньшая величина"),
        MORE("большая величина"), GAP("разница величин");
        fun amount(values: List<Long>) = when (this) {
            FIRST -> values.first()
            SECOND -> values.last()
            LESS -> values.min()
            MORE -> values.max()
            GAP -> values.max() - values.min()
        }
    }

    /** Составляем новый способ из прежнего и действия над поправкой.
     * Порядок задаётся внешней пробой. При повторном списании и при
     * поступлении перед списанием один и тот же способ может быть неверен. */
    private data class Extension(val base: Start, val adjust: Start) {
        fun amount(numbers: List<Long>): Long? {
            var prefix = 0L
            for (n in numbers.dropLast(2)) {
                if (n <= 0L || prefix > Long.MAX_VALUE - n) return null
                prefix += n
            }
            return adjusted(base.amount(numbers.takeLast(2)), prefix)
        }

        fun adjusted(target: Long, prefix: Long): Long? {
            // Когда приход уже покрыл цель пробы, эта поправка неприменима.
            if (prefix >= target) return null
            return adjust.amount(listOf(target, prefix))
        }
    }

    /** По одному разделу на опыт. Ключом служит редакция вместе с задачей,
     * словарём и порядком учебных и отложенных пар. Содержимое заказов
     * в книгу не попадает. Восстановление всегда заново проверяет прогноз. */
    class Library(
        private val past: Map<String, ProbeResearch.Trace> = emptyMap(),
        val note: String = "",
    ) {
        private fun <C : Any, H : Any, I : Any> study(
            name: String, rows: List<C>, ideas: List<H>, standard: (C) -> I, make: (C, H) -> I,
            measure: (C, I, Int) -> ProbeResearch.Measurement,
        ): ProbeResearch.Book<H> {
            val key = ForgeIntake.checklistRef("$name|$rows|$ideas")
            return ProbeResearch.study(rows.take(3), rows.drop(3), ideas, standard, make,
                prior = past[key], save = { synchronized(records) { records[key] = it } }, measure = measure)
        }

        private val records = mutableMapOf<String, ProbeResearch.Trace>()

        private val letters by lazy {
            val frames = listOf("АΣ", "ΣА").flatMap { word ->
                (0..word.length).map { i -> word.take(i) + "#" + word.drop(i) }
            }
            study("lower", replacements, frames, { (a, _) -> a.toString() },
                { (a, _), frame -> frame.replace('#', a) }) { (a, b), input, left ->
                val code = "fun f(x: String): String = x.lowercase().replace('$a', '$b')"
                val ops = StringExamples.operations(code) ?: return@study ProbeResearch.Measurement(null, 1)
                SequenceProbe.inspect(ops, listOf(input), swap, left, observe = ::transform).measurement()
            }
        }

        // На каждом из пяти рёбер выбранный способ показал разницу. Пробуем
        // объяснить её двумя классами разделителей. Привязываем первый класс
        // к одному символу, чтобы переименование не давало второго решения.
        // Это только прогноз. Даже при прогнозе совпадения проверяем оба порядка.
        private val groups: Map<Char, Int> by lazy {
            if (letters.method == null) return@lazy emptyMap()
            val symbols = replacements.flatMap { listOf(it.first, it.second) }.distinct()
            val selection = ForgeCore.select(List(symbols.size - 1) { 2 }, ForgeCore.Profile.MOBILE) { picks ->
                val known = symbols.zip(listOf(0) + picks).toMap()
                replacements.all { (a, b) -> a !in known || b !in known || known[a] != known[b] }
            }
            if (selection.decision == ForgeCore.Decision.UNIQUE) symbols.zip(listOf(0) + selection.picks).toMap()
            else emptyMap()
        }

        private fun studyStock(firstIncoming: Boolean, rows: List<List<Long>>) =
            study("pair-$firstIncoming", rows, Start.entries, { 0L },
                { amounts, start -> start.amount(amounts) }) { amounts, input, left ->
                val steps = amounts.mapIndexed { i, n -> StockExample.Step(firstIncoming && i == 0, n, false, 0) }
                SequenceProbe.inspect(steps.withIndex().toList(), listOf(input), swap, left,
                    observe = ::movement).measurement()
            }

        // Порождать продолжения можно только из открытых строк.
        private val debitRows = listOf(listOf(2L, 3L), listOf(7L, 1L), listOf(4L, 6L))
        private val mixedRows = listOf(listOf(2L, 7L), listOf(5L, 6L), listOf(3L, 8L))
        private val withdrawals by lazy {
            studyStock(false, debitRows + listOf(listOf(8L, 5L), listOf(9L, 12L)))
        }

        private val exchange by lazy {
            studyStock(true, mixedRows + listOf(listOf(1L, 9L), listOf(7L, 12L)))
        }

        // Старый способ определяет контрольную пробу на последних двух
        // движениях. Только там, где он подвёл, ищем поправку. Отвергнутая
        // операция может пригодиться на другом месте с другими аргументами.
        private fun compose(
            parent: ProbeResearch.Book<Start>, incoming: Boolean, rows: List<List<Long>>,
        ): ProbeResearch.Book<Extension>? {
            val base = parent.method ?: return null
            val ideas = (parent.rejected + base).sortedBy { it.name }.map { Extension(base, it) }
            return study("prefix-$incoming", rows, ideas, { base.amount(it.takeLast(2)) },
                { amounts, rule -> checkNotNull(rule.amount(amounts)) }) { amounts, input, left ->
                val steps = amounts.mapIndexed { i, n ->
                    StockExample.Step(i < amounts.size - 2 || (incoming && i == amounts.size - 2), n, false, 0)
                }
                SequenceProbe.inspect(steps.withIndex().toList(), listOf(input), swap, left,
                    relevant = { it.index == steps.size - 2 }, observe = ::movement).measurement()
            }
        }

        private val beforeWithdrawals by lazy {
            compose(withdrawals, false, listOf(listOf(7L, 9L, 3L), listOf(9L, 12L, 4L), listOf(5L, 7L, 2L),
                listOf(2L, 6L, 11L, 4L), listOf(4L, 5L, 3L, 16L, 7L)))
        }

        private val beforeExchange by lazy {
            compose(exchange, true, listOf(listOf(7L, 3L, 12L), listOf(8L, 2L, 13L), listOf(6L, 3L, 11L),
                listOf(2L, 6L, 4L, 15L), listOf(4L, 5L, 3L, 1L, 16L)))
        }

        fun stockInput(steps: List<StockExample.Step>): Long? {
            if (steps.size < 2 || steps.takeLast(2).all { it.incoming }) return null
            val amounts = steps.map { it.amount }
            if (steps.size == 2) {
                val book = if (steps.any { it.incoming }) exchange else withdrawals
                return book.method?.amount(amounts)
            }
            if (steps.last().incoming || !steps.dropLast(2).all { it.incoming }) return null
            val penultimate = steps[steps.size - 2]
            // Приход сам покрывает списание. Если при нуле различий нет,
            // увеличение начального остатка их уже не создаст.
            if (penultimate.incoming && penultimate.amount >= steps.last().amount) return null
            val book = if (penultimate.incoming) beforeExchange else beforeWithdrawals
            return book?.method?.amount(amounts)
        }

        // Которая из трёх пар величин нужна для пробы, когда после
        // знакомой пары появилось продолжение? Проверяем порядок первых
        // движений. Позиции для расчёта остатка выбирает опыт.
        private enum class Positions(val left: Int, val right: Int) {
            FIRST(0, 1), LAST(1, 2), OUTER(0, 2);
            fun input(base: Start, amounts: List<Long>) =
                base.amount(listOf(amounts[left], amounts[right]))
        }

        private data class Topic(val first: Boolean, val second: Boolean, val method: Start) {
            fun label() = when {
                first -> "приход и списание"
                second -> "списание и приход"
                else -> "два списания"
            }
        }

        private data class Trial(val topic: Topic, val amounts: List<Long>) {
            fun steps() = amounts.mapIndexed { i, amount ->
                val incoming = when (i) { 0 -> topic.first; 1 -> topic.second; else -> false }
                StockExample.Step(incoming, amount, false, 0)
            }
        }

        private fun variants(rows: List<List<Long>>, incoming: Boolean, method: Start?) =
            if (method == null) emptyList() else rows.map { (a, b) ->
                val pair = listOf(incoming to a, false to b)
                listOf(pair, pair.reversed()).flatMap { (left, right) ->
                    val topic = Topic(left.first, right.first, method)
                    listOf(a, b, a + b).map { Trial(topic, listOf(left.second, right.second, it)) }
                }.filter { stockInput(it.steps()) == null }
            }

        private fun discover(allowed: () -> Boolean): ProbeCuriosity.Survey<Topic, Trial> {
            val sources = variants(debitRows, false, withdrawals.method) + variants(mixedRows, true, exchange.method)
            val key = ForgeIntake.checklistRef("survey|$sources|${Positions.entries}")
            return ProbeCuriosity.survey(sources, Positions.entries, { it.topic },
                { h, row -> h.input(row.topic.method, row.amounts) }, allowed = allowed,
                prior = past[key], save = { synchronized(records) { records[key] = it } }) { row, left ->
                val steps = row.steps().withIndex().toList()
                val old = SequenceProbe.inspect(steps, listOf(0L), swap, left, observe = ::movement).measurement()
                if (old.hit == null) return@survey old
                if (old.hit) return@survey old.copy(hit = false)
                val x = row.topic.method.amount(row.amounts.take(2))
                val proof = SequenceProbe.inspect(steps, listOf(x), swap, left - old.spent,
                    relevant = { it.index == 0 }, observe = ::movement).measurement()
                proof.copy(spent = proof.spent + old.spent)
            }
        }

        private fun resolve(q: ProbeCuriosity.Question<Topic, Trial>): ProbeResearch.Book<Positions> {
            val rows = q.misses.map { it.amounts }
            // Новые величины и длины берём после постановки вопроса.
            // Никакая строка контроля исходной пары сюда не передаётся.
            val fresh = rows.take(2).mapIndexed { i, values -> values.map { it * 3 + 1 } + List(i + 1) { 1L } }
            return study("positions-${q.topic}", rows + fresh, Positions.entries, { 0L },
                { amounts, h -> h.input(q.topic.method, amounts) }) { amounts, input, left ->
                val steps = Trial(q.topic, amounts).steps().withIndex().toList()
                SequenceProbe.inspect(steps, listOf(input), swap, left,
                    relevant = { it.index == 0 }, observe = ::movement).measurement()
            }
        }

        private fun textStudy(series: ProbeCuriosity.Series): ProbeCuriosity.Finding<Symbol>? {
            val frame = letters.method ?: return ProbeCuriosity.Finding(null)
            return series.run("Строки с обрезкой. Где проверить замену?",
                listOf('-', '_', '.').map { ch -> listOf(false, true).map { TextCase(ch, ',', it) } },
                listOf(TextCase(',', '-', true), TextCase(',', '_', false)), Symbol.entries,
                { "А" + it.from }, { row, h -> h.input(row.from, row.to, frame) }, { it.label }) { row, x, left ->
                SequenceProbe.inspect(row.steps(), listOf(x), swap, left,
                    relevant = { it.index == if (row.trimFirst) 1 else 0 }, observe = ::transform).measurement()
            }
        }

        fun extendedText(steps: List<StringExamples.Operation>): Prediction<String>? {
            val method = exploration?.text ?: return null
            val index = steps.indexOfFirst { !it.trim }
            if (index < 0 || steps.drop(index + 2).any { !it.trim }) return null
            val pair = steps.drop(index).take(2)
            if (pair.size != 2 || pair.none { it.lower }) return null
            val change = pair.singleOrNull { it.literal != null } ?: return null
            val from = change.literal?.singleOrNull() ?: return null
            val to = change.replacement?.singleOrNull() ?: return null
            if (from == to || from.isWhitespace() || to.isWhitespace() || difference(from, to) != true) return null
            return Prediction(method.input(from, to, letters.method ?: return null), true, index)
        }

        private data class Discovery(val report: ProbeCuriosity.Survey<Topic, Trial>,
                                     val books: Map<Topic, ProbeResearch.Book<Positions>>,
                                     val text: Symbol?, val join: RepairQuestion.Join?,
                                     val strategy: ExampleSearch.Strategy?, val formula: ProbeFormula?,
                                     val control: BoundaryProbe.Rule?,
                                     val summary: String)
        @Volatile private var exploration: Discovery? = null

        @Synchronized private fun explore(allowed: () -> Boolean): Discovery? {
            exploration?.let { return it }
            if (!allowed()) return null
            val report = discover(allowed)
            if (!report.complete) return null
            val books = report.questions.associate { question ->
                if (!allowed()) return null
                question.topic to resolve(question)
            }
            if (!allowed()) return null
            val series = ProbeCuriosity.Series(past, allowed) { key, trace ->
                synchronized(records) { records[key] = trace }
            }
            val text = textStudy(series) ?: return null
            val repair = RepairQuestion.study(series) ?: return null
            val create = ExampleSearch.study(series) ?: return null
            val gaps = ExampleSearch.studyGaps(series, create.method) ?: return null
            val control = BoundaryProbe.study(series) ?: return null
            if (!allowed()) return null
            return Discovery(report, books, text.method, repair.method, create.method, gaps.method,
                control.method, series.toString())
                .also { exploration = it }
        }

        fun discovered(steps: List<StockExample.Step>, prefix: Long): Long? {
            if (steps.size < 2) return null
            // Чтение заказа не начинает исследование. Для обратного порядка
            // та же пара сравнивается с другой стороны. Последующие действия
            // не стирают номера уже отклонённых запросов. Само различие
            // всегда заново проверяем на полной цепочке.
            val books = exploration?.books ?: return null
            val a = steps[0]
            val b = steps[1]
            val entry = books.entries.singleOrNull { (k, _) ->
                (a.incoming == k.first && b.incoming == k.second) ||
                    (a.incoming == k.second && b.incoming == k.first)
            } ?: return null
            val positions = entry.value.method ?: return null
            val pair = if (a.incoming == entry.key.first) listOf(a, b) else listOf(b, a)
            val amounts = pair.map { it.amount }
            val base = entry.key.method.amount(amounts)
            val target = if (positions == Positions.FIRST) base else {
                val third = steps.getOrNull(2) ?: return null
                positions.input(entry.key.method, amounts + third.amount)
            }
            if (prefix == 0L) return target
            // Поправка проверена только для той же цели на входе в пару.
            if (target != base) return null
            val correction = if (a.incoming || b.incoming) {
                val receipt = if (a.incoming) a else b
                val debit = if (a.incoming) b else a
                if (receipt.amount >= debit.amount) return null
                beforeExchange
            } else beforeWithdrawals
            return correction?.method?.adjusted(target, prefix)
        }

        fun repairJoin() = exploration?.join
        fun construction() = exploration?.strategy
        fun formula() = exploration?.formula
        fun controlRule() = exploration?.control

        fun summary() = buildString {
            val result = exploration
            if (result == null) {
                append("\nЛюбопытство Кузницы · обзор пропусков недоступен.")
                return@buildString
            }
            append("\nЛюбопытство Кузницы · ").append(result.report.status)
            if (result.report.restored > 0) append(". Из памяти — ").append(result.report.restored)
            append(". Проверок с повторами — ").append(result.report.spent).append(".")
            for (q in result.report.questions) {
                val book = result.books.getValue(q.topic)
                append("\nПропусков — ").append(q.misses.size).append(". В начале — ").append(q.topic.label())
                append(". По каким движениям выбрать остаток, если есть продолжение? ")
                book.method?.let { append("По движениям ${it.left + 1} и ${it.right + 1}, ") }
                append(book.describe())
            }
            append(result.summary)
        }

        fun frame(symbol: Char) = letters.method?.replace('#', symbol)

        fun difference(from: Char, to: Char): Boolean? =
            groups[from]?.let { a -> groups[to]?.let { b -> a != b } }

        fun snapshot(allowed: () -> Boolean): Map<String, ProbeResearch.Trace>? {
            for (lesson in listOf({ letters }, { withdrawals }, { exchange }, { beforeWithdrawals }, { beforeExchange })) {
                if (!allowed()) return null
                val result = lesson() ?: continue
                if (!result.stop.recordable) return null
            }
            val discovery = explore(allowed) ?: return null
            if (discovery.books.values.any { !it.stop.recordable }) return null
            return synchronized(records) { records.toMap() }
        }

        private fun extra(book: ProbeResearch.Book<Extension>?): String {
            if (book == null) return "нет проверенной пробы для пары."
            return book.method?.let { it.adjust.label + " для пары («" + it.base.label +
                "», сумма предыдущих приходов), " }.orEmpty() + book.describe()
        }

        fun describe() = "Кузница проверила способы выявить зависимость от порядка на учебных парах." +
            "\nНижний регистр и замена · " + letters.method?.let { "шаблон «$it», " }.orEmpty() + letters.describe() +
            "\nДва списания · " + withdrawals.method?.let { "начальный остаток — " + it.label + ", " }.orEmpty() +
            withdrawals.describe() +
            "\nПриход и списание · " + exchange.method?.let { "начальный остаток — " + it.label + ", " }.orEmpty() +
            exchange.describe() +
            "\nДо двух списаний были приходы · " + extra(beforeWithdrawals) +
            "\nДо прихода и списания были ещё приходы · " + extra(beforeExchange) + summary()
    }

    @Volatile private var library = Library()
    fun install(value: Library) { library = value }
    fun frame(symbol: Char) = library.frame(symbol)
    fun repairJoin() = library.repairJoin()
    fun construction() = library.construction()
    fun formula() = library.formula()
    fun controlRule() = library.controlRule()
    fun research() = library.run { describe() + note }
    fun curiosity() = library.run { summary() + note }

    /** Проверяем порядок получения данных. Граф допуска остаётся нетронутым. */
    fun plan(plan: ApplicationPlan): String? {
        if (plan.review?.question != null || (plan.example == null && plan.proposed == null)) return null
        plan.review?.stockExample?.let { return if (it.steps.size > 1) stockNote(it) else null }
        if (!plan.modules.acceptance.store) return null
        val order = plan.modules.order.map { it.id }
        val store = order.indexOf("store")
        if (store <= 0) return null
        val report = SequenceProbe.inspect(order, listOf(plan.graph), swap,
            relevant = { it.index > 0 && (it.index == store || it.index + 1 == store) }) { ids, graph ->
            val ready = mutableSetOf<String>()
            for (id in ids) {
                val item = graph.byId[id] ?: return@inspect null
                val missing = item.depends.firstOrNull { it !in ready }
                if (missing != null) return@inspect id to missing
                ready += id
            }
            "" to ""
        }
        val hit = report.found.firstOrNull() ?: return null
        if (hit.before.first.isNotEmpty()) return null
        fun name(id: String) = plan.modules.order.first { it.id == id }.name
        return "Порядок в этом плане важен. Если выполнить «" + name(hit.after.first) +
            "» раньше «" + name(hit.after.second) + "», ещё не будет нужных данных."
    }
}
