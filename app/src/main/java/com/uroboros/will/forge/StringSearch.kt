package com.uroboros.will.forge

/**
 * Две половины известного строкового выражения. В Kotlin попадают только
 * операции из этого списка. Текст примера не становится литералом программы.
 */
internal object StringSearch {
    private enum class Case { SAME, LOWER, UPPER }

    private data class Start(val trim: Boolean, val mode: Case) {
        fun apply(input: String): String {
            val text = if (trim) input.trim() else input
            return when (mode) {
                Case.SAME -> text
                Case.LOWER -> text.lowercase()
                Case.UPPER -> text.uppercase()
            }
        }
    }

    private data class End(val fold: Boolean, val spaces: Boolean) {
        fun apply(text: String): String {
            val value = if (fold) text.replace('ё', 'е').replace('Ё', 'Е') else text
            return if (spaces) value.replace(' ', '_') else value
        }

        // Замены склеивают разные буквы. Обращаем только то, что известно
        // точно. Число ё сохраняется при смене регистра и обрезке. Подчёркивания
        // из исходной строки надо вычесть, прежде чем считать бывшие пробелы.
        fun before(row: StringExamples.Case): Key {
            val (input, expected) = row
            return Key(shape(expected), countYo(if (fold) input else expected),
                if (spaces) expected.count { it == '_' } - input.count { it == '_' }
                else expected.count { it == ' ' })
        }
    }

    private data class Key(val shape: String, val yo: Int, val spaces: Int)
    private fun shape(s: String) = s.replace('ё', 'е').replace('Ё', 'Е').replace(' ', '_')
    private fun countYo(s: String) = s.count { it == 'ё' || it == 'Ё' }
    private fun after(s: String) = Key(shape(s), countYo(s), s.count { it == ' ' })

    private val starts = Case.entries.flatMap { listOf(Start(false, it), Start(true, it)) }
    private val ends = listOf(End(false, false), End(true, false), End(false, true), End(true, true))
    // Пробелы внутри и снаружи, буква ё и смешанный регистр различают все 24 варианта.
    private val probes = listOf(" Ёж и ёж ", " ЛЁН и мёд ", " Ёлка и лёд ", " Ёмкий объём ")

    fun questions(rows: List<StringExamples.Case>, context: String? = null) = sequence {
        fun fresh(x: String) = rows.none { it.input == x }
        val standard = listOf(" -Ёж-ёж- ", "А_Б-В.Г,Д", " А-Б ", "Страße и Ёж")
        if (fresh(standard.first())) yield(standard.first())
        val extra = context?.takeIf(::fresh)
        if (extra != null) yield(extra)
        yieldAll(standard.drop(1).filter(::fresh))
        // Сохраняем хотя бы одну пробу с ё. Остальные имеют одинаковый
        // состав признаков, одну из них может заменить новый вопрос.
        val rest = probes.filter(::fresh)
        yieldAll(if (extra != null && rest.size > 1) rest.dropLast(1) else rest)
    }

    // Короткое окружение из опыта с перестановками. На разных JVM
    // граница слова может различаться. Только прогноз обоих вариантов
    // на текущем устройстве даёт право задать вопрос.
    class Context(private val library: List<TextFragment>) {
        private val before = mutableSetOf<Char>()
        private val after = mutableSetOf<Char>()

        fun observe(steps: List<StringExamples.Operation>) {
            val first = steps.indexOfFirst { it.lower }
            if (first < 0) return
            val last = steps.indexOfLast { it.lower }
            for ((i, step) in steps.withIndex()) {
                val ch = step.literal?.singleOrNull() ?: continue
                if (ch.isLetterOrDigit()) continue
                if (i < last) before += ch
                if (i > first) after += ch
            }
        }

        fun question(): String? {
            val changed = before.intersect(after)
            if (changed.isEmpty()) return null
            // При неудаче местной серии остаётся короткий образец стенда.
            fun sample(chars: Set<Char>) = chars.sorted().joinToString(" ") { SequenceReview.frame(it) ?: "А${it}Σ" }
            if (library.size < 3) return sample(changed)
            val steps = library.flatMap { StringExamples.operations(it.program.code).orEmpty() }
            // Третий фрагмент может создать разделитель для следующего
            // шага. Проверяем весь алфавит разрешённых замен, в том числе
            // стыки. Широкий пробел отличает trim от замены обычного пробела.
            val symbols = FirstDraft.separatorSymbols
            val edge = steps.filter { it.replacement == " " }.mapNotNull { it.literal }.minOrNull() ?: "\u2003"
            val tail = symbols.filterNot { it.isWhitespace() }.joinToString("")
            return ("\u2003Ёß " + sample(symbols) + " " + tail + edge).takeIf { it.length <= 80 }
        }
    }

    private fun program(a: Start, b: End): ExampleSearch.Program {
        val steps = mutableListOf<String>()
        val suffix = buildString {
            if (a.trim) { append(".trim()"); steps += "убрать пробелы по краям" }
            when (a.mode) {
                Case.LOWER -> { append(".lowercase()"); steps += "в нижний регистр" }
                Case.UPPER -> { append(".uppercase()"); steps += "в верхний регистр" }
                Case.SAME -> Unit
            }
            if (b.fold) { append(".replace('ё', 'е').replace('Ё', 'Е')"); steps += "ё и Ё заменить на е и Е" }
            if (b.spaces) { append(".replace(' ', '_')"); steps += "заменить пробелы на подчёркивания" }
        }
        val description = steps.joinToString(" → ").ifEmpty { "оставить строку без изменений" }
        return ExampleSearch.Program("text", "String", description, { b.apply(a.apply(it)) }) { it + suffix }
    }

    fun basic(trim: Boolean, lower: Boolean, upper: Boolean): ExampleSearch.Program {
        val mode = when {
            lower -> Case.LOWER
            upper -> Case.UPPER
            else -> Case.SAME
        }
        return program(Start(trim, mode), End(false, false))
    }

    fun find(rows: List<StringExamples.Case>, budget: Int = ForgeCore.Profile.MOBILE.budget): ExampleSearch.Result {
        require(rows.size in 2..12 && rows.distinctBy { it.input }.size == rows.size)
        val right = ends.filter { b -> rows.none {
            (b.fold && countYo(it.expected) > 0) || (b.spaces && ' ' in it.expected)
        } }
        var comparisons = 0
        val meeting = ForgeCore.meet(
            starts.size, right.size, ForgeCore.Profile.MOBILE, budget,
            forward = { i -> rows.map { after(starts[i].apply(it.input)) } },
            backward = { j -> rows.map { right[j].before(it) } },
            accepts = { i, j ->
                rows.all { row ->
                    comparisons++
                    right[j].apply(starts[i].apply(row.input)) == row.expected
                }
            },
            inputs = probes.asSequence().filter { x -> rows.none { it.input == x } },
            predict = { i, j, x -> right[j].apply(starts[i].apply(x)) },
        )
        val pick = meeting.trial.selection
        val chosen = if (pick.decision == ForgeCore.Decision.UNIQUE)
            program(starts[pick.picks[0]], right[pick.picks[1]]) else null
        return ExampleSearch.Result(meeting, chosen, meeting.question?.let { "«$it»" }, comparisons)
    }
}

/** Итог для каждого символа и последовательность условий обрезки краёв.
 * Каждый набор хранит отклонения от isWhitespace на исходных символах.
 * Для отсутствующих в таблице знаков все замены тождественны. */
internal data class TextForm(val mapping: Map<Char, Char>, val trims: List<Set<Char>>)

internal fun StringExamples.textForm(code: String, context: StringSearch.Context? = null): TextForm? {
    val steps = operations(code) ?: return null
    context?.observe(steps)
    val mapping = mutableMapOf<Char, Char>()
    val trims = mutableListOf<Set<Char>>()
    for (step in steps) {
        if (step.trim) {
            // Рассматриваем исходную строку. Уже отброшенные края не
            // возвращаются, следующая обрезка работает по уцелевшей части.
            val changed = mapping.filter { (source, now) -> source.isWhitespace() != now.isWhitespace() }.keys
            if (changed != trims.lastOrNull()) trims.add(changed)
        } else {
            // Регистр и подстроки не считаем посимвольными действиями.
            val from = step.literal?.singleOrNull() ?: return null
            val target = step.replacement?.singleOrNull() ?: return null
            mapping.putIfAbsent(from, from)
            for (entry in mapping.entries) if (entry.value == from) entry.setValue(target)
        }
    }
    return TextForm(mapping.filter { (source, result) -> source != result }, trims)
}

// Только точные позиции из полного разбора. Содержимое строковых
// литералов нельзя принять за вызов или вырезать по совпадению текста.
private class StringEdit(val span: IntRange, val replacement: String) {
    fun apply(source: String, remove: IntRange? = null): String {
        // Индексы принадлежат исходнику. Делаем правую замену первой.
        if (remove == null) return source.replaceRange(span, replacement)
        if (remove.first > span.last) return source.removeRange(remove).replaceRange(span, replacement)
        check(remove.last < span.first)
        return source.replaceRange(span, replacement).removeRange(remove)
    }
}

private class StringEdits {
    val drafts = mutableListOf<StringEdit>()
    val letters = linkedSetOf<Char>()
    var redundant: IntRange? = null

    fun collect(change: MatchResult) {
        val from = change.groupValues[2]
        val to = change.groupValues[3]
        // После lowercase прописная буква не встречается. Две разные
        // буквы с одной целью модель иногда объединяет в подстроку.
        if (from.length == 1 && from.lowercase().length == 1 && from != from.lowercase()) {
            drafts.add(StringEdit(change.groups[2]!!.range, from.lowercase()))
            if (redundant == null && from.single().isUpperCase())
                redundant = change.range
            letters.add(from.lowercase().single())
        } else if (from.length == 2 && from[0] != from[1] && to[0] == to[1] && to[0] !in from) {
            val split = from.map { ".replace('$it', '${to[0]}')" }.joinToString("")
            drafts.add(StringEdit(change.range, split))
            letters.addAll(from.toList())
        }
    }
}

internal class StringReview(
    val draft: String? = null, val cuts: Int = 0, val restored: Int = 0,
    val choices: Int = 0, val question: String? = null, val lengthCuts: Int = 0,
    val inquiry: RepairQuestion.Result? = null,
) {
    val disputed get() = choices > 1 && (restored > 0 || question != null)
    fun evidence(): String {
        val limit = if (lengthCuts > 0) "${StringExamples.MAX_LENGTH} знаков" else "${StringExamples.MAX_OPS} операций"
        return "Предел разбора ($limit) отсёк правок — $cuts. " +
            "Дополнительно подошло после сокращения — $restored. Всего подходит — $choices."
    }
}

internal fun StringExamples.repair(code: String, examples: List<StringExamples.Case>): String? =
    search(code, examples, emptySet(), recover = true, infer = false).draft

/** Воспроизводим старый одиночный выбор только при чтении его квитанции. */
internal fun StringExamples.archivedRepair(code: String, examples: List<StringExamples.Case>): String? =
    search(code, examples, emptySet(), recover = false).draft

internal fun StringExamples.review(code: String, examples: List<StringExamples.Case>, reserved: Set<String> = emptySet()): StringReview =
    search(code, examples, reserved, recover = true)

private fun StringExamples.search(code: String, examples: List<StringExamples.Case>, reserved: Set<String>,
                                  recover: Boolean, infer: Boolean = recover): StringReview {
    val edits = StringEdits()
    val original = read(code, edits::collect) ?: return StringReview()
    if (examples.all { original(it.input) == it.expected }) return StringReview()
    val live = linkedMapOf<String, (String) -> String>()
    val source = code.trim()
    val cut = mutableListOf<StringEdit>()
    var lengthCuts = 0
    fun test(edit: StringEdit, remove: IntRange? = null) {
        val draft = edit.apply(source, remove)
        val op = read(draft, null) { limit ->
            if (remove == null) {
                cut.add(edit)
                if (limit == StringExamples.Limit.LENGTH) lengthCuts++
            }
        } ?: return
        if (examples.all { op(it.input) == it.expected }) live[draft] = op
    }
    for (edit in edits.drafts) test(edit)
    val before = live.size
    val redundant = edits.redundant
    if (recover && cut.isNotEmpty() && redundant != null) {
        // После lowercase эта прописная буква не встречается. Освобождаем
        // одну операцию в копии. Возвращаем только отсечённые правки.
        val same = parse(source.removeRange(redundant))
        if (same != null && examples.all { same(it.input) == original(it.input) }) {
            for (edit in cut) test(edit, redundant)
        }
    }
    val added = live.size - before
    val question = if (added > 0 && live.size > 1) {
        // Сначала проверяем сочетание букв из самих замен. При занятом
        // входе пробуем обратный порядок и подмножества. Ответы закрыты.
        val letters = edits.letters.filter { it.isLetter() }
        val probes = buildList {
            fun both(s: String) {
                if (s.isNotEmpty()) { add(s); add(s.reversed()) }
            }
            val all = letters.joinToString("")
            both(all)
            for (i in all.indices) both(all.removeRange(i, i + 1))
            addAll(StringSearch.questions(examples).toList())
        }
        ForgeQuestions.separate(live.values.toList(), probes, reserved + examples.map { it.input },
            ForgeCore.Profile.MOBILE.budget) { op, x -> op(x) }
    } else null
    // При полном разборе все подходящие правки уже здесь. Не нужно
    // заново получать их перебором выдуманных ответов.
    val inquiry = if (infer && cut.isEmpty() && live.size in 2..4 && examples.size >= 2 &&
        examples.size + reserved.size < 12) {
        // Сначала проверяем буквы, о которых в открытых входах ещё нет
        // сведений. Порядок не исключает остальные из поиска.
        val seen = examples.flatMapTo(hashSetOf()) { it.input.lowercase().toList() }
        val letters = edits.letters.sortedBy { it in seen }.toSet()
        RepairQuestion.infer(live.values.toList(), letters, reserved + examples.map { it.input })
    } else null
    return StringReview(live.keys.singleOrNull(), cut.size, added, live.size, question ?: inquiry?.input,
        lengthCuts, inquiry)
}
