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
        return SequenceProbe.inspect(steps, inputs, Change.entries.toSet(), relevant = {
            it.kind != Change.REPEAT || steps[it.index].literal?.length != 1
        }) { ops, input ->
            if (!safe(input)) null else ops.fold(input) { text, op -> op.apply(text) }.takeIf(::safe)
        }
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
            if (report.cut) append("\nДостигнут предел проб.")
            if (report.unknown > 0) append("\nЧасть сравнений недоступна.")
            if (report.found.size < Change.entries.size)
                append("\nОтсутствие различий на этих входах не доказывает равносильность.")
        }
    }

    /** Важно, какой именно запрос отклонён. Одинаковый остаток может скрывать разные отказы. */
    data class Effect(val balance: Long, val refused: Set<Int>)

    fun stock(sample: StockExample): SequenceProbe.Report<Long, Effect> {
        val steps = sample.steps.withIndex().toList()
        // Нулевой начальный остаток проверяет ту же пару при нехватке товара.
        return SequenceProbe.inspect(steps, listOf(sample.initial, 0L).distinct(), swap) { order, initial ->
            var balance = initial
            val refused = mutableSetOf<Int>()
            for ((id, step) in order) {
                if (step.amount <= 0L || balance < 0L) return@inspect null
                if (step.incoming) {
                    if (step.amount > Long.MAX_VALUE - balance) return@inspect null
                    balance += step.amount
                } else if (step.amount > balance) refused += id else balance -= step.amount
            }
            Effect(balance, refused)
        }
    }

    private fun stockNote(sample: StockExample): String {
        val report = stock(sample)
        val hit = report.found.firstOrNull() ?: return when {
            report.cut -> "Для сравнения порядка движений не хватило проб."
            report.unknown > 0 -> "Часть перестановок движений не удалось проверить."
            else -> "На проверенных перестановках соседних движений остаток и отказы совпали."
        }
        val n = hit.edit.index + 1
        val prefix = if (hit.input == sample.initial) "В модели примера" else "В отдельной пробе с нулевым остатком"
        val effect = if (hit.before.balance != hit.after.balance)
            "остаток меняется с " + hit.before.balance + " на " + hit.after.balance
        else "остаток совпадает, но отказ относится к другой операции"
        return "$prefix при обмене движений $n и " + (n + 1) + " местами $effect."
    }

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
