package com.uroboros.will.forge

import com.uroboros.will.CompileResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RepairMirrorTest {
    @get:Rule val folder = TemporaryFolder()
    private val id = ForgeAdmission.TASK_ORDER
    private val root = listOf(File("."), File("..")).first { File(it, "CHECKLIST.md").isFile }
    private val open = "Ограничь оценку от 0 до 100. Примеры: -1 → 0, 50 → 50, 100 → 100"
    private val task = "$open\nКонтроль: 137 → 100"
    private val bad = "fun score(x: Int): Int = x.coerceIn(0, 99)"
    private val good = bad.replace("99", "100")
    private val ok = CompileResult.Success("")
    private fun input(text: String) = ForgeAdmission.read(id, null, text) {
        when (it) {
            "revision" -> "a".repeat(40)
            "CHECKLIST.md" -> File(root, it).readText()
            "$id.md" -> File(root, "docs/orders/$it").readText()
            "audit.map" -> """"util/TextFold.kt":"L1","""
            else -> error(it)
        }
    }

    private fun File.report() = JSONObject(File(this, "report.json").readText())
    private fun File.prior() = File(this, ForgeArchive.FORECAST)
    private suspend fun play(text: String = task, answer: String = good, first: String = bad,
                             second: (File) -> CompileResult = { ok }): Pair<File, ForgeRun.ForgeReport> {
        var n = 0
        lateinit var dir: File
        var forecast: String? = null
        var live: String? = null
        val wiring = ForgeWiring({ code ->
            if (++n == 1) {
                dir = ForgeArchive.history(folder.root).single { !File(it.dir, "report.json").exists() }.dir
                assertFalse(dir.prior().exists())
                ok
            } else {
                assertEquals(2, n)
                assertTrue("До проверки" in requireNotNull(live))
                assertFalse(File(dir, "result-2.json").exists())
                assertEquals(code, File(dir, "draft-2.kt").readText())
                forecast = dir.prior().readText()
                val saved = JSONObject(forecast!!)
                assertEquals(ForgeIntake.checklistRef(code), saved.getString("draft"))
                assertEquals(dir.name, saved.getString("run"))
                assertFalse(saved.has("actual"))
                assertFalse(forecast!!.contains("score"))
                second(dir)
            }
        }, { system, message ->
            assertFalse("Контроль" in message || "137" in message)
            if (system.startsWith(ForgeRepair.CREATE)) first else answer
        })
        val result = wiring.runArchived(folder.root, input(text), { true }) { live = it.mirror }
        assertEquals(result.mirror, live)
        if (n == 2) {
            assertEquals(forecast, dir.prior().readText())
            assertEquals(ForgeIntake.checklistRef(forecast!!), dir.report().getString("forecastHash"))
        }
        return dir to result
    }

    @Test fun publicFitCanStillMissControl() = runBlocking {
        val (dir, result) = play(answer = bad.replace("99", "101"))
        assertEquals(ForgeRun.Stop.SAMPLES, result.stop)
        assertTrue(JSONObject(dir.prior().readText()).getBoolean("control"))
        assertEquals("MATCH", dir.report().getString("buildForecast"))
        assertEquals("MISS", dir.report().getString("controlForecast"))
        val text = requireNotNull(result.mirror)
        assertTrue("Скрытый контроль · прогноз да, факт нет · промах" in text)
        val entry = ForgeArchive.history(folder.root).single()
        assertTrue(text in entry.describe())
        dir.prior().appendText(" ")
        assertTrue("запись повреждена" in entry.describe())
        assertFalse(text in entry.describe())
    }

    @Test fun firstCompilationDoesNotSettleARefusedSecondOne() = runBlocking {
        for (refusal in listOf(CompileResult.Denied("пауза"), CompileResult.Unavailable("Termux"),
                CompileResult.CompileFailure("", "no source files", 1))) {
            val (dir, _) = play { refusal }
            assertEquals(1, dir.report().getInt("lastTested"))
            assertEquals("UNKNOWN", dir.report().getString("buildForecast"))
            assertEquals("UNKNOWN", dir.report().getString("controlForecast"))
        }
    }

    @Test fun compilerErrorIsNotAControlFailure() = runBlocking {
        val (dir, _) = play { CompileResult.CompileFailure("", "e: X.kt:1:6 ошибка", 1) }
        assertEquals("MISS", dir.report().getString("buildForecast"))
        assertEquals("UNKNOWN", dir.report().getString("controlForecast"))
    }

    @Test fun cancellationAndLostReportHaveNoVerdict() = runBlocking {
        try {
            play { throw CancellationException("стоп") }
            fail("отмена не передана")
        } catch (_: CancellationException) { }
        val entry = ForgeArchive.history(folder.root).single()
        assertEquals("CANCELLED", entry.dir.report().getString("state"))
        assertEquals("UNKNOWN", entry.dir.report().getString("buildForecast"))
        assertEquals("UNKNOWN", entry.dir.report().getString("controlForecast"))
        assertTrue(File(entry.dir, "report.json").delete())
        assertTrue("исход неизвестен" in entry.describe())
    }

    @Test fun noRepairAndNoControlAreDistinct() = runBlocking {
        val (one, _) = play(first = good)
        assertFalse(one.prior().exists())
        assertFalse(one.report().has("forecastHash"))
        val (two, _) = play(text = open)
        assertEquals("MATCH", two.report().getString("buildForecast"))
        assertEquals("ABSTAIN", two.report().getString("controlForecast"))
    }

    @Test fun precheckedLessonCannotEarnRepeatedHits() = runBlocking {
        val (first, _) = play()
        assertEquals("MATCH", first.report().getString("controlForecast"))
        val library = File(first.parentFile, LessonBook.FILE)
        val state = library.readText()
        repeat(2) {
            val (dir, result) = play(answer = "нет")
            assertTrue(result.lessonApplied)
            assertEquals("LESSON", JSONObject(dir.prior().readText()).getString("basis"))
            assertEquals("ABSTAIN", dir.report().getString("controlForecast"))
            assertEquals(1, result.controlMatches)
            assertEquals(state, library.readText())
        }
    }

    @Test fun missingOrNegativeEvidenceIsNotAutomaticSuccess() {
        val none = RepairMirror.forecast(null, false, true, false).compare(true, true)
        assertEquals("ABSTAIN", none.build.verdict)
        assertEquals("ABSTAIN", none.control.verdict)
        val predicted = RepairMirror.forecast(false, false, false, false)
        assertEquals("MATCH", predicted.compare(false, null).build.verdict)
        assertEquals("MISS", predicted.compare(true, null).build.verdict)
    }
}
