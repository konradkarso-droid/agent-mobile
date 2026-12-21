package com.uroboros.will.tasks

import com.uroboros.memory.ActionEvidence
import com.uroboros.memory.ActionEvidenceDao
import com.uroboros.memory.GateResult
import com.uroboros.memory.GatedAction
import com.uroboros.safety.SafetyZone
import com.uroboros.safety.SafetyZoneSource
import com.uroboros.will.CompileResult
import com.uroboros.will.TermuxKotlinCompiler
import com.uroboros.will.forge.ForgeAdmission
import com.uroboros.will.forge.ForgeArchive
import com.uroboros.will.forge.ForgeRun
import com.uroboros.will.forge.ForgeWiring
import com.uroboros.will.forge.FragmentBook
import java.io.File
import java.util.Base64
import java.util.UUID
import java.util.zip.ZipInputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Две границы остаются за пределами JVM — кнопка владельца и разрешение Android
 * на вызов Termux. На Linux можно проверить сам сценарий компиляции в отдельном HOME.
 * На входе только фиксированные учебные задачи. Полученные JAR не исполняются. */
class ForgeJourneyTest {
    @get:Rule val folder = TemporaryFolder()
    private val source = listOf(File("."), File("..")).first { File(it, "CHECKLIST.md").isFile }
    private val revision = "a".repeat(40)
    private val safety = object : SafetyZoneSource { override val zone = MutableStateFlow(SafetyZone.COMFORT) }
    private var allowed = true
    private var writable = true
    private val history = mutableListOf<ActionEvidence>()
    private val builds = mutableListOf<List<String>>()
    private val book = FragmentBook()
    private val evidence = object : ActionEvidenceDao {
        override suspend fun insert(evidence: ActionEvidence) {
            check(writable)
            history.add(evidence)
        }
        override suspend fun getAll() = history.toList()
        override suspend fun getDenied() = history.filter { it.result == "DENY" }
    }
    private fun asset(name: String) = when (name) {
        "revision" -> revision
        "CHECKLIST.md" -> File(source, name).readText()
        "audit.map" -> File(source, ".github/workflows/audit.yml").readText()
            .substringAfter("      MAP: |\n").substringBefore("\n\n")
        else -> File(source, "docs/orders/$name").readText()
    }

    private suspend fun compile(main: String, parts: List<String>): CompileResult {
        val grant = GatedAction.evaluate(evidence, TermuxKotlinCompiler.compilationRequest()) { _, _ -> }
        if (grant.result != GateResult.ALLOW) return CompileResult.Denied(grant.reason)
        val files = listOf(main) + parts
        builds.add(files)
        if (System.getenv("FORGE_F27_KOTLINC") != "1") return CompileResult.Success("")
        val id = UUID.randomUUID().toString()
        val args = listOf("bash", "-c", TermuxKotlinCompiler.COMPILE_SCRIPT, "_", id) +
            files.map { Base64.getEncoder().encodeToString(it.toByteArray()) }
        val builder = ProcessBuilder(args).directory(folder.root).redirectErrorStream(true)
        builder.environment()["HOME"] = folder.root.absolutePath
        builder.environment().remove("KOTLIN_RUNNER")
        val process = builder.start()
        val log = process.inputStream.bufferedReader().use { it.readText() }
        val rc = process.waitFor()
        val dir = File(folder.root, "uroboros_tote")
        assertTrue(dir.listFiles().orEmpty().none { it.extension == "kt" })
        assertEquals(log, 0, rc)
        assertTrue(File(dir, "$id.jar").length() > 0)
        println("F27 kotlinc OK files=${files.size}")
        return CompileResult.Success(log)
    }

    private fun create(scope: CoroutineScope): ForgeTask {
        val runner = ForgeWiring({ compile(it, emptyList()) }, { _, _ -> error("Вызов модели") })
        runner.compileTogether = ::compile
        return ForgeTask(scope, safety, { allowed }, ::asset, fragments = { book.entries }) { input, cool, observe ->
            val result = runner.runArchived(folder.root, input, cool, observe)
            if (input.localFirst && input.stages == null && result.stop == null)
                book.refresh(folder.root, revision) { allowed }
            result
        }
    }

    private fun ForgeTask.say(text: String) = requireNotNull(dialogue.receive(text, ChatTaskPlan.forgeBuildRequest(text))) { text }
    private suspend fun ForgeTask.confirm(reply: ForgeDialogue.Reply, file: String? = null): ForgeTask.Observation {
        val id = if (reply.selected == null) ForgeAdmission.TASK_ORDER else ForgeAdmission.REPAIR_ORDER
        val input = prepare(id, file, requireNotNull(reply.task), reply.question)
        assertTrue(start(input, file, reply.task))
        return withTimeout(180_000) { observation.first { it.phase != ForgeTask.Phase.RUNNING } }
    }

    private val first = "Напиши функцию, которая удваивает число и прибавляет 3"
    private val second = "Напиши функцию, которая умножает число на 4 и вычитает 1"
    private val pairs = "Напиши функцию по примерам: 0 → 25, 3 → 73"
    private val module = "Собери модуль Kotlin, который удваивает число, к результату прибавляет 3, " +
        "из того же результата вычитает 1 и складывает оба значения."

    @Test fun conversationToReplannedFunctionAndRepair() = runBlocking {
        val forge = create(this)
        for (text in listOf(first, second)) assertEquals(ForgeTask.Phase.FINISHED, forge.confirm(forge.say(text)).phase)
        assertTrue("трёх" in forge.say(pairs).message)
        val reply = forge.say("-87")
        assertEquals(2, builds.size)
        val done = forge.confirm(reply)
        assertEquals(ForgeTask.Phase.FINISHED, done.phase)
        assertTrue(done.chatStatus(), "2/2" in done.chatStatus() && "1/1" in done.chatStatus() && "-87" !in done.chatStatus())
        assertTrue("finish(stage2(prepare(n)))" in builds.last().single())
        val original = "fun score(n: Int): Int = n"
        forge.dialogue.askGoal("content://chosen")
        forge.say(pairs)
        val repair = forge.say("-87")
        assertEquals("content://chosen", repair.selected)
        val fixed = forge.confirm(repair, original)
        assertEquals(ForgeTask.Phase.FINISHED, fixed.phase)
        assertEquals(5, builds.size)
        assertEquals(original, builds[3].single())
        assertNotEquals(original, builds[4].single())
        assertEquals(builds.size, history.size)
        assertTrue(history.all { it.result == "ALLOW" && it.requestedBy == "TermuxKotlinCompiler" })
        val entries = ForgeArchive.history(folder.root)
        for (i in listOf(2, 4)) {
            val code = builds[i].single()
            val entry = entries.single { File(it.dir, "final.kt").readText() == code }
            assertTrue(entry.canExport())
            assertEquals(code, unzip(entry)["final.kt"])
        }
    }

    private fun unzip(entry: ForgeArchive) = ZipInputStream(entry.exportZip().inputStream()).use { zip ->
        buildMap<String, String> {
            while (true) {
                val name = zip.nextEntry?.name ?: break
                put(name, zip.readBytes().decodeToString())
            }
        }
    }

    @Test fun moduleAndControlFailureUseIdenticalSources() = runBlocking {
        val forge = create(this)
        val reply = forge.say(module)
        val done = forge.confirm(reply)
        assertEquals(ForgeTask.Phase.FINISHED, done.phase)
        val zip = unzip(ForgeArchive.history(folder.root).single())
        assertEquals(builds.single(), listOf("Transform.kt", "Start.kt", "Steps.kt").map { zip.getValue(it) })
        val wrong = forge.say("$module Примеры: 3 → 14, 0 → 2. Контроль: -7 → -25")
        val refused = forge.confirm(wrong)
        assertEquals(ForgeTask.Phase.STOPPED, refused.phase)
        assertEquals(ForgeRun.Stop.SAMPLES, refused.report?.stop)
        assertEquals(2, builds.size)
        assertEquals(builds.first(), builds.last())
        val bad = ForgeArchive.history(folder.root).single { !it.canExport() }
        assertTrue(runCatching { bad.exportZip() }.isFailure)
    }

    @Test fun changedOrderLostAdmissionAndFailedEvidenceNeverCompile() = runBlocking {
        val forge = create(this)
        val reply = forge.say(first)
        val input = forge.prepare(ForgeAdmission.TASK_ORDER, task = reply.task)
        assertFalse(forge.start(input, task = forge.say(second).task))
        assertTrue(ForgeArchive.history(folder.root).isEmpty())
        allowed = false
        assertEquals(ForgeTask.Phase.STOPPED, forge.confirm(reply).phase)
        allowed = true
        writable = false
        assertEquals(ForgeRun.Stop.COMPILER, forge.confirm(reply).report?.stop)
        assertTrue(builds.isEmpty() && history.isEmpty())
        assertTrue(ForgeArchive.history(folder.root).none { it.canExport() })
    }
}
