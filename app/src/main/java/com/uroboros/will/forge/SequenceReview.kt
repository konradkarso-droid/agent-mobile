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

    private data class Prediction<I>(val input: I, val difference: Boolean?)

    /** Сначала обычные пробы. Дополнительная получает лишь остаток
     * бюджета и проверяется на исходных действиях со своим повтором. */
    private fun <S, I : Any, O : Any> extend(
        report: SequenceProbe.Report<I, O>, steps: List<S>, inputs: List<I>,
        extra: () -> Prediction<I>?, observe: (List<S>, I) -> O?,
    ): SequenceProbe.Report<I, O> {
        if (report.cut || report.unknown != 0 || report.found.any { it.edit.kind == Change.SWAP }) return report
        val room = ForgeCore.Profile.MOBILE.budget - report.spent
        if (room < 4) return report
        val (x, expected) = extra() ?: return report
        if (x in inputs) return report
        val trial = SequenceProbe.inspect(steps, listOf(x), swap, room, observe = observe)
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
            if (steps.size != 2 || steps.none { it.lower }) return@extend null
            val change = steps.singleOrNull { it.literal != null } ?: return@extend null
            val from = change.literal?.singleOrNull() ?: return@extend null
            val to = change.replacement?.singleOrNull() ?: return@extend null
            val symbols = FirstDraft.separatorSymbols
            if (from == to || from !in symbols || to !in symbols) return@extend null
            frame(from)?.let { Prediction(it, groups[from]?.let { a -> groups[to]?.let { b -> a != b } }) }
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
            report.forecast?.let { append("\nИзменится ли результат при перестановке? Проба из библиотеки Кузницы · " + it.describe()) }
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

    fun stock(sample: StockExample): SequenceProbe.Report<Long, Effect> {
        val steps = sample.steps.withIndex().toList()
        val inputs = listOf(sample.initial, 0L).distinct()
        val report = SequenceProbe.inspect(steps, inputs, swap, observe = ::movement)
        return extend(report, steps, inputs, {
            if (steps.size != 2 || sample.steps.all { it.incoming }) null else {
                val book = if (sample.steps.any { it.incoming }) exchange else withdrawals
                book.method?.let { Prediction(it.amount(sample.steps.map { step -> step.amount }), true) }
            }
        }, ::movement)
    }

    private fun stockNote(sample: StockExample): String {
        val report = stock(sample)
        val hit = report.found.firstOrNull() ?: return when {
            report.forecast != null -> "Проба из библиотеки Кузницы · " + report.forecast.describe()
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
        return "$prefix при обмене движений $n и " + (n + 1) + " местами $effect." +
            report.forecast?.let { " Проба из библиотеки Кузницы · " + it.describe() }.orEmpty()
    }

    // Отдельные книги учебных серий. В процессе остаются только способы,
    // итоги и причины остановки. Записи Суда и тексты владельца не читаем.
    private val replacements = listOf('.' to ',', '-' to ' ', ',' to '_', '_' to ' ', ',' to '-')
    private val letters by lazy {
        val frames = listOf("АΣ", "ΣА").flatMap { word ->
            (0..word.length).map { i -> word.take(i) + "#" + word.drop(i) }
        }
        ProbeResearch.study(
            train = replacements.take(3), fresh = replacements.drop(3),
            ideas = frames, standard = { (a, _) -> a.toString() },
            make = { (a, _), frame -> frame.replace('#', a) },
        ) { (a, b), input, left ->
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

    private fun studyStock(firstIncoming: Boolean, rows: List<List<Long>>) = ProbeResearch.study(
        train = rows.take(3), fresh = rows.drop(3), ideas = Start.entries,
        standard = { 0L }, make = { amounts, start -> start.amount(amounts) },
    ) { amounts, input, left ->
        val steps = amounts.mapIndexed { i, n -> StockExample.Step(firstIncoming && i == 0, n, false, 0) }
        SequenceProbe.inspect(steps.withIndex().toList(), listOf(input), swap, left,
            observe = ::movement).measurement()
    }

    private val withdrawals by lazy {
        studyStock(false, listOf(listOf(2L, 3L), listOf(7L, 1L), listOf(4L, 6L),
            listOf(8L, 5L), listOf(9L, 12L)))
    }

    private val exchange by lazy {
        studyStock(true, listOf(listOf(2L, 7L), listOf(5L, 6L), listOf(3L, 8L),
            listOf(1L, 9L), listOf(7L, 12L)))
    }

    fun frame(symbol: Char) = letters.method?.replace('#', symbol)

    fun research() = "Кузница проверила способы выявить зависимость от порядка на учебных парах." +
        "\nНижний регистр и замена · " + letters.method?.let { "шаблон «$it», " }.orEmpty() + letters.describe() +
        "\nДва списания · " + withdrawals.method?.let { "начальный остаток — " + it.label + ", " }.orEmpty() +
        withdrawals.describe() +
        "\nПриход и списание · " + exchange.method?.let { "начальный остаток — " + it.label + ", " }.orEmpty() +
        exchange.describe()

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
