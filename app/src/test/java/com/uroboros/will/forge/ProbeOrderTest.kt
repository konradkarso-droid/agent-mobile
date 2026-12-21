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

class ProbeOrderTest {
    @get:Rule val folder = TemporaryFolder()
    private val id = ForgeAdmission.REPAIR_ORDER
    private val revision = "a".repeat(40)
    private val root = listOf(File("."), File("..")).first { File(it, "CHECKLIST.md").isFile }
    private fun asset(name: String) = when (name) {
        "revision" -> revision
        "CHECKLIST.md" -> File(root, name).readText()
        "audit.map" -> """"util/TextFold.kt":"L1","""
        else -> File(root, "docs/orders/$name").readText()
    }

    private fun task(bound: Int, control: String = "-7 → 22") =
        "Напиши функцию, которая удваивает число, ограничивает результат от 0 до $bound, " +
        "прибавляет 3, умножает на 4, вычитает 1 и удваивает результат. " +
        "Примеры: 3 → 70, 0 → 22. Контроль: $control"

    private fun plan(task: String) = StagePlan.from(TaskExamples.parse(task)!!, null)!!
    private val source = plan(task(8)).code
    private val ok = CompileResult.Success("")
    private val wiring = ForgeWiring({ ok }, { _, _ -> error("модель") })
    private fun history() = ForgeArchive.ProbeHistory().apply { refresh(folder.root) { true } }.order
    private fun probe(request: String, order: ProbeOrder = ProbeOrder(), code: String = source,
                      budget: Int = 43, rev: String = revision): StagePlan.Question =
        assertThrows(StagePlan.Question::class.java) {
            plan(request).repair(code, TaskExamples.parse(request)!!, budget, order, rev)
        }

    @Test fun onlySuccessfulConfirmedRepairChangesTheFirstProbeAfterRestart() = runBlocking {
        val safety = object : SafetyZoneSource { override val zone = MutableStateFlow(SafetyZone.COMFORT) }
        fun runner() = ForgeTask(this, safety, { true }, ::asset, probeOrder = { history() }) { input, cool, observe ->
            wiring.runArchived(folder.root, input, cool, observe)
        }
        val forge = runner()
        val q = assertThrows(StagePlan.Question::class.java) { forge.prepare(id, source, task(10)) }
        assertEquals(4, q.spent)
        assertFalse(q.reordered)
        forge.dialogue.askStage(task(10), "file", q)
        val reply = forge.dialogue.receive("102", false)!!
        val approved = forge.prepare(id, source, reply.task, reply.question)
        assertFalse(forge.start(approved, source + "\n", reply.task))
        assertEquals(4, probe(task(11), history()).spent)
        assertTrue(forge.start(approved, source, reply.task))
        val end = withTimeout(5000) { forge.observation.first { it.phase != ForgeTask.Phase.RUNNING } }
        assertEquals(ForgeTask.Phase.FINISHED, end.phase)
        val second = assertThrows(StagePlan.Question::class.java) { runner().prepare(id, source, task(11)) }
        assertTrue(second.reordered)
        assertEquals("101", second.input)
        assertEquals("110", second.proposed)
        assertEquals(2, second.spent)
        val entry = ForgeArchive.history(folder.root).single()
        val file = File(entry.dir, "report.json")
        val row = JSONObject(file.readText())
        val hit = row.getJSONObject("probe")
        assertEquals(setOf("scope", "winner", "missed", "run"), hit.keys().asSequence().toSet())
        assertEquals(q.hit!!.scope, hit.getString("scope"))
        assertEquals(1, hit.getInt("winner"))
        ZipInputStream(entry.exportZip().inputStream()).use { zip ->
            assertEquals("report.json", zip.nextEntry.name)
            assertFalse(JSONObject(zip.readBytes().decodeToString()).has("probe"))
        }
        file.writeText(row.put("controlMatches", 0).toString())
        assertEquals(4, probe(task(11), history()).spent)
        file.writeText("not json")
        assertEquals(4, probe(task(11), history()).spent)
    }

    @Test fun unconfirmedManualAnswerAndFailedControlNeverTrain() = runBlocking {
        for (request in listOf(task(10), task(10, "-7 → 23"))) {
            val q = probe(request)
            val chat = ForgeDialogue()
            chat.askStage(request, "file", q)
            val reply = chat.receive("102", false)!!
            val manual = request == task(10)
            val input = ForgeAdmission.read(id, source, reply.task, null, ::asset,
                question = if (manual) null else reply.question)
            val report = wiring.runArchived(folder.root, input, { true }) {}
            assertEquals(if (manual) null else ForgeRun.Stop.SAMPLES, report.stop)
        }
        assertTrue(ForgeArchive.history(folder.root).all {
            !JSONObject(File(it.dir, "report.json").readText()).has("probe")
        })
        assertEquals(4, probe(task(11), history()).spent)
    }

    @Test fun priorityCannotChangeTheBudgetScopeOrControlSet() {
        val first = probe(task(10))
        val order = ProbeOrder(listOf(first.hit!!))
        assertEquals(2, probe(task(12), order).spent)
        assertEquals(4, probe(task(12), order, rev = "b".repeat(40)).spent)
        assertEquals(2, probe(task(12), order, budget = 4).spent)
        val request = task(12, "101 → 118")
        val hidden = probe(request, order)
        assertEquals("10", hidden.input)
        assertFalse(hidden.reordered)
        val failure = runCatching { plan(task(12)).repair(source, TaskExamples.parse(task(12))!!, 2, order, revision) }
        assertTrue(failure.isFailure && failure.exceptionOrNull() !is StagePlan.Question)
        val standard = IntSearch.questions(emptyList()).toList()
        assertNull(order.preferred(ProbeOrder.scope(revision, 4, plan(task(12)).code, source.lines()[4]), standard, standard))
        assertNull(order.preferred(ProbeOrder.scope(revision, 2, plan(task(12)).code.replace(" * ", " + "), source.lines()[2]), standard, standard))
        assertNull(order.preferred(first.hit!!.scope, standard, listOf(-10, 0)))
    }

    @Test fun aMissHandsPriorityBackAndOldEvidenceExpires() {
        val hit = probe(task(10)).hit!!
        val lower = plan(task(10)).code.replace("coerceIn(0", "coerceIn(-1")
        val order = ProbeOrder(listOf(hit))
        assertFalse(probe(task(10), order, lower).reordered)
        val reversed = task(10, "-7 → 102").replace("удваивает число", "умножает число на -2")
            .replace("3 → 70", "3 → 22")
        val old = plan(reversed).code.replace("0, 10", "0, 8")
        val miss = probe(reversed, order, old)
        assertTrue(miss.reordered)
        assertEquals("-10", miss.input)
        assertEquals(hit.winner, miss.hit!!.missed)
        val updated = ProbeOrder(listOf(miss.hit!!, hit))
        assertEquals(2, probe(reversed, updated, old).spent)
        val standard = IntSearch.questions(emptyList()).toList()
        val stale = ProbeOrder(List(8) { miss.hit!! } + List(16) { hit })
        assertNull(stale.preferred(hit.scope, standard, standard))
    }

    @Test fun textPriorityIsSeparateAndDerivedInputsNeverBecomeHints() {
        val strings = StagePlan(StringSearch.basic(true, false, false), StringSearch.basic(false, true, false))
        val old = strings.code.replace("text.trim()", "text.replace('_', ' ').trim()")
        val rows = TaskExamples.parse("Текст. Примеры: «Кот» → «кот», «МИР» → «мир». Контроль: «Ёж» → «ёж»")!!
        fun ask(order: ProbeOrder) = assertThrows(StagePlan.Question::class.java) {
            strings.repair(old, rows, 8, order, revision)
        }
        val cold = ask(ProbeOrder())
        assertEquals(4, cold.spent)
        val warm = ProbeOrder(listOf(cold.hit!!))
        assertEquals(2, ask(warm).spent)
        assertFalse(probe(task(10), warm).reordered)

        // После исключения контрольных входов различает сосед числа 4.
        // Он вычислен из задачи, поэтому не должен попасть в память.
        val request = task(10).replace("3 → 70", "4 → 86")
        val numeric = plan(request)
        val special = numeric.code.replace("0, 10", "0, 9")
        val filtered = request.replace("-7 → 22", "101 → 102, 10 → 102, 50 → 102, 100 → 102, 20 → 102")
        val adjacent = probe(filtered, code = special)
        assertEquals("5", adjacent.input)
        assertNull(adjacent.hit)
    }

    @Test fun replayProbeOrderOnUpperLowerAndMixedBounds() {
        for (mode in listOf("upper", "mixed", "switch")) {
            var history = emptyList<ProbeOrder.Hit>()
            var cold = 0
            var warm = 0
            var count = 0
            for (bound in 7..22) for (other in 7..22) for (held in listOf(-7, 101, 10, 50)) {
                fun goal(x: Int) = (x * 2).coerceIn(0, bound) * 8 + 22
                val request = task(bound, "$held → ${goal(held)}")
                val expected = plan(request)
                if (bound == other) {
                    assertNull(expected.repair(expected.code, TaskExamples.parse(request)!!, 43,
                        ProbeOrder(history), revision).helper)
                    continue
                }
                val lower = (mode == "mixed" && (bound + other) % 2 == 0) || (mode == "switch" && count >= 480)
                val code = expected.code.replace("(0, $bound)", if (lower) "(-$other, $bound)" else "(0, $other)")
                val plain = probe(request, code = code)
                val learned = probe(request, ProbeOrder(history), code)
                val x = learned.input.toInt()
                assertFalse(x in listOf(0, 3, held))
                assertEquals(goal(x), learned.proposed.toInt())
                assertNotEquals(learned.original, learned.proposed)
                val revised = request.replace("0 → 22.", "0 → 22, $x → ${goal(x)}.")
                val spec = TaskExamples.parse(revised)!!
                val patch = expected.repair(code, spec)
                assertEquals(expected.code, patch.fixed)
                assertEquals(1, patch.check(patch.fixed, spec, true)?.matched)
                history = (listOfNotNull(learned.hit) + history).take(ProbeOrder.HISTORY)
                cold += plain.spent
                warm += learned.spent
                count++
            }
            println("F19 $mode trials=$count standard=$cold learned=$warm")
            assertEquals(960, count)
            assertTrue(warm < cold)
        }
    }
}
