package com.uroboros.will.forge

import com.uroboros.safety.SafetyZone
import com.uroboros.safety.SafetyZoneSource
import com.uroboros.will.CompileResult
import com.uroboros.will.tasks.ChatTaskPlan
import com.uroboros.will.tasks.ForgeTask
import com.uroboros.will.tasks.ForgeDialogue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipInputStream

class ForgeBuildTest {
    @get:Rule val folder = TemporaryFolder()
    private val id = ForgeAdmission.TASK_ORDER
    private val root = listOf(File("."), File("..")).first { File(it, "CHECKLIST.md").isFile }
    private val assets = mapOf(
        "revision" to "a".repeat(40),
        "CHECKLIST.md" to File(root, "CHECKLIST.md").readText(),
        "$id.md" to File(root, "docs/orders/$id.md").readText(),
        "audit.map" to """"util/TextFold.kt":"L1",""",
    )
    private val task = "В Кузнице напиши функцию Kotlin doubleIt, удваивающую число"
    private val good = "fun doubleIt(n: Int) = n * 2"
    private val bad = "fun doubleIt(n: Int) = x * 2"
    private val diagnostic = "/private/one.kt:1:24: error: unresolved reference: x"
    private val input get() = ForgeAdmission.read(id, null, task, assets::getValue)

    @Test fun onlyConfirmedNaturalRequests() {
        for (request in listOf(task, "Создай в Кузнице класс Counter", "Кузница, реализуй функцию поиска")) {
            assertTrue(request, ChatTaskPlan.forgeBuildRequest(request))
            assertTrue(ChatTaskPlan.needsForgeConfirmation(request))
        }
        for (text in listOf("Не напиши в Кузнице код", "Напиши код", "Собери заказ forge-core",
            "Что за функция в Кузнице?", "«$task»", "Объясни, как Кузница пишет код", "Напиши обзор про код Кузницы")) {
            assertFalse(text, ChatTaskPlan.forgeBuildRequest(text))
        }
        assertThrows(IllegalArgumentException::class.java) { ForgeAdmission.read(id, assets::getValue) }
        assertThrows(IllegalArgumentException::class.java) { ForgeAdmission.read(id, bad, task, assets::getValue) }
        assertThrows(IllegalArgumentException::class.java) { ForgeAdmission.read("forge-core", null, task, assets::getValue) }
        for (text in listOf(" ", "я".repeat(801)))
            assertThrows(IllegalArgumentException::class.java) { ForgeAdmission.read(id, null, text, assets::getValue) }
        assertEquals("", input.initialDraft)
        assertFalse(input.designMd.contains(task))
    }

    @Test fun taskToSecondCompileAndPrivateArchive() = runBlocking {
        val events = mutableListOf<String>()
        val wiring = ForgeWiring({ code ->
            events.add("compile")
            if (code == bad) CompileResult.CompileFailure("", diagnostic, 1)
            else { assertEquals(good, code); CompileResult.Success("") }
        }, { system, request ->
            when (system) {
                ForgeRepair.CREATE -> {
                    assertEquals(task, request)
                    events.add("create")
                    "```kotlin\n$bad\n```"
                }
                ForgeRepair.FIX -> {
                    assertTrue(request.contains(task) && request.contains(bad))
                    assertTrue(request.contains("1:24 unresolved") && !request.contains("/private"))
                    events.add("fix")
                    good
                }
                else -> error("unknown prompt")
            }
        }).apply {
            newStudy = { error("study") }
            observeRepair = { _, _ -> error("prototype") }
        }
        val zone = object : SafetyZoneSource { override val zone = MutableStateFlow(SafetyZone.COMFORT) }
        val runner = ForgeTask(this, zone, { true }, assets::getValue) { r, cool, observe ->
            wiring.runArchived(folder.root, r, cool, observe)
        }
        val confirmed = runner.prepare(id, task = task)
        assertFalse(runner.start(confirmed, task = task + " x"))
        assertTrue(events.isEmpty())
        assertTrue(runner.start(confirmed, task = task))
        val end = withTimeout(5000) { runner.observation.first { it.phase != ForgeTask.Phase.RUNNING } }
        assertEquals(ForgeTask.Phase.FINISHED, end.phase)
        assertEquals(listOf("create", "compile", "fix", "compile"), events)
        assertEquals(listOf("build", "behavior"), end.pending)
        val entry = ForgeArchive.history(folder.root).single()
        assertEquals(task, File(entry.dir, "task.txt").readText())
        assertEquals(bad, File(entry.dir, "draft-1.kt").readText())
        assertEquals(good, File(entry.dir, "final.kt").readText())
        ZipInputStream(entry.exportZip().inputStream()).use {
            assertEquals("report.json", it.nextEntry.name)
            val receipt = JSONObject(it.readBytes().decodeToString())
            assertEquals("MODEL", receipt.getString("finalOrigin"))
            assertEquals(2, receipt.getInt("lastTested"))
            assertTrue(receipt.isNull("behavior"))
            assertFalse(receipt.toString().contains(task))
            assertEquals("final.kt", it.nextEntry.name)
            assertEquals(good, it.readBytes().decodeToString())
            assertNull(it.nextEntry)
        }
    }

    private suspend fun trial(first: String?, next: String? = null, log: String? = diagnostic,
        allowed: Int = 10, refuse: Boolean = false): ForgeRun.ForgeReport {
        var calls = 0
        var checks = 0
        return ForgeRun.run(input.designMd, input.auditMapJson, emptyList(), "", {
            if (refuse) throw ForgeRun.CompilerRefusal("Termux")
            log
        }, beforeCompile = { ++checks <= allowed }, stagedOrder = true, task = task,
            author = { _, _ -> when (++calls) { 1 -> first; 2 -> next; else -> error("third call") } })
    }

    @Test fun malformedOrMissingResponsesAndThermalStops() = runBlocking {
        for (text in listOf(null, "объяснение", "fun f() = TODO()", "Вот код:\n$good", "```\n$good")) {
            val r = trial(text)
            assertEquals(ForgeRun.Stop.GENERATION, r.stop)
            assertEquals(0, r.attempts)
        }
        assertEquals(ForgeRun.Stop.SIZE, trial("a".repeat(6001)).stop)
        for (limit in 0..3) {
            val r = trial(bad, good, allowed = limit)
            assertEquals(ForgeRun.Stop.COOLING, r.stop)
            assertEquals(if (limit < 2) 0 else 1, r.attempts)
        }
        assertEquals(ForgeRun.Stop.COMPILER, trial(good, refuse = true).stop)
        assertEquals(ForgeRun.Stop.NO_DIAGNOSTICS, trial(bad, log = "unreadable").stop)
    }

    @Test fun honestStopAndBudget() = runBlocking {
        for (failed in listOf(null, bad, "fun other() = 0", "проза")) {
            val r = trial(bad, failed)
            assertEquals(ForgeRun.Stop.REPAIR_STOPPED, r.stop)
            assertEquals(bad, r.draft)
            assertEquals(1, r.attempts)
        }
        val long = bad + "\n//" + "x".repeat(5950)
        assertEquals(ForgeRun.Stop.REPAIR_STOPPED, trial(long, good).stop)
        val failed = trial(bad, good)
        assertEquals(ForgeRun.Stop.LIMIT, failed.stop)
        assertEquals(2, failed.attempts)
        assertEquals(good, failed.draft)
        val accepted = trial(good, log = null)
        assertTrue(accepted.compiled)
        assertEquals(1, accepted.attempts)
    }
    @Test fun dialogueStartsInAgentChatOnlyForDirectCodingRequests() {
        for (request in listOf("Напиши функцию, которая удваивает число",
            "Пожалуйста, создай функцию перевода текста в нижний регистр",
            "Запили функцию, которая убирает пробелы по краям",
            "Мне нужна функция удвоения числа", "Сделай программу, которая удваивает число")) {
            assertTrue(request, ChatTaskPlan.forgeBuildRequest(request))
            assertTrue(ChatTaskPlan.needsForgeConfirmation(request))
        }
        for (request in listOf("Объясни функцию удвоения", "«Напиши функцию, которая удваивает число»",
            "Не пиши функцию удвоения", "Напиши мне про функцию", "Сделай программу тренировок",
            "Он попросил написать функцию", "Напиши код", "Что делает функция?", "Удвой число")) {
            assertFalse(request, ChatTaskPlan.forgeBuildRequest(request))
        }
    }

    @Test fun dialogueUsesExistingChecksAndHidesTheHoldout() = runBlocking {
        val chat = ForgeDialogue()
        val request = "Напиши функцию, которая удваивает число"
        val first = chat.receive(request, ChatTaskPlan.forgeBuildRequest(request))!!
        assertTrue(first.message.contains("3 → 6"))
        assertNotNull(first.task)
        assertNull(chat.receive("да", false))
        val ready = first
        assertFalse(chat.active)
        assertNull(chat.receive("−14", false))
        val input = ForgeAdmission.read(id, null, ready.task, assets::getValue)
        assertEquals(2, input.exampleCount)
        assertEquals(1, input.controlCount)
        val prompts = mutableListOf<String>()
        suspend fun run(code: String) = ForgeRun.run(input.designMd, input.auditMapJson,
            emptyList(), "", { null }, stagedOrder = true, task = ready.task,
            author = { _, prompt -> prompts.add(prompt); code })
        val wrong = run("fun f(n: Int) = n * 2 + n * (n - 3)")
        assertEquals(ForgeRun.Stop.SAMPLES, wrong.stop)
        assertEquals(1, prompts.size)
        val passed = run(good)
        assertEquals(1, passed.controlMatches)
        assertNull(passed.stop)
        assertTrue(prompts.all { "3 → 6" in it && "-14" !in it && "Контроль" !in it })
        val observation = ForgeTask.Observation(phase = ForgeTask.Phase.FINISHED, report = passed)
        assertTrue(observation.chatStatus().contains("отдельной проверкой"))
        assertFalse(observation.chatStatus().contains("-14"))
    }

    @Test fun repairAndCorrectionKeepOnlyThePickedFile() {
        val chat = ForgeDialogue()
        chat.askGoal("content://chosen")
        assertNull(chat.receive("Сделай что-нибудь с текстом", false)!!.task)
        val ready = chat.receive("Нет, убери пробелы по краям строки", false)!!
        assertEquals("content://chosen", ready.selected)
        val spec = TaskExamples.parse(ready.task!!)!!
        assertTrue("что-нибудь" !in spec.goal && "ЛЁН" !in spec.prompt)
        for (hidden in listOf(false, true)) {
            assertEquals(if (hidden) 1 else 2, spec.check("fun f(s: String) = s.trim()", hidden)?.matched)
        }
    }

    @Test fun dialogueAsksWhenMeaningIsUnclearAndStopsOnChangeOfSubject() {
        val chat = ForgeDialogue()
        assertTrue(chat.receive("Создай функцию пересчёта", true)!!.message.contains("числом или с текстом"))
        assertNull(chat.receive("число", false)!!.task)
        assertNull(chat.receive("5", false)!!.task)
        val ready = chat.receive("Получится минус 5.", false)!!
        assertTrue("3 → 5" in ready.task!! && "-7 → -5" in ready.task!!)
        chat.receive("Напиши функцию, которая не удваивает число", true)
        assertNull(chat.receive("6", false)!!.task)
        assertNull(chat.receive("отмена", false)!!.task)
        assertFalse(chat.active)
        chat.receive("Напиши функцию пересчёта", true)
        assertNull(chat.receive("Как дела?", false))
        assertFalse(chat.active)
        chat.askGoal("content://chosen")
        chat.clear()
        assertNull(chat.receive("да", false))
        assertNull(chat.receive("6", false))
    }

    @Test fun conversationalWishesCanSupplyChecksWithoutAskingForCommands() {
        for ((request, code) in listOf(
            "Мне бы такую функцию, чтобы удваивала число" to good,
            "Хочу, чтобы функция убирала пробелы по краям" to "fun f(s: String) = s.trim()",
            "Нужна функция перевода текста в нижний регистр" to "fun f(s: String) = s.lowercase()",
            "Мне нужна функция перевода текста в верхний регистр" to "fun f(s: String) = s.uppercase()",
        )) {
            val chat = ForgeDialogue()
            val ready = chat.receive(request, ChatTaskPlan.forgeBuildRequest(request))!!
            val spec = TaskExamples.parse(ready.task!!)!!
            assertFalse(chat.active)
            assertEquals(spec.count, spec.check(code, false)?.matched)
            assertEquals(1, spec.check(code, true)?.matched)
            assertFalse(spec.prompt.contains("Контроль"))
        }
        val chat = ForgeDialogue()
        val qualified = "Мне бы функцию, которая удваивает только положительные числа"
        assertNull(chat.receive(qualified, true)!!.task)
        assertNull(chat.receive("Пожалуй, больше не надо", false)!!.task)
        assertFalse(chat.active)
    }

    @Test fun clearTasksCompileLocallyAndKeepTheirOriginOnExport() = runBlocking {
        for (request in listOf(
            "Мне бы такую функцию, чтобы удваивала число",
            "Хочу, чтобы функция убирала пробелы по краям",
            "Напиши функцию перевода текста в нижний регистр",
            "Нужна функция перевода текста в верхний регистр",
            "Напиши функцию, которая убирает пробелы по краям и переводит текст в нижний регистр",
            "Напиши функцию, которая переводит текст в верхний регистр и убирает пробелы по краям",
        )) {
            val chat = ForgeDialogue()
            val ready = chat.receive(request, ChatTaskPlan.forgeBuildRequest(request))
            val prepared = ForgeAdmission.read(id, null, requireNotNull(ready?.task) { request }, assets::getValue)
            assertTrue(request, prepared.localFirst)
            val compiled = mutableListOf<String>()
            val wiring = ForgeWiring({ code ->
                compiled.add(code)
                CompileResult.Success("")
            }, { _, _ -> error("лишний вызов модели") })
            val dir = folder.newFolder()
            val result = wiring.runArchived(dir, prepared, { true }) {}
            assertNull(result.stop)
            assertEquals(1, result.attempts)
            assertEquals(compiled.single(), result.draft)
            assertEquals(prepared.exampleCount, result.exampleMatches)
            assertEquals(1, result.controlMatches)
            assertTrue(result.samples.any { "без запроса модели" in it })
            val archive = ForgeArchive.history(dir).single()
            ZipInputStream(archive.exportZip().inputStream()).use {
                assertEquals("report.json", it.nextEntry.name)
                val receipt = JSONObject(it.readBytes().decodeToString())
                assertEquals("CORE", receipt.getString("finalOrigin"))
            }
            File(archive.dir, "task.txt").appendText(" изменение")
            assertThrows(IllegalStateException::class.java) { archive.exportZip() }
        }
    }

    @Test fun hiddenAnswerNeverSelectsTheLocalCandidateAndCoolingStillStopsIt() = runBlocking {
        val phrase = "Напиши функцию, которая удваивает число"
        val task = requireNotNull(ForgeDialogue().receive(phrase, true)?.task)
        val changed = task.replace("-14", "-15")
        val prepared = ForgeAdmission.read(id, null, changed, assets::getValue)
        assertEquals(FirstDraft.create(TaskExamples.parse(task)!!), FirstDraft.create(prepared.spec!!))
        var calls = 0
        val wiring = ForgeWiring({ calls++; CompileResult.Success("") }, { _, _ -> error("модель") })
        val cold = wiring.runArchived(folder.newFolder(), prepared, { false }) {}
        assertEquals(ForgeRun.Stop.COOLING, cold.stop)
        assertEquals(0, calls)
        val mismatch = wiring.runArchived(folder.newFolder(), prepared, { true }) {}
        assertEquals(1, calls)
        assertEquals(ForgeRun.Stop.SAMPLES, mismatch.stop)
        assertEquals(0, mismatch.controlMatches)
        assertNull(FirstDraft.create(TaskExamples.parse(task.replace("3 → 6", "3 → 7"))!!))
        assertNull(FirstDraft.create(TaskExamples.parse(task.substringBefore("Контроль:"))!!))
        for (other in listOf("не удваивает число", "удваивает число дважды", "удваивает только положительные числа",
            "меняет нижний регистр на верхний", "убирает все пробелы по краям и внутри")) {
            assertNull(other, FirstDraft.preset(other))
        }
    }

    @Test fun composedRequestKeepsOrderThroughConfirmationAndArchive() = runBlocking {
        val requests = listOf(
            "Напиши функцию, которая удваивает число и прибавляет 3" to "3 → 9, 0 → 3",
            "Хочу, чтобы функция прибавляла к числу три, затем удваивала результат" to "3 → 12, 0 → 6",
            "Нужна функция, которая сначала прибавляет к числу 5, потом умножает на 2 и ограничивает результат от 0 до 100" to
                "3 → 16, 0 → 10, -1000 → 0, 1000 → 100",
        )
        for ((request, examples) in requests) {
            val chat = ForgeDialogue()
            val ready = chat.receive(request, ChatTaskPlan.forgeBuildRequest(request))
            val task = requireNotNull(ready?.task) { request }
            assertTrue(task, "Примеры: $examples\n" in task)
            val prepared = ForgeAdmission.read(id, null, task, assets::getValue)
            assertTrue(prepared.localFirst)
            if (request == requests.last().first)
                assertEquals("прибавить 5 → умножить на 2 → ограничить от 0 до 100", prepared.localSteps)
            val wiring = ForgeWiring({ CompileResult.Success("") }, { _, _ -> error("лишний вызов модели") })
            val dir = folder.newFolder()
            val result = wiring.runArchived(dir, prepared, { true }) {}
            assertNull(result.stop)
            assertEquals(1, result.attempts)
            assertEquals(prepared.exampleCount, result.exampleMatches)
            assertEquals(1, result.controlMatches)
            ZipInputStream(ForgeArchive.history(dir).single().exportZip().inputStream()).use {
                assertEquals("report.json", it.nextEntry.name)
                assertEquals("CORE", JSONObject(it.readBytes().decodeToString()).getString("finalOrigin"))
            }
        }
    }

    @Test fun composedCodeUsesOpenExamplesButNeverChoosesByHiddenAnswer() = runBlocking {
        val goal = "Умножь число на 3, а затем вычти 2"
        val open = "$goal\nПримеры: 4 → 10, 5 → 13"
        val task = "$open\nКонтроль: 7 → 19"
        val wrong = task.replace("19", "20")
        fun code(text: String) = FirstDraft.create(requireNotNull(TaskExamples.parse(text)))
        assertNotNull(code(task))
        assertEquals(code(task), code(wrong))
        assertNull(code(open))
        assertNull(code(task.replace("13", "14")))
        assertNull(code(task.replace(", 5 → 13", "")))
        val input = ForgeAdmission.read(id, null, wrong, assets::getValue)
        val wiring = ForgeWiring({ CompileResult.Success("") }, { _, _ -> error("контроль утёк в ремонт") })
        val result = wiring.runArchived(folder.newFolder(), input, { true }) {}
        assertEquals(ForgeRun.Stop.SAMPLES, result.stop)
        assertEquals(2, result.exampleMatches)
        assertEquals(0, result.controlMatches)
    }

    @Test fun chainRejectsMissingStepsExtraConditionsAndAmbiguousReferences() {
        for (phrase in listOf(
            "удвой число или прибавь 3", "удвой число, потом не прибавляй три",
            "удвой число и прибавь три только для положительных", "удвой число и прибавь к исходному числу 3",
            "удвой число и прибавь 1,5", "удвой число, прибавь 3 и", "удвой число и прибавь 1000",
            "удвой число и прибавь 2; print(0)", "умножь число на 2 и ограничь от 10 до 1",
            "удвой число и прибавь 1 и прибавь 2 и прибавь 3 и прибавь 4",
            "удвой число и переведи текст в нижний регистр", "из 10 вычти число и удвой",
        )) assertNull(phrase, FirstDraft.preset(phrase))
        val chat = ForgeDialogue()
        val reply = chat.receive("Напиши функцию, которая удваивает число и прибавляет 3 только по пятницам", true)
        assertNull(reply?.task)
        assertTrue(chat.active)
    }

    @Test fun chainHandlesSignsPrecedenceAndIntBounds() {
        val plan = requireNotNull(IntChain.parse("Вычти из числа −3, умножь на -2, вычти 4 и ограничь от -10 до 10"))
        val cases = listOf(-7 to 4, 0 to -10, -100 to 10, 100 to -10)
        assertEquals(4, IntExamples.check(plan.code, cases.map { IntExamples.Case(it.first, it.second) })?.matched)
        val first = requireNotNull(IntChain.parse("Ограничь число от 0 до 100 и удвой его"))
        val last = requireNotNull(IntChain.parse("Удвой число и ограничь результат от 0 до 100"))
        assertEquals(1, IntExamples.check(first.code, listOf(IntExamples.Case(150, 200)))?.matched)
        assertEquals(1, IntExamples.check(last.code, listOf(IntExamples.Case(150, 100)))?.matched)
        val wrap = requireNotNull(IntChain.parse("Прибавь к числу один и удвой"))
        assertEquals(1, IntExamples.check(wrap.code, listOf(IntExamples.Case(Int.MAX_VALUE, 0)))?.matched)
    }

    @Test fun allOrdersOfFourSampleOperationsMatchSeparateCalculations() {
        val actions = listOf("прибавляет 5", "вычитает 3", "умножает на -2", "ограничивает от -4 до 8")
        val inputs = listOf(Int.MIN_VALUE, -1000, -8, -4, -1, 0, 1, 7, 8, 30, 1000, Int.MAX_VALUE)
        var orders = listOf(emptyList<Int>())
        var tested = 0
        repeat(4) {
            orders = orders.flatMap { prefix -> actions.indices.map { prefix + it } }
            if (it == 0) return@repeat
            for (order in orders) {
                val goal = "Напиши функцию, которая " + order.joinToString(", затем ") { actions[it] }
                val sample = requireNotNull(FirstDraft.preset(goal)) { goal }
                val task = "$goal\nПримеры: ${sample.shown}\nКонтроль: ${sample.held}"
                val code = requireNotNull(FirstDraft.create(requireNotNull(TaskExamples.parse(task)))) { goal }
                val cases = inputs.map { x ->
                    IntExamples.Case(x, order.fold(x) { n, i ->
                        when (i) {
                            0 -> n + 5
                            1 -> n - 3
                            2 -> -n * 2
                            else -> minOf(8, maxOf(-4, n))
                        }
                    })
                }
                assertEquals(goal, inputs.size, IntExamples.check(code, cases)?.matched)
                tested++
            }
        }
        assertEquals(336, tested)
    }

    @Test fun meetingAsksForADifferenceThenKeepsTheNextAnswerPrivate() = runBlocking {
        val chat = ForgeDialogue()
        val phrase = "Напиши функцию по примерам: 1 → 5, 3 → 9"
        val question = requireNotNull(chat.receive(phrase, ChatTaskPlan.forgeBuildRequest(phrase)))
        assertNull(question.task)
        assertTrue(question.message, "-10" in question.message)
        assertEquals(question, chat.receive("да", false))
        val control = requireNotNull(chat.receive("минус 17", false))
        assertTrue(control.message, "-7" in control.message)
        val task = requireNotNull(chat.receive("-11", false)?.task)
        assertFalse(chat.active)
        val input = ForgeAdmission.read(id, null, task, assets::getValue)
        assertEquals("умножить на 2 → прибавить 3", input.localSteps)
        assertTrue("-10 → -17" in input.spec!!.prompt && "-11" !in input.spec!!.prompt)
        val dir = folder.newFolder()
        val wiring = ForgeWiring({ CompileResult.Success("") }, { _, _ -> error("лишний вызов модели") })
        val result = wiring.runArchived(dir, input, { true }) {}
        assertNull(result.stop)
        assertEquals(1, result.attempts)
        assertEquals(3, result.exampleMatches)
        assertEquals(1, result.controlMatches)
        ZipInputStream(ForgeArchive.history(dir).single().exportZip().inputStream()).use {
            assertEquals("report.json", it.nextEntry.name)
            assertEquals("CORE", JSONObject(it.readBytes().decodeToString()).getString("finalOrigin"))
        }
        val wrong = ForgeAdmission.read(id, null, task.replace("-11", "42"), assets::getValue)
        assertEquals(input.localSteps, wrong.localSteps)
        val failed = wiring.runArchived(folder.newFolder(), wrong, { true }) {}
        assertEquals(ForgeRun.Stop.SAMPLES, failed.stop)
        assertEquals(1, failed.attempts)
    }

    @Test fun meetingAcceptsASeparateReplyAndDoesNotUseTheHoldoutToBreakATie() {
        val chat = ForgeDialogue()
        val goal = "Нужна функция по примерам"
        assertNull(chat.receive(goal, ChatTaskPlan.forgeBuildRequest(goal))!!.task)
        assertTrue("-10" in chat.receive("1 → 5, 3 → 9", false)!!.message)
        assertNull(chat.receive("0", false)!!.task)
        val task = requireNotNull(chat.receive("0", false)?.task)
        val steps = ForgeAdmission.read(id, null, task, assets::getValue).localSteps
        assertEquals("умножить на 2 → прибавить 3 → ограничить от 0 до 100", steps)
        val tied = "$goal\nПримеры: 1 → 5, 3 → 9\nКонтроль: -10 → -17"
        assertNull(FirstDraft.create(TaskExamples.parse(tied)!!))
        assertThrows(IllegalArgumentException::class.java) { ForgeAdmission.read(id, null, tied, assets::getValue) }
        val qualified = task.replace(goal, "$goal только для чётных")
        assertNull(FirstDraft.create(TaskExamples.parse(qualified)!!))
        chat.receive(goal, true)
        chat.receive("отмена", false)
        assertFalse(chat.active)
        assertNull(chat.receive("42", false))
    }

    @Test fun textMeetingAsksBeforeUsingASeparateControlAndExportsOnlyVerifiedCode() = runBlocking {
        val chat = ForgeDialogue()
        val phrase = "Напиши функцию по примерам: « ЁЖ » → «еж», «ДОМ» → «дом»"
        val first = requireNotNull(chat.receive(phrase, ChatTaskPlan.forgeBuildRequest(phrase)))
        assertNull(first.task)
        assertTrue(first.message, "« Ёж и ёж »" in first.message)
        val check = requireNotNull(chat.receive("еж_и_еж", false))
        assertTrue(check.message, "« ЛЁН и мёд »" in check.message)
        val task = requireNotNull(chat.receive("«лен_и_мед»", false)?.task)
        val input = ForgeAdmission.read(id, null, task, assets::getValue)
        assertTrue(input.localFirst)
        assertTrue("подчёркивания" in input.localSteps!!)
        assertFalse("лен_и_мед" in input.spec!!.prompt)
        val wiring = ForgeWiring({ CompileResult.Success("") }, { _, _ -> error("лишний вызов модели") })
        val dir = folder.newFolder()
        val report = wiring.runArchived(dir, input, { true }) {}
        assertNull(report.stop)
        assertEquals(1, report.attempts)
        assertEquals(3, report.exampleMatches)
        assertEquals(1, report.controlMatches)
        assertEquals("елка_и_лед", StringExamples.parse(report.draft)!!(" Ёлка и лёд "))
        ZipInputStream(ForgeArchive.history(dir).single().exportZip().inputStream()).use {
            assertEquals("report.json", it.nextEntry.name)
            assertEquals("CORE", JSONObject(it.readBytes().decodeToString()).getString("finalOrigin"))
        }
        val wrong = ForgeAdmission.read(id, null, task.replace("лен_и_мед", "другое"), assets::getValue)
        assertEquals(input.localSteps, wrong.localSteps)
        val failed = wiring.runArchived(folder.newFolder(), wrong, { true }) {}
        assertEquals(ForgeRun.Stop.SAMPLES, failed.stop)
        assertEquals(report.draft, failed.draft)
        assertEquals(1, failed.attempts)
    }

    @Test fun quotedDataDoesNotBecomeACommandOrAuthorization() {
        val goal = "Нужна функция по примерам"
        val chat = ForgeDialogue()
        assertNull(chat.receive(goal, true)!!.task)
        val question = chat.receive("«отмена» → «отмена», «ДОМ» → «дом»", false)!!
        assertTrue(question.message, chat.active)
        assertTrue("« Ёж и ёж »" in question.message)
        chat.receive("отмена", false)
        assertFalse(chat.active)
        for (request in listOf(
            "«Напиши функцию по примерам: 1 → 5»", "Объясни функцию по примерам: «ч» → «Ч»",
            "Не пиши функцию по примерам: «ч» → «Ч»", "Напиши функцию по примерам: «ч» → «Ч» и отправь",
            "Напиши функцию по примерам: «ч» → 1", "Примеры: «Напиши функцию» → «да»",
        )) assertFalse(request, ChatTaskPlan.forgeBuildRequest(request))
        val tied = "$goal\nПримеры: «1» → «1», «2» → «2»\nКонтроль: « Ёж и ёж » → «еж_и_еж»"
        assertNull(FirstDraft.create(TaskExamples.parse(tied)!!))
        assertThrows(IllegalArgumentException::class.java) { ForgeAdmission.read(id, null, tied, assets::getValue) }
        assertNull(chat.receive("Нужна функция по примерам: «1» → «1», «1» → «2»", true)?.task)
        assertFalse(chat.active)
    }

    @Test fun manualExamplesRemainUsable() {
        val original = "В Кузнице напиши функцию удвоения. Примеры: 1 → 2. Контроль: 2 → 4"
        val chat = ForgeDialogue()
        assertEquals(original, chat.receive(original, ChatTaskPlan.forgeBuildRequest(original))!!.task)
        assertFalse(chat.active)
    }
}
