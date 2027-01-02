package com.uroboros.will.forge

/** Один фиксированный вход. Явная цепочка операций или одна связка
 * проверенных фрагментов. Произвольный Kotlin не читаем. */
internal class StagePlan private constructor(
    private val parts: List<ExampleSearch.Program>, private val explicitSteps: Boolean,
) : FunctionParts {
    constructor(a: ExampleSearch.Program, b: ExampleSearch.Program) : this(listOf(a, b), false)

    override val count = parts.size
    override val description = parts.mapIndexed { i, part -> "${i + 1}) ${part.description}" }.joinToString(". ")
    private val names = parts.indices.map { i ->
        when (i) {
            0 -> "prepare"
            parts.lastIndex -> "finish"
            else -> "stage${i + 1}"
        }
    }
    private val positions = parts.indices.map { 2 * (it + 1) }
    override val helpers = parts.mapIndexed { i, part ->
        part.code.replaceFirst("fun transform(", "fun ${names[i]}(")
    }
    private val signature = parts.first().code.substringBefore(" = ") + " = "
    override val entry = signature + names.fold(parts.first().parameter) { value, name -> "$name($value)" }

    /** При проверке границ вход очередной части задан планом. Даже если
     * последующий шаг обнулит результат, ошибку в середине пропустить нельзя. */
    override fun check(source: String, spec: TaskExamples, hidden: Boolean): TaskExamples.Result? {
        if (source != code || parts.any { it.type != spec.type }) return null
        val cases = examples(spec, hidden) ?: return null
        for (i in parts.indices) {
            if (cases[i].check(helpers[i], false)?.matched != cases[i].count) return null
        }
        return total(spec, hidden)
    }

    // Не разворачиваем длинную цепочку в глубокое выражение. Проверяем
    // результат на фактическом выходе предыдущего разобранного выражения.
    private fun total(spec: TaskExamples, hidden: Boolean): TaskExamples.Result? {
        return when (spec) {
            is IntExamples.Spec -> {
                val operations = helpers.map { IntExamples.operation(it) ?: return null }
                spec.check(hidden) { x -> applyAll(operations, x) }
            }
            is StringExamples.Spec -> {
                // Проверяем каждую функцию в её прежних пределах. При склейке
                // трёх корректных тел общий текст мог превысить лимит одного.
                val operations = helpers.map { StringExamples.parse(it) ?: return null }
                spec.check(hidden) { x -> operations.fold(x) { text, op -> op(text) } }
            }
        }
    }

    private fun <T : Any> applyAll(operations: List<(T) -> T?>, input: T): T? {
        var value = input
        for (op in operations) value = op(value) ?: return null
        return value
    }

    private fun examples(spec: TaskExamples, hidden: Boolean): List<TaskExamples>? {
        return when (spec) {
            is IntExamples.Spec -> {
                var inputs = (if (hidden) spec.controls else spec.examples).map { it.input }
                parts.map { part ->
                    val op = part.intOperation ?: return null
                    val rows = inputs.map { IntExamples.Case(it, op(it)) }
                    inputs = rows.map { it.expected }
                    IntExamples.Spec("", "", rows, emptyList())
                }
            }
            is StringExamples.Spec -> {
                var inputs = (if (hidden) spec.controls else spec.examples).map { it.input }
                parts.map { part ->
                    val op = part.textOperation ?: return null
                    val rows = inputs.map { StringExamples.Case(it, op(it)) }
                    inputs = rows.map { it.expected }
                    StringExamples.Spec("", "", rows, emptyList())
                }
            }
        }
    }

    enum class Fault(val label: String) {
        VALUE("Расхождение"), ORDER("Перепутан порядок вычитания"),
        SKIP("Пропущен вызов"), TWICE("Повторный вызов")
    }

    // Значения только открытого примера. Это расчёт по выражению на
    // правильном входе узла, а не наблюдение за выполнением чужой программы.
    data class Checkpoint(val input: Int, val expected: Int, val before: Int)
    data class Change(val helper: String, val example: Int, val diff: String,
                      val fault: Fault = Fault.VALUE, val point: Checkpoint? = null)

    class Repair(val plan: FunctionParts, val fixed: String, val changes: List<Change>, val boards: RepairBoards.Joint? = null,
                 val pairScope: String? = null, val pairShape: String? = null,
                 val advice: ProbeOrder.Advice = ProbeOrder.Advice.NONE,
                 val chain: RepairBoards.Chain? = null, val masked: List<String> = emptyList()) {
        val compensated get() = boards?.compensated
        val diff = changes.takeIf { it.isNotEmpty() }?.joinToString("\n") { it.diff }
        fun diagnosis() = buildString {
            for (change in changes) {
                append("${change.fault.label} в ${change.helper} на примере №${change.example}. ")
                change.point?.let {
                    append("На входе ${it.input} ожидалось ${it.expected}, по коду выходит ${it.before}. ")
                }
            }
            if (plan is FunctionGraph) {
                append("Доска А проверила входы ветвей, Б по очереди отменила правки. ")
                if (masked.isNotEmpty()) append("На открытых примерах итог скрывает ошибку в ${masked.joinToString()}. ")
            }
            boards?.let {
                when {
                    it.preferred && advice == ProbeOrder.Advice.SHAPE ->
                        append("По сходству операций в этом файле доски начали с разных примеров. ")
                    it.preferred -> append("По опыту доски начали с разных примеров. ")
                    advice == ProbeOrder.Advice.CONFLICT -> append("Прошлые проверки расходятся. Сохранил обычный порядок. ")
                    advice == ProbeOrder.Advice.REFUTED -> append("Раньше обе ошибки не подтвердились. Сохранил обычный порядок. ")
                    advice != ProbeOrder.Advice.NONE -> append("Нет двух разных ошибочных входов для подсказки. ")
                }
                append("Доски А и Б проверили одиночные замены за ${it.evaluations} шагов. ")
                if (it.firstFailed != null && it.secondFailed != null) {
                    append("А не прошла пример №${it.firstFailed}, Б — №${it.secondFailed}. ")
                }
            }
            chain?.let {
                append("Из ${changes.size} одиночных замен доска А опровергла ${it.singles.count { n -> n != null }}. ")
                append("Доска Б по очереди отменяла замены. Ошибка вернулась в ${it.omissions.count { n -> n != null }} случаях. ")
                if (null in it.omissions) append("Остальные замены подтверждены только на промежуточных шагах плана. ")
            }
            (boards?.review ?: chain?.review)?.let {
                val total = if (boards != null) 2 else changes.size * 2
                append("Чеклист · сокращённых вариантов без опровержения ${it.pending.size} из $total. ")
                if (it.pending.isNotEmpty()) append("Полный порядок задан в задаче. ")
            }
            compensated?.let { append("На примере №$it ошибки компенсируют друг друга. ") }
        }

        fun check(candidate: String, spec: TaskExamples, hidden: Boolean): TaskExamples.Result? =
            if (candidate == fixed) plan.check(plan.code, spec, hidden) else null
    }

    data class Probe(val helper: String, val input: String, val original: String, val proposed: String)

    /** Отказ в допуске до уточнения. Вопрос живёт только в диалоге.
     * Ответ относится к конкретному исходнику и тому же плану. */
    class Question(
        val input: String, val original: String, val proposed: String, val spent: Int,
        private val sourceHash: String, private val planHash: String,
        val hit: ProbeOrder.Hit? = null, val reordered: Boolean = false,
        val transferred: Boolean = false,
        val unresolved: String? = null,
        private val batch: List<Probe> = emptyList(), private val cursor: Int = 0,
    ) : IllegalArgumentException("Для ремонта нужен ещё один открытый пример.") {
        val probes get() = spent / (1 shl maxOf(1, batch.size))
        val multiple get() = batch.isNotEmpty()

        fun next(): Question? = batch.getOrNull(cursor + 1)?.let {
            Question(it.input, it.original, it.proposed, spent, sourceHash, planHash,
                unresolved = it.helper, batch = batch, cursor = cursor + 1)
        }

        fun confirmed(request: ForgeAdmission.Input): Boolean {
            val repair = request.stageRepair ?: return false
            val plan = repair.plan as? StagePlan ?: return false
            if (multiple) {
                if (cursor != batch.lastIndex || !matches(request.initialDraft, plan)) return false
                val base = request.exampleCount - batch.size
                if (base < 2 || request.intake.orderSha == null) return false
                return batch.withIndex().all { (i, probe) ->
                    val row = base + i
                    repair.changes.singleOrNull { it.example == row + 1 }?.helper == probe.helper &&
                        when (val spec = request.spec) {
                            is IntExamples.Spec -> spec.examples[row].let {
                                probe.input == it.input.toString() && probe.proposed == it.expected.toString()
                            }
                            is StringExamples.Spec -> spec.examples[row].let {
                                probe.input == "«${it.input}»" && probe.proposed == "«${it.expected}»"
                            }
                            null -> false
                        }
                }
            }
            val change = if (unresolved == null) {
                repair.changes.singleOrNull() ?: return false
            } else {
                if (hit != null || repair.changes.size < 2) return false
                // Единственное новое свидетельство нужно именно для этой части.
                repair.changes.singleOrNull { it.example == request.exampleCount }
                    ?.takeIf { it.helper == unresolved } ?: return false
            }
            if (change.example != request.exampleCount || !matches(request.initialDraft, repair.plan)) return false
            val revision = request.intake.orderSha ?: return false
            val line = plan.positions[plan.names.indexOf(change.helper)]
            if (hit != null && hit.scope != CodePrototype.probeKey(revision, line, repair.plan.code,
                    request.initialDraft.lines()[line])) return false
            return when (val spec = request.spec) {
                is IntExamples.Spec -> spec.examples.last().let {
                    input == it.input.toString() && proposed == it.expected.toString()
                }
                is StringExamples.Spec -> spec.examples.last().let {
                    input == "«${it.input}»" && proposed == "«${it.expected}»"
                }
                null -> false
            }
        }

        fun matches(source: String, plan: FunctionParts?) = plan is StagePlan &&
            sourceHash == ForgeIntake.checklistRef(source) && planHash == ForgeIntake.checklistRef(plan.code)
    }

    // Бит означает возврат старого выражения. Для вопроса об одной части
    // результат должен зависеть только от её бита при любом выборе соседей.
    private fun <T : Any> separate(source: String, spec: TaskExamples, budget: Int, indices: List<Int>,
                                   inputs: Sequence<T>, before: List<(T) -> T?>, after: List<(T) -> T>,
                                   format: (T) -> String): Question? {
        if (indices.size !in 2..3 || spec.count + spec.controlCount + indices.size > 12) return null
        val width = 1 shl indices.size
        val variants = (0 until width).map { mask ->
            after.mapIndexed { i, op ->
                val bit = indices.indexOf(i)
                if (bit >= 0 && mask and (1 shl bit) != 0) before[i] else op
            }
        }
        val questions = linkedMapOf<Int, Probe>()
        var pending = (1 until width).map { it.toString() }
        var spent = 0
        for (x in inputs.distinct().take(budget / width)) {
            spent += width
            val values = variants.map { applyAll(it, x) }
            if (null in values) continue
            val choice = indices.indices.singleOrNull { values[1 shl it] != values[0] } ?: continue
            if (choice in questions) continue
            val bit = 1 shl choice
            if (values.indices.any { values[it] != values[it and bit] }) continue
            // А проверяет одиночные отмены, Б — совместные. До ответа
            // владельца опровержения действуют только внутри прогноза.
            val witness = spec.count + questions.size + 1
            fun evidence(single: Boolean) = pending.associateWith { id ->
                val mask = id.toInt()
                witness.takeIf { (mask.countOneBits() == 1) == single && values[mask] != values[0] }
            }
            val review = RepairBoards.review(pending, evidence(true), evidence(false))
            if (review.stalled) continue
            pending = review.pending
            questions[choice] = Probe(names[indices[choice]], format(x),
                format(requireNotNull(values[bit])), format(requireNotNull(values[0])))
            if (pending.isEmpty() && questions.size == indices.size) {
                val first = questions.values.first()
                return Question(first.input, first.original, first.proposed, spent,
                    ForgeIntake.checklistRef(source), ForgeIntake.checklistRef(code),
                    unresolved = first.helper, batch = questions.values.toList())
            }
        }
        return null
    }

    // Два прогноза полного результата на вход. Расхождение в середине, которое
    // скроет вторая функция, не позволяет владельцу выбрать по конечному ответу.
    private fun distinguish(source: String, lines: List<String>, spec: TaskExamples, budget: Int,
                            order: ProbeOrder, scope: CodePrototype.ProbeKey?,
                            unresolved: String? = null, indices: List<Int> = emptyList()): Question? {
        require(budget in 0..ForgeCore.Profile.MOBILE.budget)
        if (budget < 2 || spec.count + spec.controlCount >= 12) return null
        val old = positions.map { lines[it].removePrefix("private ") }
        fun <T : Any> find(inputs: Sequence<T>, standard: List<T>, old: (T) -> T?, new: (T) -> T,
                           format: (T) -> String): Question? {
            val eligible = inputs.distinct().take(budget / 2).toList()
            val choice = scope?.let { order.preferred(it, standard, eligible) }
            val prior = choice?.input
            val queue = if (prior == null) eligible else listOf(prior) + eligible.filterNot { it == prior }
            var spent = 0
            for (x in queue) {
                spent += 2
                val before = old(x) ?: continue
                val after = new(x)
                if (before == after) continue
                val id = standard.indexOf(x)
                val hit = if (scope != null && id >= 0) ProbeOrder.Hit(scope, id,
                    if (prior != null && x != prior) standard.indexOf(prior) else -1) else null
                return Question(format(x), format(before), format(after), spent,
                    ForgeIntake.checklistRef(source), ForgeIntake.checklistRef(code), hit, prior != null,
                    choice?.transferred == true, unresolved)
            }
            return null
        }
        return when (spec) {
            is IntExamples.Spec -> {
                val before = old.map { IntExamples.operation(it) ?: return null }
                val after = parts.map { it.intOperation ?: return null }
                val adjacent = spec.examples.asSequence().flatMap { sequenceOf(it.input - 1, it.input + 1) }
                val inputs = (IntSearch.questions(spec.examples) + adjacent +
                    sequenceOf(Int.MIN_VALUE, Int.MAX_VALUE)).filter { x ->
                    spec.examples.none { it.input == x } && spec.controls.none { it.input == x }
                }
                if (indices.isNotEmpty()) return separate(source, spec, budget, indices, inputs, before, after) { it.toString() }
                find(inputs, IntSearch.questions(emptyList()).toList(), { applyAll(before, it) },
                    { x -> after.fold(x) { n, op -> op(n) } }, { it.toString() })
            }
            is StringExamples.Spec -> {
                val before = old.map { StringExamples.parse(it) ?: return null }
                val after = parts.map { it.textOperation ?: return null }
                val inputs = StringSearch.questions(spec.examples).filter { x -> spec.controls.none { it.input == x } }
                if (indices.isNotEmpty()) return separate(source, spec, budget, indices, inputs, before, after) { "«${it}»" }
                find(inputs, StringSearch.questions(emptyList()).toList(), { applyAll(before, it) },
                    { x -> after.fold(x) { text, op -> op(text) } }, { "«$it»" })
            }
        }
    }

    /** Сравниваем исходную цепочку и обе одиночные замены. Если порядок
     * действий выведен только из примеров, иной способ разбиения допустим,
     * пока итог не опровергнут хотя бы на одном открытом входе. */
    private fun jointCheck(lines: List<String>, changed: List<Int>, spec: TaskExamples,
                           changes: List<Change>, preferSeparate: Boolean): RepairBoards.Joint {
        val witnesses = (changes.first().example - 1) to (changes.last().example - 1)
        val old = positions.map { lines[it].removePrefix("private ") }
        val first = positions.indexOf(changed.first())
        val second = positions.indexOf(changed.last())
        return when (spec) {
            is IntExamples.Spec -> RepairBoards.linked(spec.examples.map { it.input to it.expected },
                old.map { requireNotNull(IntExamples.operation(it)) }, parts.map { requireNotNull(it.intOperation) },
                first, second, explicitSteps, witnesses, preferSeparate)
            is StringExamples.Spec -> RepairBoards.linked(spec.examples.map { it.input to it.expected },
                old.map { requireNotNull(StringExamples.parse(it)) }, parts.map { requireNotNull(it.textOperation) },
                first, second, explicitSteps, witnesses, preferSeparate)
        }
    }

    /** Только форма Кузницы. Для каждой замены нужен отдельный открытый контрпример.
     * Контроль остаётся закрытым до проверки собранной копии. */
    fun repair(source: String, spec: TaskExamples, probeBudget: Int = 0,
               order: ProbeOrder = ProbeOrder(), revision: String? = null, preferSeparate: Boolean = false): Repair {
        require(spec.count >= 2 && spec.controlCount > 0 && parts.all { it.type == spec.type }) {
            "Для цепочки нужны минимум два открытых примера и отдельный контроль."
        }
        val newline = if ("\r\n" in source) "\r\n" else "\n"
        val body = source.removeSuffix(newline)
        val lines = body.split(newline)
        val expected = code.lines()
        require(lines.size == expected.size && lines[0] == expected[0] &&
            positions.all { lines[it - 1].isEmpty() } && lines.none { '\r' in it || '\n' in it }) {
            "Изменена форма файла или порядок вызовов Кузницы."
        }
        val changed = positions.filter { lines[it] != expected[it] }
        val samples = requireNotNull(examples(spec, false))
        val changes = mutableListOf<Change>()
        val fixed = lines.toMutableList()
        for ((index, i) in positions.withIndex()) {
            val prefix = expected[i].substringBefore(" = ") + " = "
            require(lines[i].startsWith(prefix)) { "Изменена сигнатура функции." }
            val cases = samples[index]
            val result = requireNotNull(cases.check(lines[i].removePrefix("private "), false)) {
                "Выражение в строке ${i + 1} не удалось проверить."
            }
            if (i !in changed) {
                require(result.matched == cases.count) { "Соседняя функция не прошла проверку." }
                continue
            }
            require(cases.check(helpers[index], false)?.matched == cases.count) {
                "Замена не прошла проверку своей части."
            }
            val helper = names[index]
            val example = result.firstIndex?.plus(1)
            if (example == null) continue
            changes += Change(helper, example, "Функция $helper, строка ${i + 1}\n- ${lines[i]}\n+ ${expected[i]}")
            fixed[i] = expected[i]
        }
        require(total(spec, false)?.matched == spec.count) { "Порядок действий расходится с примерами." }
        if (changed.isEmpty()) return Repair(this, source, emptyList())
        if (changes.size < changed.size) {
            val unknown = changed.filter { fixed[it] != expected[it] }
            if (unknown.size > 1) {
                distinguish(source, fixed, spec, probeBudget, order, null,
                    indices = unknown.map { positions.indexOf(it) })?.let { throw it }
                throw IllegalArgumentException(
                "Для нескольких частей нет отдельных примеров ошибки. Уточните задачу. Файл не изменён.")
            }
            val index = unknown.single()
            // Обе версии уже включают правки с открытыми свидетельствами.
            // Проверяем только оставшуюся разницу по конечному ответу. Опыт
            // одиночной правки к промежуточной копии не относится.
            val unresolved = if (changes.isEmpty()) null else names[positions.indexOf(index)]
            val scope = if (unresolved != null) null else revision?.let {
                CodePrototype.probeKey(it, index, code, lines[index])
            }
            distinguish(source, fixed, spec, probeBudget, order, scope, unresolved)?.let { throw it }
            val reason = if (unresolved == null) "На доступных входах ошибку не подтвердил."
                else "Для $unresolved нет отдельного примера ошибки."
            throw IllegalArgumentException("$reason Нужен другой открытый пример.")
        }
        val copy = fixed.joinToString(newline) + source.substring(body.length)
        if (changes.size > 2) {
            val old = positions.map { lines[it].removePrefix("private ") }
            val steps = changed.map { positions.indexOf(it) }
            val witnesses = changes.map { it.example - 1 }
            val chain = when (spec) {
                is IntExamples.Spec -> RepairBoards.chain(spec.examples.map { it.input to it.expected },
                    old.map { requireNotNull(IntExamples.operation(it)) }, parts.map { requireNotNull(it.intOperation) },
                    steps, witnesses, explicitSteps)
                is StringExamples.Spec -> RepairBoards.chain(spec.examples.map { it.input to it.expected },
                    old.map { requireNotNull(StringExamples.parse(it)) }, parts.map { requireNotNull(it.textOperation) },
                    steps, witnesses, explicitSteps)
            }
            return Repair(this, copy, changes, chain = chain)
        }
        if (changes.size != 2) return Repair(this, copy, changes)
        val context = revision?.let { rev -> order.document?.let { "$rev/$it" } }
        val scope = (context ?: revision)?.let {
            ForgeIntake.checklistRef("pair-1/$it/" + ForgeIntake.checklistRef(source) + "/" + ForgeIntake.checklistRef(copy))
        }
        val shape = context?.let { CodePrototype.pairShape(it, lines, fixed) }
        val advice = order.advice(scope, shape)
        val prefer = preferSeparate || advice == ProbeOrder.Advice.EXACT || advice == ProbeOrder.Advice.SHAPE
        val boards = jointCheck(lines, changed, spec, changes, prefer)
        return Repair(this, copy, changes, boards, scope, shape, advice)
    }

    companion object {
        fun fromFragments(parts: List<ExampleSearch.Program>): StagePlan {
            require(parts.size in 2..3 && parts.all { it.type == parts.first().type })
            return StagePlan(parts, explicitSteps = false)
        }

        // Только подсказка для диалога и обнаружения неполной квитанции.
        // Для допуска сравниваем весь файл с планом.
        fun looksStaged(source: String): Boolean {
            val entry = source.lineSequence().first()
            return (entry.startsWith("fun transform(") && "= finish(" in entry && "prepare(" in entry) ||
                (entry == "fun transform(n: Int): Int {" && source.lineSequence().drop(1).firstOrNull()?.startsWith("    val v") == true)
        }

        fun module(goal: String, minimumParts: Int = 2): StagePlan? {
            val groups = IntChain.split(goal) ?: IntChain.parse(goal)?.individual() ?: return null
            // Если попросили больше файлов, разделяем группы по готовым шагам.
            // Пустые файлы и фиктивные операции для заполнения не создаём.
            val parts = if (groups.size < minimumParts) groups.flatMap { it.individual() } else groups
            return StagePlan(parts.map { it.program() }, explicitSteps = true)
        }

        fun from(spec: TaskExamples, search: ExampleSearch.Result?): StagePlan? {
            if (search != null) return search.stages
            if (spec !is IntExamples.Spec) return null
            val chain = IntChain.split(spec.goal) ?: return null
            return StagePlan(chain.map { it.program() }, explicitSteps = true)
        }
    }
}
