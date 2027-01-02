package com.uroboros.will.forge

/**
 * Проверка развилки до подтверждения. Равенство a*x+b доказуемо для Int
 * с переполнением. Ограничение диапазона и произвольный Kotlin такой
 * гарантии не дают. Свидетельство о функции не доказывает авторство.
 */
internal object ForkReview {
    enum class Mode { CREATE, BEHAVIOUR, ORIGINAL, ANALYSE, UNKNOWN }
    enum class Start(val first: Int) { TASK(1), FORK(3), TRIGGER(9) }

    data class Goal(val mode: Mode, val amount: Int, val first: Int? = null, val equal: Boolean = false)
    data class Result(
        val message: String,
        val proposal: IntChain? = null,
        val passes: List<ChecklistGraph.Graph> = emptyList(),
        val hint: StepPreference.Hint? = null
    )

    /** Первым идёт вопрос, от которого зависит остальная проверка. */
    private fun run(start: Start, inspect: (Int) -> String): ChecklistGraph.Graph {
        val points = listOf(start.first) + (1..9).filter { it != start.first }
        var graph = ChecklistGraph.Graph(points.mapIndexed { i, number ->
            ChecklistGraph.Item(number.toString(), false, ChecklistGraph.Gate.L1,
                depends = listOfNotNull(points.getOrNull(i - 1)?.toString()))
        })
        for (id in checkNotNull(ChecklistGraph.design(graph))) {
            val evidence = inspect(id.toInt())
            graph = checkNotNull(ChecklistGraph.close(graph, id, evidence))
        }
        return graph
    }

    fun sum(a: Int, b: Int) = IntChain.parse("прибавить $a, затем прибавить $b")

    private val Goal.canPropose get() = mode == Mode.CREATE || mode == Mode.BEHAVIOUR

    private fun Goal.fits(chain: IntChain): Boolean =
        chain.affineAfter() == (1 to amount) && chain.steps.size == 2 &&
            chain.steps.all { it.op == IntChain.Op.ADD } &&
            (first == null || chain.steps.first().n == first) &&
            (!equal || chain.steps.first().n == chain.steps.last().n)

    // У двух допустимых разложений совпадают итог для каждого Int и все
    // заданные условия. Только здесь можно пренебречь неизвестным вкусом
    // автора. При ничьей предпочитаем меньший максимальный модуль шага,
    // затем меньший модуль первого и само первое число. Это соглашение
    // для устойчивости к перестановке, без обещания ускорения.
    private val byStep = compareBy<IntChain>(
        { chain -> chain.steps.maxOf { kotlin.math.abs(it.n) } },
        { kotlin.math.abs(it.steps.first().n) },
        { it.steps.first().n }
    )

    private fun Goal.alternative(): IntChain? {
        val a = first ?: (amount / 2)
        return sum(a, amount - a)?.takeIf { fits(it) }
    }

    /** Проверяем и саму предложенную запись, включая скобки и край Int. */
    fun verify(goal: Goal, chain: IntChain, code: String): Boolean {
        if (!goal.fits(chain) || code != chain.code) return false
        val evaluate = IntExamples.operation(code) ?: return false
        return listOf(Int.MIN_VALUE, -1, 0, Int.MAX_VALUE).all { evaluate(it) == it + goal.amount }
    }

    private fun Goal.noMatch() = when {
        equal && amount % 2 != 0 -> "Нечётную сумму нельзя разделить на два равных целых. Допустить разные шаги?"
        equal && first != null && first * 2 != amount -> "Первое слагаемое и равенство шагов противоречат сумме. Какое условие изменить?"
        else -> "Не нашёл двух слагаемых в пределах трёх цифр с такими условиями."
    }

    /** Условия заданы двумя полными программами. Сравнение не восстанавливает
     * предпочтения автора и не разрешает менять выбранный файл. */
    fun chains(mode: Mode, left: IntChain, right: IntChain, selected: Boolean): Result {
        var allowed = false
        var proof: IntChain.Comparison = IntChain.Comparison.Unknown
        var message = ""
        var chosen: IntChain? = null
        val first = run(Start.FORK) { point ->
            when (point) {
                1 -> {
                    allowed = !selected && (mode == Mode.CREATE || mode == Mode.BEHAVIOUR)
                    if (allowed) "Только предложение до подтверждения" else "Создание отключено"
                }
                2 -> "Сохраняю шаги предложенных вариантов"
                3 -> {
                    proof = left.compareResult(right)
                    message = when (val result = proof) {
                        IntChain.Comparison.Equal -> (left.fixedResult() ?: right.fixedResult())?.let {
                            "Обе цепочки всегда дают $it, независимо от входа."
                        } ?: "Оба варианта дают один результат для каждого Int."
                        IntChain.Comparison.Unknown -> "Не удалось проверить весь диапазон Int за " +
                            ForgeCore.Profile.MOBILE.budget + " участков. Какой вариант сохранить?"
                        is IntChain.Comparison.Different -> "При входе " + result.input + " первый даёт " +
                            result.left + ", второй " + result.right + ". Какой результат нужен?"
                    }
                    message
                }
                4 -> "Проверка Int с переполнением и ограничениями диапазона"
                5 -> {
                    if (allowed && proof == IntChain.Comparison.Equal)
                        chosen = minOf(left, right, compareBy({ it.steps.size }, { it.description }))
                    chosen?.description ?: "Нет предложения"
                }
                6 -> {
                    if (chosen != null) message += if (left.steps.size == right.steps.size)
                        " При равной длине сравнил описания по алфавиту." else " Выбрал меньше шагов."
                    message
                }
                7 -> {
                    message = when (mode) {
                        Mode.ORIGINAL -> "Для точного восстановления нужен исходник или проверенная копия."
                        Mode.UNKNOWN -> "Восстановить поведение или точный текст функции?"
                        Mode.ANALYSE -> "Разбор без запуска. $message"
                        else -> when {
                            selected -> "Выбран файл. Для новой функции начни отдельно, файл оставил без изменений."
                            mode == Mode.BEHAVIOUR -> "$message Исходный текст неизвестен."
                            else -> message
                        }
                    }
                    message
                }
                8 -> "Сравнение результата не устанавливает равенство промежуточных шагов"
                9 -> "Только два полностью разобранных варианта"
                else -> error("Нет такого пункта")
            }
        }
        val choice = chosen ?: return Result(message, passes = listOf(first))
        val raw = choice.steps.joinToString(", затем ") { it.describe() }
        val parsed = IntChain.parse(raw)
        var verified = false
        val second = run(Start.TASK) { point ->
            when (point) {
                1 -> "Повторная проверка плана до подтверждения"
                2 -> "Без изменения шагов"
                3 -> if (parsed?.steps == choice.steps) "Выбранная цепочка сохранена" else "Шаги изменились"
                4 -> "Сверка с записью Kotlin"
                5 -> parsed?.description ?: "Нет предложения"
                6 -> message
                7 -> "Проверка записи не даёт разрешения на запуск"
                8 -> {
                    val code = FirstDraft.preset(raw)?.code
                    val evaluate = code?.let(IntExamples::operation)
                    verified = parsed?.steps == choice.steps && code == choice.code && evaluate != null &&
                        listOf(Int.MIN_VALUE, -1, 0, 1, Int.MAX_VALUE).all { evaluate(it) == choice.apply(it) }
                    if (verified) "Проверены шаги и запись Kotlin" else "Проверка записи не прошла"
                }
                9 -> if (verified) "Предложение готово" else "Выдачи кода нет"
                else -> error("Нет такого пункта")
            }
        }
        val passes = listOf(first, second)
        if (!verified) return Result("Проверка записи не прошла. Сборку не предлагаю.", passes = passes)
        return Result("$message Предлагаю " + choice.description + ".", parsed, passes)
    }

    fun decide(goal: Goal, offered: List<IntChain>, history: List<StepPreference.Choice> = emptyList(),
               selected: Boolean = false): Result {
        if (offered.size !in 1..2 || goal.amount !in -999..999)
            return Result("Нужны один или два варианта и сумма в пределах трёх цифр.")
        val passes = mutableListOf<ChecklistGraph.Graph>()
        var hint: StepPreference.Hint? = null
        var message = ""
        var proposal: IntChain? = null
        fun pass(start: Start, pool: List<IntChain>, repeat: Boolean) {
            var eligible = false
            var allowed = false
            var matches = emptyList<IntChain>()
            var choice: IntChain? = null
            var mayCorrect = false
            var reason = ""
            var supported = false
            passes += run(start) { point ->
                when (point) {
                    1 -> {
                        allowed = !selected && goal.canPropose
                        if (allowed) "Только предложение до подтверждения" else "Создание отключено"
                    }
                    2 -> {
                        // Нельзя исправлять неудачную повторную проверку ещё одной догадкой.
                        mayCorrect = allowed && !repeat
                        if (mayCorrect) "Допустим пересчёт второго слагаемого" else "Без подстановки"
                    }
                    3 -> {
                        matches = pool.distinctBy { it.steps }.filter { goal.fits(it) }
                        "Подходят " + matches.size + " из " + pool.size
                    }
                    4 -> {
                        if (allowed && eligible && matches.size == 2)
                            hint = StepPreference.suggest(history, matches)
                        "Два сложения, сумма " + goal.amount + ", первый шаг " +
                            (goal.first ?: "свободный") + (if (goal.equal) ", поровну" else "") +
                            ", гипотез " + (hint?.alternatives ?: 0)
                    }
                    5 -> {
                        // Индекс относится к уже проверенным вариантам первого
                        // прохода. При повторе сверяем именно выбранную запись.
                        if (allowed) choice = when {
                            matches.size == 2 -> hint?.option?.let { matches[it] } ?: matches.minWithOrNull(byStep)
                            else -> matches.singleOrNull()
                        }
                        if (choice == null && mayCorrect) choice = goal.alternative()
                        choice?.description ?: "Нет предложения"
                    }
                    6 -> {
                        reason = when {
                            matches.size > 1 && allowed && hint?.option != null ->
                                "Оба варианта подходят. Для автовыбора учёл прежние примеры."
                            matches.size > 1 && allowed ->
                                "Оба варианта подходят. Автовыбор по величине шагов, при равенстве сравниваю первый шаг."
                            matches.size > 1 -> "Оба варианта подходят. Разница в промежуточном числе."
                            matches.size == 1 -> "Подходит один вариант."
                            choice != null -> "Исходные варианты не подходят. Нашёл другое разложение."
                            !allowed -> "Среди предложенных вариантов подходящих нет."
                            else -> goal.noMatch()
                        }
                        reason
                    }
                    7 -> {
                        reason = when (goal.mode) {
                            Mode.ORIGINAL -> "Для точного восстановления нужен исходник или проверенная копия. Сумма не определяет текст."
                            Mode.ANALYSE -> "Разбор без запуска. $reason"
                            Mode.UNKNOWN -> "Восстановить поведение или точный текст функции?"
                            else -> if (selected) "Выбран файл. Для новой функции начни отдельно, файл оставил без изменений."
                                else reason
                        }
                        reason
                    }
                    8 -> {
                        supported = choice?.let { verify(goal, it, it.code) } == true
                        if (choice != null && !supported) reason = "Проверка записи не прошла. Сборку не предлагаю."
                        if (supported) "Проверены шаги, формула и запись Kotlin" else "Выдачи кода нет"
                    }
                    9 -> {
                        val same = pool.count { it.affineAfter() == (1 to goal.amount) }
                        eligible = !repeat && same == 2 && pool.all { goal.fits(it) } && history.size in StepPreference.size &&
                            !selected && goal.canPropose
                        "Совпадений по результату " + same + " из " + pool.size +
                            if (eligible) ". Сравню с прошлыми выборами" else ". Поиск признака отключён"
                    }
                    else -> error("Нет такого пункта")
                }
            }
            if (!repeat) message = reason
            proposal = choice.takeIf { supported }
        }

        val start = when {
            history.isNotEmpty() -> Start.TRIGGER
            offered.size > 1 -> Start.FORK
            else -> Start.TASK
        }
        pass(start, offered, false)
        val chosen = proposal ?: return Result(message, passes = passes)
        val raw = chosen.steps.joinToString(", затем ") { it.describe() }
        val parsed = IntChain.parse(raw)
        pass(Start.TASK, listOfNotNull(parsed), true)
        if (proposal?.steps != chosen.steps) return Result("Повторная проверка не прошла. Сборку не предлагаю.", passes = passes)
        val advice = hint
        val index = advice?.option
        val note = when {
            index != null -> " В прежних выборах повторялось " + advice.rule +
                " (a и b — шаги). Это подсказка о предпочтении. Оба варианта дают один результат."
            advice?.alternatives == 0 -> " Общего признака в прошлых выборах не нашёл."
            advice != null -> " Правила расходятся или не различают варианты."
            history.isNotEmpty() -> " Прежние выборы не применял. Нужны два допустимых варианта и хотя бы три разные суммы того же знака."
            else -> ""
        }
        val scope = if (goal.mode == Mode.BEHAVIOUR) " Воссоздаю поведение, исходный текст неизвестен." else ""
        return Result(message + scope + note + " Предлагаю " + chosen.description + ".", chosen, passes, hint)
    }
}
