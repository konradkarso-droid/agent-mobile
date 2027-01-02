package com.uroboros.will.tasks

import com.uroboros.initiative.ForgeInitiative
import com.uroboros.will.forge.ForgeAdmission
import com.uroboros.will.forge.ForgeIntake
import com.uroboros.will.forge.ForgeRun
import com.uroboros.memory.RiskTrigger
import com.uroboros.memory.nav.LemmaDictionary
import com.uroboros.memory.nav.LemmaHolder
import com.uroboros.memory.nav.SemanticFeatures
import com.uroboros.util.TextFold
import com.uroboros.will.forge.ApplicationPlan
import com.uroboros.will.forge.BoundaryProbe
import com.uroboros.will.forge.ForkRequest
import com.uroboros.will.forge.SequenceReview
import com.uroboros.will.forge.StockExample
import com.uroboros.will.forge.ExampleFields
import com.uroboros.will.forge.ExampleReview
import com.uroboros.will.forge.ExpenseProject
import com.uroboros.will.forge.FirstDraft
import com.uroboros.will.forge.ForgeCore
import com.uroboros.will.forge.ExampleSearch
import com.uroboros.will.forge.StringExamples
import com.uroboros.will.forge.IntExamples
import com.uroboros.will.forge.FunctionGraph
import com.uroboros.will.forge.KotlinModule
import com.uroboros.will.forge.TestStrength
import com.uroboros.will.forge.IntChain
import com.uroboros.will.forge.ForgeFragment
import com.uroboros.will.forge.ForgeRepair
import com.uroboros.will.forge.StagePlan
import com.uroboros.will.forge.TaskExamples

/**
 * Только разговор владельца в приложении. Сходство слов выбирает вопрос, но не
 * ответ за человека. Итог можно лишь показать в обычном подтверждении Кузницы.
 * На телефоне проверяем одно целое число или одну строку. Диалог живёт до
 * ухода с экрана, без записи ответов в очередь поручений или историю модели.
 */
internal class ForgeDialogue(private val fragments: () -> List<ForgeFragment> = { emptyList() }) {
    enum class ProjectTurn { NONE, START, DETAIL }
    data class Reply(val message: String, val task: String? = null, val selected: String? = null,
                     val question: StagePlan.Question? = null, val project: ExpenseProject? = null,
                     val originalHash: String? = null, val stockExample: StockExample? = null)
    private data class Draft(val goal: String, val selected: String?, val numbers: Boolean? = null,
                             val example: String? = null, val inquiry: Inquiry? = null, val stagedFile: Boolean = false,
                             val question: StagePlan.Question? = null, val application: Boolean = false,
                             val stopped: Stopped? = null, val review: ExampleReview? = null)

    private val purpose = Regex(
        """^(?:(?:на телефоне|на android|на компьютере)\s+)?(?:для|чтобы|учет|учитывать|записывать|считать|вести|хранить|показывать)\s+""")
    private var draft: Draft? = null
    val active get() = draft != null

    // Связь живёт только на экране владельца. Текст реплики не задаёт файл.
    class Watch(val selected: String) { internal val marker = Any() }
    private var waiting: Any? = null
    private class Stopped(val chatId: String, val probe: String, val hash: String, val message: String)

    fun clear() { draft = null; waiting = null }
    fun dropWatch() { waiting = null }

    fun watchRepair(selected: String): Watch? {
        if (active) return null
        return Watch(selected).also { waiting = it.marker }
    }

    fun afterStop(watch: Watch, chatId: String, order: ForgeAdmission.Input, report: ForgeRun.ForgeReport) {
        if (waiting !== watch.marker || active) return
        dropWatch()
        val task = order.task ?: return
        if (!order.canAskRepair || order.initialDraft != report.draft) return
        val probe = ForgeInitiative.clarification(report, task) ?: return
        val target = if (probe.startsWith('«')) "из $probe? Ответь в кавычках, сохрани пробелы."
            else "для числа $probe?"
        val why = when {
            report.repairCuts > 0 -> "Предел разбора скрыл другие подходящие правки."
            order.searchRepair -> "Подходят разные правила."
            else -> "На твоих примерах правки совпадают, а на следующей строке дают разные результаты."
        }
        val message = "Ремонт остановлен. $why Что должно получиться $target " +
            "Перед ремонтом покажу обновлённую задачу. Можно ответить «отмена»."
        draft = Draft(task, watch.selected, stopped = Stopped(chatId, probe,
            ForgeIntake.checklistRef(order.initialDraft), message))
    }

    fun questionFor(chatId: String): String? = draft?.stopped?.takeIf { it.chatId == chatId }?.message

    private fun answerAfterStop(previous: Draft, stopped: Stopped, phrase: String, folded: String): Reply? {
        clear()
        // В отличие от выбора цели одно слово обычного разговора не становится примером.
        val answer = if (stopped.probe.startsWith('«')) {
            if (!phrase.startsWith('«') && !phrase.startsWith('"') && folded != "пустая строка") return null
            stringAnswer(phrase)
        } else number(folded)
        val next = ForgeInitiative.addAnswer(previous.goal, stopped.probe, answer ?: return null)
            ?: return Reply("Не удалось добавить пример. Ремонт не запускал.")
        return Reply("Добавил открытый пример. Сверю исходник перед подтверждением.",
            next, previous.selected, originalHash = stopped.hash)
    }

    /** Ссылку передаёт только системный выбор файла. Реплика не может её назначить. */
    fun askGoal(selected: String? = null, stagedFile: Boolean = false): Reply {
        dropWatch()
        draft = Draft("", selected, stagedFile = stagedFile)
        if (stagedFile) return Reply("Как должны работать части файла? Повтори исходную задачу или дай примеры. Проверю каждую часть отдельно и покажу правки для копии.")
        return Reply(if (selected == null) "Что должна делать функция? Опиши своими словами."
            else "Что должна делать исправленная функция? Опиши своими словами или предложи подобрать правило по примерам. Работаю с копией.")
    }

    /** Вызывается после проверки выбранного файла. Новый открытый пример
     * попадёт на подтверждение только при самостоятельном ответе владельца. */
    fun askStage(task: String, selected: String, question: StagePlan.Question): Reply {
        clear()
        val spec = requireNotNull(TaskExamples.parse(task))
        val next = spec.prompt.removeSuffix(".") + ", ${question.input} → ${question.proposed}" +
            task.removePrefix(spec.prompt)
        val augmented = if (ForgeRepair.validTask(next)) TaskExamples.parse(next) else null
        if (augmented == null || augmented.count != spec.count + 1 || augmented.controlCount != spec.controlCount)
            return Reply("Для ещё одного примера не хватило места. Ремонт не запускал.")
        draft = Draft(next, selected, question = question)
        val input = if (spec is StringExamples.Spec) "из ${question.input}? Ответь в кавычках, сохрани пробелы."
            else "для числа ${question.input}?"
        val reason = if (question.multiple) "Проверяю часть ${question.unresolved} отдельно от остальных."
            else if (question.unresolved == null) "На открытых примерах файл и план дают одинаковый результат."
            else "Остальные правки подтверждены примерами. Нужно проверить ещё одну часть, ${question.unresolved}."
        return Reply("$reason Что должно получиться $input")
    }

    private fun answerStage(previous: Draft, question: StagePlan.Question, phrase: String, folded: String): Reply? {
        clear()
        val answer = if (question.input.startsWith('«')) stringAnswer(phrase) else number(folded)
        return when (answer) {
            null -> null
            question.original -> if (question.unresolved == null)
                Reply("Такой ответ уже даёт исходная функция. Копию менять не буду.")
            else Reply("Такой ответ даёт копия без правки ${question.unresolved}. Уточни задачу. Ремонт не запускал.")
            question.proposed -> question.next()?.let { askStage(previous.goal, requireNotNull(previous.selected), it) }
                ?: Reply("Добавил ответ к открытым примерам. Перед ремонтом проверь правку.",
                previous.goal, previous.selected, question)
            else -> Reply("Ни один вариант не даёт такого ответа. Уточни задачу. Ремонт не запускал.")
        }
    }

    private fun ask(next: Draft): Reply {
        draft = next
        val numbers = next.numbers
        val question = when {
            numbers == null -> "С чем работает функция — с числом или с текстом?"
            next.example == null -> if (numbers) "Какой результат нужен для числа 3?"
                else "Что должно получиться из « Ёж »? Пробелы по краям тоже учитываются."
            else -> "Вот как я понял задачу.\n${next.goal}\n${next.example}\n" +
                "Проверим на другом примере. Ответ не передам модели. " +
                if (numbers) "Что должно получиться для −7?"
                else "Что должно получиться из « ЛЁН »? Пробелы по краям тоже учитываются."
        }
        return Reply(question)
    }

    private data class Inquiry(val shown: String, val input: String, val control: Boolean, val question: String,
                               val extraInputs: List<Int>)

    private fun inquire(goal: String, shown: String, selected: String?): Reply {
        clear()
        val spec = if (shown.isEmpty()) null else {
            val task = "$goal\nПримеры: $shown"
            val parsed = if (ForgeRepair.validTask(task)) TaskExamples.parse(task) else null
            if (parsed == null || parsed.controlCount != 0 || parsed.count > 11)
                return Reply("Нужны разные входы одного типа и место для отдельной проверки. Дай до 11 пар.")
            parsed
        }
        val repair = selected != null
        val strings = spec is StringExamples.Spec || (spec == null && !ExampleSearch.requested(goal, false, repair))
        if (!ExampleSearch.requested(goal, strings, repair)) return Reply("Тип примеров не совпадает с задачей.")
        fun ask(input: String, reason: String, control: Boolean = false, extra: List<Int> = emptyList()): Reply {
            val query = if (strings) "Что должно получиться из $input? Ответь в кавычках, сохрани пробелы."
                else "Что должно получиться для числа $input?"
            val hint = if (extra.isEmpty()) "" else " Достаточно одного числа. Чтобы проверить и границы, " +
                "можно прислать пары «вход → ответ» через запятую для $input и ещё для " + extra.joinToString(", ") + "."
            val text = "$reason $query$hint"
            draft = Draft(goal, selected, inquiry = Inquiry(shown, input, control, text, extra))
            return Reply(text)
        }
        if (spec == null || spec.count < 2) {
            val input = when {
                strings -> if ((spec as? StringExamples.Spec)?.examples?.firstOrNull()?.input == " Ёж и ёж ")
                    "« ДОМ »" else "« Ёж и ёж »"
                else -> if ((spec as? IntExamples.Spec)?.examples?.firstOrNull()?.input == 0) "3" else "0"
            }
            val hint = when {
                strings -> "Можно прислать пары строк, например « Кот » → «кот»."
                spec != null || !ExampleSearch.requested(goal, true, repair) -> "Можно прислать пары чисел, например 1 → 5, 3 → 9."
                else -> "Пришли две пары чисел или строк в кавычках. Для чисел можно начать с одного ответа."
            }
            return ask(input, hint)
        }
        val result = requireNotNull(ExampleSearch.from(spec, repair, fragments = fragments()))
        val note = result.reviewNote().let { if (it.isEmpty()) "" else "$it " }
        if (result.program != null) {
            val input = when (spec) {
                is IntExamples.Spec -> BoundaryProbe.first(spec.examples).toString()
                is StringExamples.Spec -> {
                    val probe = if (result.composition != null) " -ЛЁН-и_мёд,А.Б- " else " ЛЁН и мёд "
                    (1..12).map { if (it == 1) probe else probe + it }
                        .first { x -> spec.examples.none { it.input == x } }.let { "«$it»" }
                }
            }
            val found = when {
                result.resumedPairs > 0 -> "Двух частей не хватило. Подошла одна связка трёх проверенных фрагментов."
                result.composition != null -> "Подошла одна связка двух проверенных фрагментов."
                else -> "Нашёл один вариант среди проверенных."
            }
            val extra = if (spec is IntExamples.Spec && !repair)
                BoundaryProbe.extra(result, spec.examples, input.toInt()) else emptyList()
            return ask(input, "$note$found Оставлю ответ для отдельной проверки.", true, extra)
        }
        if (result.question != null && spec.count < 11)
            return ask(result.question, "${note}Подходят разные правила. На следующем примере они дают разные ответы.")
        return Reply(note + when (result.decision) {
            ForgeCore.Decision.BUDGET -> "Достигнут предел поиска на телефоне."
            ForgeCore.Decision.EXHAUSTED -> "Ни одно из доступных правил не подошло."
            else -> "Осталось несколько вариантов."
        } + " Опиши действия словами. Сборку не запускал.")
    }

    private fun answerInquiry(previous: Draft, pending: Inquiry, phrase: String, folded: String): Reply? {
        val goal = previous.goal
        val pairs = !pending.control && (StringExamples.rows(phrase) != null || IntExamples.rows(phrase) != null)
        // Все дополнительные ответы остаются в закрытой части задачи.
        // Первая точка обязательна даже при передаче нескольких пар.
        if (pending.control && pending.extraInputs.isNotEmpty() &&
            listOf("→", "->", "=>").any { it in phrase }) {
            val rows = IntExamples.rows(phrase)
            val first = pending.input.toInt()
            if (rows == null || rows.none { it.input == first } ||
                rows.any { it.input != first && it.input !in pending.extraInputs }) {
                return Reply("Нужен ответ для числа $first. Дополнительные пары можно дать только для предложенных входов без повторов.")
            }
            val controls = rows.joinToString(", ") { "${it.input} → ${it.expected}" }
            return confirmControls(previous, pending, controls, rows.size)
        }
        val extra = if (pairs) phrase.removeSuffix(".").trimEnd() else {
            val answer = if (pending.input.startsWith('«')) stringAnswer(phrase) else number(folded)
            if (answer == null) {
                clear()
                return null
            }
            "${pending.input} → $answer"
        }
        if (!pending.control) return inquire(goal,
            listOf(pending.shown, extra).filter { it.isNotEmpty() }.joinToString(", "), previous.selected)
        return confirmControls(previous, pending, extra, 1)
    }

    private fun confirmControls(previous: Draft, pending: Inquiry, extra: String, count: Int): Reply {
        clear()
        val task = "${previous.goal}\nПримеры: ${pending.shown}\nКонтроль: $extra"
        if (!ForgeRepair.validTask(task) || TaskExamples.parse(task)?.controlCount != count)
            return Reply("Не удалось записать отдельный пример. Проверь длину и формат ответа.")
        val checks = if (count == 1) "отдельный пример" else "все отдельные примеры ($count)"
        return Reply("Сверю $checks после компиляции. Перед сборкой проверь порядок действий.", task, previous.selected)
    }

    private fun goal(text: String, selected: String?): Reply {
        if (!ForgeRepair.validTask(text)) return Reply("Слишком длинная задача. Опиши её короче.")
        ForkRequest.review(text, selected != null)?.let { review ->
            clear()
            val chain = review.proposal ?: return Reply(review.message)
            val normalized = chain.steps.joinToString(", затем ") { it.describe() }
            val reply = prepare(normalized, null)
            return reply.copy(message = review.message + " " + reply.message)
        }
        return prepare(text, selected)
    }

    private fun prepare(text: String, selected: String?): Reply {
        val label = text.substringBefore(':').trim()
        val repair = selected != null
        val pairs = text.substringAfter(':', "").trim().removeSuffix(".").trimEnd()
        if (ExampleSearch.requested(label, repair = repair) && !TaskExamples.marked(text))
            return inquire(label, pairs, selected)
        val spec = TaskExamples.parse(text)
        if (spec != null && spec.controlCount == 0 && ExampleSearch.requested(spec.goal, repair = repair))
            return inquire(spec.goal, pairs, selected)
        // Готовую ручную постановку по-прежнему проверит ForgeAdmission.
        if (TaskExamples.marked(text)) {
            clear()
            if (!repair && spec is IntExamples.Spec) {
                TestStrength.conflict(spec.goal, spec.examples)?.let { return Reply(it) }
            }
            return Reply("Проверю указанные примеры перед подтверждением.", text, selected)
        }
        if (IntChain.tooLong(text))
            return Reply("В одной цепочке можно проверить до ${IntChain.limit} действий. Пришли первую часть задачи.")
        val sample = if (!repair && KotlinModule.requested(text)) {
            KotlinModule.examples(text) ?: run {
                clear()
                return Reply(KotlinModule.LIMIT)
            }
        } else FirstDraft.preset(text) ?: when {
            !repair || draft?.stagedFile == true -> FunctionGraph.parse(text)?.examples() ?: IntChain.longExamples(text)
            else -> null
        }
        if (sample != null) {
            val held = sample.held
            val shown = if (repair) sample.shown else FirstDraft.strongerExamples(text, sample)
            val task = "$text\nПримеры: $shown\nКонтроль: $held"
            if (ForgeRepair.validTask(task) && TaskExamples.parse(task)?.controlCount == 1) {
                clear()
                val note = if (shown != sample.shown) " Добавил пример, который отличает ещё один вариант расчёта." else ""
                return Reply("Проверю $shown.$note Отдельно проверю $held. Примеры составлены по моему разбору задачи. " +
                    "Проверь, верно ли я понял условие.", task, selected)
            }
        }
        return ask(Draft(text, selected, kind(text)))
    }

    // Вопрос о примере живёт столько же, сколько диалог. Проект не наследует
    // выбранный для ремонта файл и никогда не создаёт исполняемый заказ.
    private fun project(goal: String, example: String? = null): Reply {
        if (example == null && ApplicationPlan.needsPurpose(goal)) {
            draft = Draft(goal, null, application = true)
            val question = when (ApplicationPlan.targetOf(goal)) {
                ApplicationPlan.Target.ANDROID -> "Что должна делать программа на Android?"
                ApplicationPlan.Target.DESKTOP -> "Что должна делать программа на компьютере?"
                ApplicationPlan.Target.BOTH -> "Что должна делать программа на телефоне и компьютере?"
                ApplicationPlan.Target.OPEN -> "Что должна делать программа и где ты хочешь её запускать?"
            }
            return Reply("$question Например, вести учёт расходов без интернета.")
        }
        val plan = ApplicationPlan.design(goal, example, ProjectWords())
        draft = if (plan.proposed == null && plan.example == null)
            Draft(plan.goal, null, application = true, review = plan.review) else null
        val project = ExpenseProject.from(plan)
        val order = SequenceReview.plan(plan)?.let { "\n" + it }.orEmpty()
        return Reply(plan.describe() + order + (project?.let { "\n\n" + it.summary } ?: ""), project = project,
            stockExample = plan.stockExample)
    }

    /** Начало уже распознано ChatTaskPlan. Постороннюю реплику возвращаем обычному чату. */
    fun receive(text: String, build: Boolean, projectTurn: ProjectTurn = ProjectTurn.NONE): Reply? {
        dropWatch()
        val phrase = text.trim()
        val previous = draft
        if (build && previous?.stopped != null) clear()
        if (build && projectTurn == ProjectTurn.START) return project(phrase)
        if (build) {
            if (previous?.application == true) clear()
            return goal(phrase, previous?.takeIf { it.goal.isEmpty() }?.selected)
        }
        if (previous == null) return null
        val folded = TextFold.fold(phrase).trimEnd('.', '!')
        if (previous.application) {
            clear()
            if (folded in setOf("отмена", "отмени", "стоп", "передумал", "передумала", "не надо", "нет"))
                return Reply("Оставил проект. Сборку не запускал.")
            if (projectTurn != ProjectTurn.DETAIL || previous.goal.length + phrase.length + 1 > 1600)
                return null
            previous.review?.answer(phrase)?.let { sample ->
                if (previous.goal.length + sample.length + 1 > 1600) return null
                return project(previous.goal, sample)
            }
            val needsPurpose = ApplicationPlan.needsPurpose(previous.goal)
            if (ApplicationPlan.platformOnly(phrase)) {
                if (!needsPurpose || ApplicationPlan.targetOf(previous.goal) != ApplicationPlan.Target.OPEN) return null
                return project(previous.goal + " " + phrase)
            }
            return when {
                folded.startsWith("для ") || folded.startsWith("чтобы ") ||
                    (needsPurpose && purpose.containsMatchIn(folded)) ->
                    project(previous.goal + " " + phrase)
                folded.startsWith("например") || folded.startsWith("если ") || "→" in phrase || "->" in phrase ->
                    project(previous.goal, phrase)
                else -> null
            }
        }
        // Слова в кавычках принадлежат примеру, даже если внутри «отмена».
        if (phrase.startsWith('«') || phrase.startsWith('"')) {
            previous.stopped?.let { return answerAfterStop(previous, it, phrase, folded) }
            previous.question?.let { return answerStage(previous, it, phrase, folded) }
            previous.inquiry?.let { return answerInquiry(previous, it, phrase, folded) }
        }
        val words = Regex("""\p{L}+""").findAll(folded).map { it.value }.toList()
        val forms = words.flatMap { listOf(it) + LemmaHolder.loaded?.lemmas(it).orEmpty() }.toSet()
        if (words.any { it in setOf("отмена", "отмени", "передумал", "передумала", "стоп", "отбой") } ||
            ("не" in words && forms.any { it in setOf("надо", "нужно", "нужна", "хочу", "стоит", "будем") })) {
            clear()
            if (previous.stopped != null) return Reply("Оставил задачу. Повторный ремонт не запускал.")
            return Reply("Оставил задачу. Сборку не запускал.")
        }
        previous.stopped?.let {
            if (folded == "нет") { clear(); return Reply("Оставил задачу. Повторный ремонт не запускал.") }
            return answerAfterStop(previous, it, phrase, folded)
        }
        previous.question?.let { return answerStage(previous, it, phrase, folded) }
        if (folded in setOf("да", "нет", "ага", "ладно")) return if (folded == "нет") askGoal(previous.selected, previous.stagedFile)
            else if (previous.goal.isEmpty()) askGoal(previous.selected, previous.stagedFile)
            else previous.inquiry?.let { Reply(it.question) } ?: ask(previous)
        if (words.firstOrNull() in setOf("нет", "лучше", "вместо", "точнее", "поправка") ||
            folded.startsWith("я имел в виду") || folded.startsWith("я имела в виду")) {
            val correction = phrase.substringAfter(',').trim()
            return if (correction.length > 3 && kind(correction) != null) goal(correction, previous.selected)
                else askGoal(previous.selected, previous.stagedFile)
        }
        if (previous.selected != null && ExampleSearch.requested(phrase.substringBefore(':'), repair = true))
            return goal(phrase, previous.selected)
        if (forms.any { it in setOf("поправить", "заново", "изменить", "переиначить") } && words.size <= 4)
            return askGoal(previous.selected, previous.stagedFile)
        if (previous.goal.isEmpty()) return goal(phrase, previous.selected)
        previous.inquiry?.let { return answerInquiry(previous, it, phrase, folded) }
        if (previous.numbers == null) {
            val type = kind(phrase)
            if (type != null) return ask(previous.copy(numbers = type))
        } else {
            val answer = if (previous.numbers) number(folded)
                else stringAnswer(text)
            if (answer != null) {
                val shown = previous.example ?: return ask(previous.copy(
                    example = if (previous.numbers) "3 → $answer" else "« Ёж » → $answer"))
                val control = if (previous.numbers) "-7 → $answer" else "« ЛЁН » → $answer"
                val task = "${previous.goal}\nПримеры: $shown\nКонтроль: $control"
                if (!ForgeRepair.validTask(task) || TaskExamples.parse(task)?.controlCount != 1)
                    return Reply("Не удалось записать примеры. Попробуем описать задачу короче?")
                clear()
                return Reply("Проверю оба примера. Для запуска нужно отдельное подтверждение.", task, previous.selected)
            }
        }
        clear()
        return null
    }

    private fun number(text: String): String? {
        val raw = text.replace('−', '-').replace(Regex("""минус\s+"""), "-")
        val match = Regex("""(?:(?:будет|получится|это|должно|получиться|выйдет|значит|ну|ответ)[ ,]+)*(-?\d+)""")
            .matchEntire(raw) ?: return null
        return match.groupValues[1].toIntOrNull()?.toString()
    }

    private fun stringAnswer(raw: String): String? {
        val value = raw.trim()
        val inner = when {
            value.startsWith('«') && value.endsWith('»') -> value.drop(1).dropLast(1)
            value.length >= 2 && value.startsWith('"') && value.endsWith('"') -> value.drop(1).dropLast(1)
            value.equals("пустая строка", true) -> ""
            value.isNotEmpty() && value.all { it.isLetterOrDigit() || it == '_' } -> value
            else -> return null
        }
        if (inner.length > 80 || inner.any { it in "«»\\\r\n" }) return null
        return "«$inner»"
    }

    private fun kind(text: String): Boolean? {
        val forms = Regex("""\p{L}+""").findAll(TextFold.fold(text)).take(24).map { it.value }.toList()
        val semantic = SemanticFeatures.available()
        val words = semantic?.words(forms).orEmpty()
        val lemmas = forms.flatMap { listOf(it) + LemmaHolder.loaded?.lemmas(it).orEmpty() }.toSet()
        fun topic(concepts: List<String>, stems: List<String>): Boolean {
            if (lemmas.any { word -> word in concepts || stems.any { word.startsWith(it) } }) return true
            val goals = semantic?.words(concepts) ?: return false
            // Порог темы из ChatTaskPlan. При пересечении спрашиваем, какая нужна проверка.
            return words.any { it.noun && semantic.matches(it, goals, 0.60) }
        }
        val integer = topic(listOf("число", "целое", "цифра"), listOf("числ", "удво", "удваива"))
        val string = topic(listOf("строка", "текст", "слово", "буква"), listOf("строк", "текст", "букв", "пробел", "регистр"))
        return integer.takeIf { integer != string }
    }
}

/** Словари уже загружены приложением. В автономном диалоге без векторов
 * и морфологии по-прежнему доступны числа из общей таблицы. */
internal class ProjectWords(
    private val dictionary: LemmaDictionary? = LemmaHolder.loaded,
    private val semantic: SemanticFeatures? = SemanticFeatures.available(),
) : ExampleFields.Words {
    override fun number(word: String) = RiskTrigger.wordNumber(word)

    override fun pastVerb(word: String): String? {
        // «Спишут» и «списали» различаются. Только однозначное прошедшее время.
        val analysis = dictionary?.analyze(word) ?: return null
        if (analysis.any { "past" !in it.tags || it.partOfSpeech != "VERB" }) return null
        return analysis.map { it.lemma }.distinct().singleOrNull()
    }

    override fun near(word: String, roots: Set<String>): Boolean {
        val token = semantic?.words(listOf(word))?.singleOrNull() ?: return false
        // Порог взят из отбора тем ChatTaskPlan. Здесь он влияет только на вопрос.
        return semantic.matches(token, semantic.words(roots), 0.60)
    }
}
