package com.uroboros.will.forge

import com.uroboros.safety.SafetyZone
import com.uroboros.safety.SafetyZoneSource
import com.uroboros.will.CompileResult
import com.uroboros.will.tasks.ForgeDialogue
import com.uroboros.will.tasks.ForgeTask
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

class FileRepairTest {
    @get:Rule val folder = TemporaryFolder()
    private val id = ForgeAdmission.REPAIR_ORDER
    private val root = listOf(File("."), File("..")).first { File(it, "CHECKLIST.md").isFile }
    private val assets = mapOf(
        "revision" to "a".repeat(40),
        "CHECKLIST.md" to File(root, "CHECKLIST.md").readText(),
        "$id.md" to File(root, "docs/orders/$id.md").readText(),
        "audit.map" to """"util/TextFold.kt":"L1",""",
    )
    private val task = "Отрицательные заменить нулём. Примеры: -3 → 0, 5 → 5\nКонтроль: 17 → 17"
    private val prefix = "// Личное\r\npackage test\r\n\r\n"
    private val head = "public fun positive( x: Int ): Int = "
    private val suffix = "  \r\n// Конец\r\n"
    private val broken = prefix + head + "maxOf(0, y)" + suffix
    private val answer = "fun positive(x: Int): Int = maxOf(0, x)"
    private val corrected = broken.replace(", y", ", x")
    private val error = CompileResult.CompileFailure("", "e: /tmp/Secret.kt:4:31 Unresolved reference 'y'", 1)
    private val ok = CompileResult.Success("")
    private fun read(code: String = broken, goal: String = task) =
        ForgeAdmission.read(id, code, goal, assets::getValue)

    private fun zip(entry: ForgeArchive) = ZipInputStream(entry.exportZip().inputStream()).use { stream ->
        buildMap<String, String> {
            while (true) {
                val name = stream.nextEntry?.name ?: break
                put(name, stream.readBytes().decodeToString())
            }
        }
    }

    @Test fun explicitOrderFileAndExamplesRequired() {
        for (pair in listOf(null to task, broken to null, broken to "Почини", broken to "А. Примеры: «а» → «а»")) {
            assertThrows(IllegalArgumentException::class.java) {
                ForgeAdmission.read(id, pair.first, pair.second, assets::getValue)
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            ForgeAdmission.read(ForgeAdmission.FILE_ORDER, broken, task, assets::getValue)
        }
        for (code in listOf("import foo.bar\n$answer", "$answer\nfun other() = 0", "$answer\nclass Int",
            "$answer\nval text = 1", "$answer // чужая правка", "fun id(x: Int) = x",
            "fun id(x: Int): String = x", "fun id(x: Int): Int { return x }", "// $answer")) {
            assertThrows(IllegalArgumentException::class.java) { read(code) }
        }
    }

    @Test fun existingFileIsFirstAttemptAndOnlyExpressionChanges() = runBlocking {
        val seen = mutableListOf<String>()
        var queries = 0
        val wiring = ForgeWiring({ code ->
            seen.add(code)
            if (seen.size == 1) error else ok
        }, { system, message ->
            queries++
            assertEquals(ForgeRepair.FIX, system)
            assertTrue(message.contains("1:31 Unresolved"))
            assertTrue(message.endsWith(head + "maxOf(0, y)"))
            for (secret in listOf("Личное", "Конец", "package test", "Secret.kt", "Контроль", "17 →"))
                assertFalse(message.contains(secret))
            answer
        })
        wiring.observeRepair = { _, _ -> error("личный исходник попал в эталоны") }
        wiring.newStudy = { error("личный исходник попал в обучение") }
        val safety = object : SafetyZoneSource { override val zone = MutableStateFlow(SafetyZone.COMFORT) }
        val forge = ForgeTask(this, safety, { true }, assets::getValue) { input, cool, observe ->
            wiring.runArchived(folder.root, input, cool, observe)
        }
        val approved = forge.prepare(id, broken, task)
        assertFalse(forge.start(approved, broken + " ", task))
        assertFalse(forge.start(approved, broken, task + " "))
        assertFalse(forge.start(approved, null, task))
        assertTrue(ForgeArchive.history(folder.root).isEmpty())
        assertTrue(forge.start(approved, broken, task))
        val end = withTimeout(5000) { forge.observation.first { it.phase != ForgeTask.Phase.RUNNING } }
        assertEquals(ForgeTask.Phase.FINISHED, end.phase)
        assertEquals(listOf(broken, corrected), seen)
        assertEquals(1, queries)
        val entry = ForgeArchive.history(folder.root).single()
        assertTrue(entry.canExport())
        val result = zip(entry)
        assertEquals(setOf("final.kt", "changes.txt", "report.json"), result.keys)
        assertEquals(corrected, result["final.kt"])
        assertTrue(result.getValue("changes.txt").contains("- maxOf(0, y)\n+ maxOf(0, x)"))
        assertTrue(entry.describe().contains("со строки 4"))
        val receipt = JSONObject(result.getValue("report.json"))
        assertEquals("LOCAL_FILE", receipt.getString("origin"))
        assertEquals("MODEL", receipt.getString("finalOrigin"))
        assertEquals("ORDER_ONLY", receipt.getString("revisionScope"))
        assertEquals(ForgeIntake.checklistRef(broken), receipt.getString("originalHash"))
        assertFalse(result.values.any { "17 →" in it || "Secret.kt" in it })
        assertTrue(receipt.isNull("behavior"))
        for (name in listOf("draft-1.kt", "task.txt", "final.kt", "draft-2.kt")) {
            val file = File(entry.dir, name)
            val old = file.readText()
            file.appendText(" ")
            assertFalse(entry.canExport())
            assertTrue(runCatching { entry.exportZip() }.isFailure)
            file.writeText(old)
        }
    }

    @Test fun unchangedFileAndFailedControlNeverAskForRepair() = runBlocking {
        val wiring = ForgeWiring({ ok }, { _, _ -> error("модель") })
        for (goal in listOf(task, task.replace("17 → 17", "17 → 0"))) {
            val result = wiring.runArchived(folder.root, read(corrected, goal), { true }) {}
            assertEquals(1, result.attempts)
            assertEquals(if (goal == task) null else ForgeRun.Stop.SAMPLES, result.stop)
            assertTrue(ForgeArchive.history(folder.root).none { it.canExport() })
        }
    }

    @Test fun rejectSignatureDriftExtrasAndBadExamplesBeforeSecondCompile() = runBlocking {
        for (proposal in listOf(answer.replace("positive", "other"), answer.replace("Int", "Long"),
            answer.replace("x", "z"), "package z\n$answer", answer + "\nfun b() = 1", answer + "\n// extra",
            answer.replace("maxOf", "minOf"), answer.replace("maxOf(0, x)", "TODO()"), null)) {
            val wiring = ForgeWiring({ error }, { _, _ -> proposal })
            val result = wiring.runArchived(folder.root, read(), { true }) {}
            assertEquals(ForgeRun.Stop.REPAIR_STOPPED, result.stop)
            assertEquals(1, result.attempts)
            assertEquals(broken, result.draft)
        }
        assertTrue(ForgeArchive.history(folder.root).none { it.canExport() })
    }

    @Test fun localRepairPreservesWrapperAndSkipsTheModel() = runBlocking {
        val source = prefix + "object TextFold {\r\n    fun fold(s: String): String =\r\n" +
            "        s.lowercase().replace(\"ёë\", \"ее\")\r\n}" + suffix
        val goal = "Нормализуй. Примеры: «Ёж» → «еж», «Ë» → «е»\nКонтроль: «Ёë» → «ее»"
        val wiring = ForgeWiring({ ok }, { _, _ -> error("модель") })
        val result = wiring.runArchived(folder.root, read(source, goal), { true }) {}
        assertNull(result.stop)
        assertTrue(result.stringRepair)
        assertEquals(2, result.attempts)
        assertEquals(source.replace("replace(\"ёë\", \"ее\")", "replace('ё', 'е').replace('ë', 'е')"), result.draft)
        val files = zip(ForgeArchive.history(folder.root).single())
        assertEquals("CORE", JSONObject(files.getValue("report.json")).getString("finalOrigin"))
        assertEquals(result.draft, files["final.kt"])
    }

    @Test fun theLimitIncludesTheOriginalSurroundings() = runBlocking {
        val code = "//" + "a".repeat(5997 - head.length - 1) + "\n" + head + "y"
        assertEquals(6000, code.toByteArray().size)
        val wiring = ForgeWiring({ CompileResult.CompileFailure("", "e: X.kt:2:37 Unknown y", 1) },
            { _, _ -> answer })
        val result = wiring.runArchived(folder.root, read(code), { true }) {}
        assertEquals(ForgeRun.Stop.SIZE, result.stop)
        assertEquals(1, result.attempts)
        assertFalse(ForgeArchive.history(folder.root).single().canExport())
    }

    @Test fun diagnosticsOutsideTheFunctionAndUnknownLogsStopWithoutModel() = runBlocking {
        for (log in listOf("e: Selected.kt:2:1 package error", "no source files")) {
            val wiring = ForgeWiring({ CompileResult.CompileFailure("", log, 1) }, { _, _ -> error("модель") })
            val result = wiring.runArchived(folder.root, read(), { true }) {}
            assertNotNull(result.stop)
            assertEquals(1, result.attempts)
        }
    }

    @Test fun secondCompileAndIndependentControlBothRequired() = runBlocking {
        for (last in listOf(error, ok, CompileResult.Unavailable("нет компилятора"))) {
            val wiring = ForgeWiring({ if (it == broken) error else last }, { _, _ -> answer })
            val result = wiring.runArchived(folder.root, read(broken, task.replace("17 → 17", "17 → 0")), { true }) {}
            assertEquals(2, result.attempts)
            assertNotNull(result.stop)
            if (last == ok) assertEquals(ForgeRun.Stop.SAMPLES, result.stop)
        }
        for (entry in ForgeArchive.history(folder.root)) {
            assertFalse(entry.canExport())
            assertTrue(runCatching { entry.exportZip() }.isFailure)
        }
    }

    private val byExample = "Исправь функцию по примерам"
    private val pairs = "1 → 5, 3 → 9, -10 → 0"
    private val request = "$byExample\nПримеры: $pairs\nКонтроль: -7 → 0"
    private val source = prefix + head + "x * 2 + 3" + suffix

    private val unclear = "$byExample\nПримеры: 1 → 5, 3 → 9\nКонтроль: -7 → 0"
    private val identity = prefix + head + "x" + suffix

    @Test fun stoppedRepairAsksOnceInTheSameChatAndRequiresNewApproval() = runBlocking {
        val safety = object : SafetyZoneSource { override val zone = MutableStateFlow(SafetyZone.COMFORT) }
        val compiled = mutableListOf<String>()
        val wiring = ForgeWiring({ compiled.add(it); ok }, { _, _ -> error("модель") })
        val forge = ForgeTask(this, safety, { true }, assets::getValue) { input, cool, observe ->
            wiring.runArchived(folder.root, input, cool, observe)
        }
        val chat = forge.dialogue
        val uri = "content://chosen"
        val watch = requireNotNull(chat.watchRepair(uri))
        assertTrue(forge.start(forge.prepare(id, identity, unclear), identity, unclear, watch))
        val stop = withTimeout(5000) { forge.observation.first { it.phase == ForgeTask.Phase.STOPPED } }
        val chatId = requireNotNull(stop.chatId)
        val question = requireNotNull(chat.questionFor(chatId))
        assertTrue("-10" in question)
        for (secret in listOf("-7", "→", "Личное", "positive", uri)) assertFalse(secret in question)
        assertNull(chat.questionFor("another"))
        assertNull(stop.report?.controlMatches)
        assertEquals(listOf(identity), compiled)
        val answer = requireNotNull(chat.receive("получится 0", false))
        assertEquals(request, answer.task)
        assertEquals(uri, answer.selected)
        assertFalse(chat.active)
        assertNull(chat.receive("0", false))
        assertNull(chat.questionFor(chatId))
        val hash = requireNotNull(answer.originalHash)
        assertThrows(IllegalArgumentException::class.java) {
            forge.prepare(id, identity + " ", answer.task, originalHash = hash)
        }
        for (incomplete in listOf(unclear, request.replace("-10 → 0", "-10 → 42"))) {
            assertThrows(IllegalArgumentException::class.java) {
                forge.prepare(id, identity, incomplete, originalHash = hash)
            }
        }
        val next = forge.prepare(id, identity, answer.task, originalHash = hash)
        assertEquals(1, compiled.size)
        assertFalse(forge.start(next, identity + " ", answer.task))
        assertTrue(forge.start(next, identity, answer.task))
        val done = withTimeout(5000) { forge.observation.first { it.phase != ForgeTask.Phase.RUNNING } }
        assertEquals(ForgeTask.Phase.FINISHED, done.phase)
        assertEquals(3, done.report?.exampleMatches)
        assertEquals(1, done.report?.controlMatches)
        assertEquals(3, compiled.size)
        val entry = ForgeArchive.history(folder.root).single { it.canExport() }
        assertTrue("coerceIn" in zip(entry).getValue("final.kt"))
        assertFalse(zip(entry).values.any { "-7 →" in it })
    }

    @Test fun stoppedRepairDoesNotUseControlOrRepeatAfterCancellation() = runBlocking {
        val wiring = ForgeWiring({ ok }, { _, _ -> error("модель") })
        val input = read(identity, unclear)
        val report = wiring.runArchived(folder.root, input, { true }) {}
        assertEquals("-10", report.repairProbe)
        val chat = ForgeDialogue()
        val uri = "content://chosen"
        fun ask(order: ForgeAdmission.Input = input, result: ForgeRun.ForgeReport = report) {
            chat.afterStop(requireNotNull(chat.watchRepair(uri)), "run", order, result)
        }
        val safety = object : SafetyZoneSource { override val zone = MutableStateFlow(SafetyZone.COMFORT) }
        val guarded = ForgeTask(this, safety, { false }, assets::getValue) { _, _, _ -> report }
        assertTrue(guarded.start(input, identity, unclear, requireNotNull(guarded.dialogue.watchRepair(uri))))
        val stop = withTimeout(5000) { guarded.observation.first { it.phase == ForgeTask.Phase.STOPPED } }
        assertEquals("-10", stop.report?.repairProbe)
        assertFalse(guarded.dialogue.active)
        for (held in listOf(0, -17)) {
            val overlap = read(identity, unclear.replace("-7 → 0", "-10 → $held"))
            ask(overlap, wiring.runArchived(folder.root, overlap, { true }) {})
            assertFalse(chat.active)
        }
        for (denied in listOf(report.copy(controlMatches = 0), report.copy(attempts = 2),
            report.copy(stop = ForgeRun.Stop.COOLING), report.copy(compiled = false),
            report.copy(repairProbe = null), report.copy(draft = identity + " "))) {
            ask(result = denied)
            assertFalse(chat.active)
        }
        val stale = requireNotNull(chat.watchRepair(uri))
        chat.clear()
        chat.afterStop(stale, "run", input, report)
        assertFalse(chat.active)
        val interrupted = requireNotNull(chat.watchRepair(uri))
        chat.dropWatch()
        chat.afterStop(interrupted, "run", input, report)
        assertFalse(chat.active)
        val once = requireNotNull(chat.watchRepair(uri))
        chat.afterStop(once, "run", input, report)
        assertNull(chat.receive("отмена", false)?.task)
        chat.afterStop(once, "run", input, report)
        assertFalse(chat.active)
        ask()
        assertNull(chat.receive("Как дела?", false))
        assertFalse(chat.active)
        ask()
        assertNull(chat.receive("да", false))
        assertFalse(chat.active)
    }

    private val limited = "fun fold(x: String): String = x.lowercase().replace('А', 'е')" +
        ".lowercase().replace(\"аб\", \"ее\").lowercase().replace(\"ав\", \"ее\")" +
        ".lowercase().replace(\"аг\", \"ее\")"
    private val condition = "Исправь замену букв после перевода в нижний регистр.\n" +
        "Примеры: «а» → «е», «-А» → «-е»\nКонтроль: «ББ!» → «ее!»"

    private val short = "fun fold(x: String): String = x.lowercase().replace('А','е').lowercase().replace(\"аб\",\"ее\")"

    @Test fun shortRepairReturnsToTheOwnerBeforeTheModelAndRechecksTheArchive() = runBlocking {
        val original = prefix + short + suffix
        val wiring = ForgeWiring({ ok }, { _, _ -> error("Ожидался вопрос") })
        val input = read(original, condition)
        val stopped = wiring.runArchived(folder.root, input, { true }) {}
        assertEquals(ForgeRun.Stop.SAMPLES, stopped.stop)
        assertEquals(0, stopped.repairCuts)
        assertEquals("«б»", stopped.repairProbe)
        assertEquals(1, stopped.attempts)
        assertNull(stopped.controlMatches)
        assertFalse(ForgeArchive.history(folder.root).single().canExport())
        val chat = ForgeDialogue()
        fun ask() = chat.afterStop(requireNotNull(chat.watchRepair("content://chosen")), "short", input, stopped)
        ask()
        val message = requireNotNull(chat.questionFor("short"))
        assertTrue("«б»" in message)
        assertFalse("Предел разбора" in message || "ББ!" in message || "ее!" in message)
        assertNull(chat.receive("отмена", false)?.task)
        ask()
        val task = requireNotNull(chat.receive("«е»", false)?.task)
        assertFalse(read(original, task.replace("«б» → «е»", "«б» → «!»")).resolvedRepair())
        assertFalse(read(original, task.replace("«б» → «е»", "«бб» → «ее»")).resolvedRepair())
        val confirmed = read(original, task)
        assertTrue(confirmed.resolvedRepair())
        val bad = read(original, task.replace("«ее!»", "«неверно»"))
        assertTrue(bad.resolvedRepair())
        val conflict = wiring.runArchived(folder.root, bad, { true }) {}
        assertEquals(ForgeRun.Stop.SAMPLES, conflict.stop)
        assertEquals(0, conflict.controlMatches)
        assertTrue(ForgeArchive.history(folder.root).none { it.canExport() })
        val report = wiring.runArchived(folder.root, confirmed, { true }) {}
        assertNull(report.stop)
        assertEquals(2, report.attempts)
        assertEquals(1, report.controlMatches)
        val entry = ForgeArchive.history(folder.root).single { it.canExport() }
        assertEquals(report.draft, zip(entry).getValue("final.kt"))
        File(entry.dir, "task.txt").writeText(task.replace("«б» → «е»", "«б» → «б»"))
        assertFalse(entry.canExport())
    }

    @Test fun shortRepairDoesNotAskForAnAnswerThatCannotBeAdded() = runBlocking {
        val code = short
        var requests = 0
        val wiring = ForgeWiring({ ok }, { _, _ -> requests++; "" })
        val full = "x".repeat(1599 - condition.toByteArray().size) + condition
        for (task in listOf(condition.substringBefore("\nКонтроль"), full)) {
            val result = wiring.runArchived(folder.root, read(code, task), { true }) {}
            assertNull(result.repairProbe)
            assertFalse(result.stringRepair)
        }
        assertEquals(2, requests)
    }

    @Test fun limitedRepairAsksOnceThenReplaysOnlyTheConfirmedCopy() = runBlocking {
        val safety = object : SafetyZoneSource { override val zone = MutableStateFlow(SafetyZone.COMFORT) }
        val compiled = mutableListOf<String>()
        val wiring = ForgeWiring({ compiled.add(it); ok }, { _, _ -> error("Модель не нужна") })
        val forge = ForgeTask(this, safety, { true }, assets::getValue) { input, cool, observe ->
            wiring.runArchived(folder.root, input, cool, observe)
        }
        val original = prefix + limited + suffix
        val order = forge.prepare(id, original, condition)
        assertTrue(order.canAskRepair && !order.searchRepair)
        val chat = forge.dialogue
        val uri = "content://chosen"
        val watch = requireNotNull(chat.watchRepair(uri))
        assertTrue(forge.start(order, original, condition, watch))
        suspend fun completed() = withTimeout(5000) {
            forge.observation.first { it.phase != ForgeTask.Phase.RUNNING }
        }
        val stop = completed()
        assertEquals(ForgeTask.Phase.STOPPED, stop.phase)
        val report = requireNotNull(stop.report)
        assertEquals(3, report.repairCuts)
        assertTrue(report.samples.any { "8 операций" in it })
        assertNull(report.controlMatches)
        assertEquals(listOf(original), compiled)
        assertFalse(ForgeArchive.history(folder.root).single().canExport())
        val question = requireNotNull(chat.questionFor(requireNotNull(stop.chatId)))
        assertTrue("Предел разбора" in question)
        for (hidden in listOf("ББ!", "ее!", "Личное", "fold", "→")) assertFalse(hidden in question)
        val x = requireNotNull(report.repairProbe).removeSurrounding("«", "»")
        val expected = x.map { if (it == 'а' || it == 'б') 'е' else it }.joinToString("")
        val reply = requireNotNull(chat.receive("«$expected»", false))
        val hash = requireNotNull(reply.originalHash)
        val task = requireNotNull(reply.task)
        assertFalse(chat.active)
        assertEquals(uri, reply.selected)
        for (invalid in listOf(condition, task.replace("«$expected»", "«!»"),
                task.replace("«$x»", "«б»").replace("«$expected»", "«е»"))) {
            assertThrows(IllegalArgumentException::class.java) {
                forge.prepare(id, original, invalid, originalHash = hash)
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            forge.prepare(id, original + " ", task, originalHash = hash)
        }
        val next = forge.prepare(id, original, task, originalHash = hash)
        assertEquals(listOf(original), compiled)
        assertFalse(forge.start(next, original + " ", task))
        assertTrue(forge.start(next, original, task))
        val done = completed()
        assertEquals(ForgeTask.Phase.FINISHED, done.phase)
        assertEquals(3, done.report?.exampleMatches)
        assertEquals(1, done.report?.controlMatches)
        assertEquals(3, compiled.size)
        assertTrue(compiled.last().startsWith(prefix) && compiled.last().endsWith(suffix))
        val entry = ForgeArchive.history(folder.root).single { it.canExport() }
        val archive = zip(entry)
        assertEquals(compiled.last(), archive.getValue("final.kt"))
        assertTrue(archive.values.none { "ББ!" in it })
        assertEquals("CORE", JSONObject(archive.getValue("report.json")).getString("finalOrigin"))
        val record = File(entry.dir, "report.json")
        val saved = record.readText()
        record.writeText(JSONObject(saved).put("repairCuts", 1).toString())
        assertFalse(entry.canExport())
        record.writeText(saved)
        assertTrue(entry.canExport())
    }

    @Test fun supervisorNeverChoosesFromControlOrIssuesAfterItsFailure() = runBlocking {
        val wiring = ForgeWiring({ ok }, { _, _ -> error("модель") })
        suspend fun run(task: String) = wiring.runArchived(folder.root, read(limited, task), { true }) {}
        val first = run(condition)
        val probe = requireNotNull(first.repairProbe)
        val different = run(condition.replace("ее!", "нет"))
        assertEquals(probe, different.repairProbe)
        val reserved = run(condition.replace("«ББ!»", probe))
        assertNotNull(reserved.repairProbe)
        assertNotEquals(probe, reserved.repairProbe)
        val chat = ForgeDialogue()
        val order = read(limited, condition)
        chat.afterStop(requireNotNull(chat.watchRepair("content://chosen")), "text", order, first)
        assertNull(chat.receive("отмена", false)?.task)
        assertFalse(chat.active)
        val x = probe.removeSurrounding("«", "»")
        val y = x.map { if (it == 'а' || it == 'б') 'е' else it }.joinToString("")
        val revised = condition.substringBefore("\nКонтроль") + ", $probe → «$y»"
        val noControl = run(revised)
        assertEquals(ForgeRun.Stop.SAMPLES, noControl.stop)
        assertEquals(1, noControl.attempts)
        val conflict = run("$revised\nКонтроль: «ББ!» → «нет»")
        assertEquals(2, conflict.attempts)
        assertEquals(ForgeRun.Stop.SAMPLES, conflict.stop)
        assertEquals(0, conflict.controlMatches)
        assertTrue(ForgeArchive.history(folder.root).none { it.canExport() })
    }

    @Test fun stoppedTextRepairPreservesSpacesAndDoesNotInterpretOrdinaryConversation() = runBlocking {
        val code = "fun fold(raw: String): String = raw.trim()"
        val goal = "Подбери правило по примерам\nПримеры: « ЁЖ » → «еж», «ДОМ» → «дом»\nКонтроль: « ЛЁН и мёд » → «лен_и_мед»"
        val input = read(code, goal)
        val wiring = ForgeWiring({ ok }, { _, _ -> error("модель") })
        val report = wiring.runArchived(folder.root, input, { true }) {}
        val chat = ForgeDialogue()
        fun ask() = chat.afterStop(requireNotNull(chat.watchRepair("content://chosen")), "text", input, report)
        ask()
        assertTrue("Ёж и ёж" in requireNotNull(chat.questionFor("text")))
        assertNull(chat.receive("привет", false))
        assertFalse(chat.active)
        ask()
        val reply = requireNotNull(chat.receive("«еж_и_еж»", false))
        val spec = TaskExamples.parse(requireNotNull(reply.task)) as StringExamples.Spec
        assertEquals(3, spec.count)
        assertEquals("еж_и_еж", spec.examples.last().expected)
        assertEquals(" ЛЁН и мёд ", spec.controls.single().input)
    }

    @Test fun meetingKeepsTheSelectedFileThroughQuestionsAndReplaysBeforeExport() = runBlocking {
        val chat = ForgeDialogue()
        chat.askGoal("content://chosen")
        val split = chat.receive("$byExample: 1 → 5, 3 → 9", false)!!
        assertTrue("-10" in split.message)
        assertTrue("отдельной" in chat.receive("0", false)!!.message)
        val ready = chat.receive("0", false)!!
        assertEquals(request, ready.task)
        assertEquals("content://chosen", ready.selected)
        assertFalse(chat.active)
        val input = read(source, ready.task!!)
        assertTrue(input.searchRepair)
        assertFalse(input.localFirst)
        val compiled = mutableListOf<String>()
        val wiring = ForgeWiring({ compiled.add(it); ok }, { _, _ -> error("модель") })
        val result = wiring.runArchived(folder.root, input, { true }) {}
        assertNull(result.stop)
        val fixed = prefix + head + "((x * 2) + 3).coerceIn(0, 100)" + suffix
        assertEquals(listOf(source, fixed), compiled)
        assertEquals(3, result.exampleMatches)
        assertEquals(1, result.controlMatches)
        assertEquals(4, result.searchComparisons)
        assertTrue(result.samples.any { "№3" in it })
        assertTrue(result.samples.none { "Попытка 1 · скрытый" in it })
        val entry = ForgeArchive.history(folder.root).single()
        val files = zip(entry)
        val receipt = JSONObject(files.getValue("report.json"))
        assertEquals("LOCAL_FILE", receipt.getString("origin"))
        assertEquals("CORE", receipt.getString("finalOrigin"))
        assertEquals(4, receipt.getInt("searchComparisons"))
        assertEquals(fixed, files["final.kt"])
        assertFalse(files.values.any { "-7 →" in it })
        val report = File(entry.dir, "report.json")
        val row = JSONObject(report.readText())
        report.writeText(row.put("searchComparisons", 3).toString())
        assertFalse(entry.canExport())
        row.remove("searchComparisons")
        report.writeText(row.toString())
        assertFalse(entry.canExport())
    }

    @Test fun stringMeetingUsesTheOriginalParameterAndPreservesTheEnvelope() = runBlocking {
        val chat = ForgeDialogue()
        chat.askGoal("content://selected")
        val start = "Подбери правило по примерам: « ЁЖ » → «еж», «ДОМ» → «дом»"
        assertTrue("Ёж и ёж" in chat.receive(start, true)!!.message)
        assertTrue("ЛЁН" in chat.receive("«еж_и_еж»", false)!!.message)
        val answer = chat.receive("«лен_и_мед»", false)!!
        assertEquals("content://selected", answer.selected)
        val code = prefix + "object TextFold {\r\n    fun fold(raw: String): String =\r\n        raw.trim()\r\n}" + suffix
        val wiring = ForgeWiring({ ok }, { _, _ -> error("модель") })
        val result = wiring.runArchived(folder.root, read(code, answer.task!!), { true }) {}
        assertNull(result.stop)
        assertNotNull(result.searchComparisons)
        assertEquals(code.replace("raw.trim()",
            "raw.trim().lowercase().replace('ё', 'е').replace('Ё', 'Е').replace(' ', '_')"), result.draft)
        assertEquals(result.draft, zip(ForgeArchive.history(folder.root).single())["final.kt"])
        chat.askGoal("content://selected")
        chat.receive(start, false)
        chat.receive("отмена", false)
        assertFalse(chat.active)
        assertNull(chat.receive("«еж_и_еж»", false))
    }

    @Test fun hiddenAnswersCannotChooseBetweenRulesOrTriggerAnotherRepair() = runBlocking {
        val wiring = ForgeWiring({ ok }, { _, _ -> error("модель") })
        for (held in listOf("0", "-17")) {
            val goal = "$byExample\nПримеры: 1 → 5, 3 → 9\nКонтроль: -10 → $held"
            val r = wiring.runArchived(folder.root, read(prefix + head + "x" + suffix, goal), { true }) {}
            assertEquals(ForgeRun.Stop.SAMPLES, r.stop)
            assertEquals(1, r.attempts)
            assertNull(r.controlMatches)
            assertTrue("-10" in r.stopReason!!)
        }
        val mismatch = wiring.runArchived(folder.root, read(source, request.replace("-7 → 0", "-7 → 1")), { true }) {}
        assertEquals(2, mismatch.attempts)
        assertEquals(0, mismatch.controlMatches)
        assertEquals(ForgeRun.Stop.SAMPLES, mismatch.stop)
        assertTrue(ForgeArchive.history(folder.root).none { it.canExport() })
    }

    @Test fun explicitSearchRequiresIndependentEvidenceAndOnlyRepairsInsideTheFunction() = runBlocking {
        for (goal in listOf(request.substringBefore("Контроль"), request.replace(pairs, "1 → 5"),
            request.replace("функцию", "функцию для текста"))) {
            assertTrue(runCatching { read(source, goal) }.isFailure)
        }
        assertFalse(read(source, request.replace("функцию", "функцию только для положительных")).searchRepair)
        val wiring = ForgeWiring({ if (it == broken) error else ok }, { _, _ -> error("модель") })
        val result = wiring.runArchived(folder.root, read(broken, request), { true }) {}
        assertNull(result.stop)
        assertEquals(2, result.attempts)
        assertTrue(ForgeArchive.history(folder.root).single().canExport())
        val same = wiring.runArchived(folder.root, read(result.draft, request), { true }) {}
        assertNull(same.stop)
        assertNull(same.searchComparisons)
        assertEquals(1, same.attempts)
        val failed = ForgeWiring({ error.copy(stderr = "e: Secret.kt:2:1 package error") }, { _, _ -> error("модель") })
        val outside = failed.runArchived(folder.root, read(broken, request), { true }) {}
        assertEquals(ForgeRun.Stop.REPAIR_STOPPED, outside.stop)
        assertEquals(1, outside.attempts)
    }

    @Test fun noExportOnCoolingBeforeSecondCompileOrNoMatchingRule() = runBlocking {
        var allowed = true
        val wiring = ForgeWiring({ ok }, { _, _ -> error("модель") })
        val result = wiring.runArchived(folder.root, read(source, request), { allowed }) {
            if (it.searchComparisons != null) allowed = false
        }
        assertEquals(ForgeRun.Stop.COOLING, result.stop)
        assertEquals(1, result.attempts)
        assertEquals(source, result.draft)
        val impossible = request.replace(pairs, "0 → 30, 2 → 50")
        val none = wiring.runArchived(folder.root, read(source, impossible), { true }) {}
        assertEquals(ForgeRun.Stop.SAMPLES, none.stop)
        assertEquals(1, none.attempts)
        assertTrue(ForgeArchive.history(folder.root).none { it.canExport() })
    }

    @Test fun explicitCalculationRepairsWithoutModelAndStillNeedsControl() = runBlocking {
        val goal = "Удвой число, прибавь 3. Примеры: 0 → 3, 5 → 13\nКонтроль: -1 → 1"
        val file = prefix + head + "x * 3 + 3" + suffix
        val wiring = ForgeWiring({ ok }, { _, _ -> error("модель") })
        val result = wiring.runArchived(folder.root, read(file, goal), { true }) {}
        assertNull(result.stop)
        assertEquals(2, result.attempts)
        assertEquals(1, result.controlMatches)
        assertTrue(result.draft.startsWith(prefix + head) && result.draft.endsWith(suffix))
        val archive = ForgeArchive.history(folder.root).single()
        assertEquals("CORE", JSONObject(zip(archive).getValue("report.json")).getString("finalOrigin"))
        val denied = wiring.runArchived(folder.root, read(file, goal.replace("-1 → 1", "-1 → 0")), { true }) {}
        assertEquals(ForgeRun.Stop.SAMPLES, denied.stop)
        assertEquals(0, denied.controlMatches)
    }

    @Test fun learnsFileEditRechecksAndRevokesOnlyWithEvidence() = runBlocking {
        val goal = "Ограничь оценку. Примеры: -1 → 0, 50 → 50, 100 → 100\nКонтроль: 137 → 100"
        val before = "fun limit(x: Int): Int = x.coerceIn(0, 99)"
        val after = before.replace("99", "100")
        var queries = 0
        suspend fun run(text: String = goal, denied: Boolean = false): ForgeRun.ForgeReport {
            val file = prefix + before + suffix
            val wiring = ForgeWiring({ code ->
                if (denied && code != file) CompileResult.Unavailable("Termux") else ok
            }, { _, _ -> queries++; after })
            return wiring.runArchived(folder.root, read(file, text), { true }) {}
        }
        val lesson = File(folder.root, "forge/$id/${LessonBook.FILE}")
        assertNull(run().stop)
        assertEquals(1, queries)
        val saved = lesson.readText()
        assertFalse(listOf("Личное", "limit(", "137 →", "coerceIn", "Контроль").any { it in saved })
        assertEquals(ForgeRun.Stop.COMPILER, run(denied = true).stop)
        assertEquals(saved, lesson.readText())
        val repeated = run(goal.replace("137", "138"))
        assertTrue(repeated.lessonApplied)
        assertEquals(2, repeated.attempts)
        assertEquals(1, repeated.controlMatches)
        assertEquals(prefix + after + suffix, repeated.draft)
        val origins = ForgeArchive.history(folder.root).filter { it.canExport() }.map {
            JSONObject(zip(it).getValue("report.json")).getString("finalOrigin")
        }
        assertEquals(listOf("LESSON", "MODEL"), origins.sorted())
        assertEquals(1, queries)
        assertEquals(saved, lesson.readText())
        val conflict = run(goal.replace("137 → 100", "137 → 101"))
        assertEquals(ForgeRun.Stop.SAMPLES, conflict.stop)
        assertEquals(1, queries)
        val book = LessonBook.read(File(lesson.parentFile, "probe"))
        assertTrue(book.accepted.isEmpty())
        assertEquals(1, book.rejected.size)
        assertNull(run().stop)
        assertEquals(2, queries)
        assertTrue(LessonBook.read(File(lesson.parentFile, "probe")).accepted.isEmpty())
    }

    @Test fun stopOffersOnlySafeNextStep() {
        val idle = ForgeTask.Observation()
        assertNull(idle.nextStep())
        for (stop in ForgeRun.Stop.entries) {
            val report = ForgeRun.ForgeReport(emptyList(), emptyList(), false, 1, emptyList(),
                "секрет", stop, "секрет", diagnosticLog = "секрет", controlMatches = 0, controlCount = 1)
            val state = idle.copy(phase = ForgeTask.Phase.STOPPED, report = report)
            assertFalse("секрет" in state.chatStatus())
            assertFalse(state.nextStep().isNullOrBlank())
            if (stop == ForgeRun.Stop.SAMPLES) assertTrue("отдельная проверка" in state.chatStatus())
            assertTrue("безопасности" in state.copy(thermal = ForgeTask.Thermal.REFUSED).chatStatus())
            assertNull(state.copy(phase = ForgeTask.Phase.RUNNING).nextStep())
        }
    }
}
