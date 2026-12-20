package com.uroboros.will.forge

import com.uroboros.will.CompileResult
import java.io.File
import java.util.zip.ZipInputStream
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ShortlistStudyTest {
    @get:Rule val folder = TemporaryFolder()
    private val id = ShortlistStudy.ORDER
    private val root = listOf(File("."), File("..")).first { File(it, "CHECKLIST.md").isFile }
    private val template = File(root, "app/src/main/java/com/uroboros/${ShortlistStudy.SOURCE}").readText()
    private val mobile = ForgeCore.Profile.MOBILE
    private fun input(text: String = template) = ForgeAdmission.read(id) {
        when (it) {
            "revision" -> "a".repeat(40)
            "CHECKLIST.md" -> File(root, it).readText()
            "$id.md" -> File(root, "docs/orders/$it").readText()
            "$id.kt" -> text
            "audit.map" -> """"util/LocalContinuation.kt":"L1","""
            else -> error(it)
        }
    }

    @Test fun matchingFirstLeafIsInsufficient() {
        val widths = listOf(2, 2)
        val partial = ForgeCore.select(widths, mobile, 3) { true }
        assertEquals(ForgeCore.Decision.BUDGET, partial.decision)
        assertTrue(partial.picks.isEmpty())
        val many = ForgeCore.select(widths, mobile) { true }
        assertEquals(ForgeCore.Decision.AMBIGUOUS, many.decision)
        assertTrue(many.picks.isEmpty())
        val none = ForgeCore.select(widths, mobile) { it.isEmpty() }
        assertEquals(ForgeCore.Decision.EXHAUSTED, none.decision)
        assertEquals(3, none.nodes)
        assertEquals(2, none.rejected)
        assertTrue(none.picks.isEmpty())
        assertThrows(IllegalArgumentException::class.java) { ForgeCore.select(widths, mobile, 44) { true } }
    }

    @Test fun everySubsetOfSixAlternatives() {
        val paths = (0..1).flatMap { x -> (0..2).map { y -> listOf(x, y) } }
        for (mask in 0..63) {
            val allowed = paths.filterIndexed { i, _ -> mask and (1 shl i) != 0 }
            val result = ForgeCore.select(listOf(2, 3), mobile) { prefix ->
                allowed.any { it.take(prefix.size) == prefix }
            }
            val expected = when (allowed.size) {
                0 -> ForgeCore.Decision.EXHAUSTED
                1 -> ForgeCore.Decision.UNIQUE
                else -> ForgeCore.Decision.AMBIGUOUS
            }
            assertEquals(expected, result.decision)
            assertEquals(allowed.singleOrNull().orEmpty(), result.picks)
        }
    }

    @Test fun fullContractOnBothProfiles() {
        val phone = ShortlistStudy.local(template, mobile)!!
        assertEquals(phone, ShortlistStudy.local(template, ForgeCore.Profile.DESKTOP))
        assertEquals(ForgeCore.Decision.UNIQUE, phone.search.decision)
        assertTrue(phone.search.nodes in 1..43)
        assertTrue(phone.search.rejected > 0)
        assertEquals(9, phone.controls)
        assertEquals(2, phone.candidates)
        assertEquals(4, phone.probes)
        assertEquals(phone.search.nodes + 2 * phone.probes + 1, phone.spent)
        assertTrue(phone.spent <= mobile.budget)
        assertTrue(phone.witnesses.single().contains("[1, 1] · лимит 1"))
        assertTrue(phone.witnesses.single().contains("по правилу 0 без лидера"))
        assertTrue(phone.draft.startsWith(template))
        val added = phone.draft.removePrefix(template)
        assertTrue("getOrNull(limit)?.count ?: return candidates" in added)
        assertTrue("takeWhile { it.count > outside }" in added)
        assertTrue("getOrNull(1)?.count != it.count" in added)
        assertNull(ShortlistStudy.local(phone.draft, mobile))
        assertThrows(IllegalArgumentException::class.java) { input(template + " ") }
        val request = "Собери в Кузнице заказ forge-shortlist"
        assertTrue(com.uroboros.will.tasks.ChatTaskPlan.forgeRequest(request))
        assertEquals(id, ForgeOrder.selectedId(request))
    }

    @Test fun oneAttemptWithoutRepairAndExactExport() = runBlocking {
        var calls = 0
        val wiring = ForgeWiring({ calls++; CompileResult.Success("") }, { _, _ -> error("no inference") })
        wiring.observeRepair = { _, _ -> error("no observation") }
        wiring.newStudy = { error("no repair study") }
        val report = wiring.runArchived(folder.root, input(), { true }) {}
        assertEquals(1, calls)
        assertEquals(1, report.attemptLimit)
        assertTrue(report.compiled)
        assertNull(report.stop)
        assertTrue(report.samples.any { "9/9" in it })
        assertFalse(report.samples.any { "TextFold" in it })
        val entry = ForgeArchive.history(folder.root).single()
        assertTrue(report.samples.any { "[1, 1]" in it })
        assertTrue(entry.describe().contains("[1, 1]"))
        val files = mutableMapOf<String,String>()
        ZipInputStream(entry.exportZip().inputStream()).use { zip ->
            while (true) {
                val name = zip.nextEntry?.name ?: break
                files[name] = zip.readBytes().decodeToString()
            }
        }
        assertEquals(setOf("final.kt","report.json"), files.keys)
        assertEquals(report.draft, files["final.kt"])
        val row = JSONObject(files.getValue("report.json"))
        assertEquals("CORE", row.getString("finalOrigin"))
        assertEquals(id, row.getString("orderId"))
        assertTrue(row.isNull("behavior"))
        File(entry.dir, "template.kt").appendText(" ")
        assertThrows(IllegalStateException::class.java) { entry.exportZip() }
        Unit
    }

    @Test fun thermalDenialAndFailedCompilerKeepSeparateOutcomes() = runBlocking {
        var calls = 0
        val wiring = ForgeWiring({
            calls++
            CompileResult.CompileFailure("", "e: /tmp/S.kt:5:24 Unresolved reference: Locale", 1)
        }, { _, _ -> error("no inference") })
        var checks = 0
        val stopped = wiring.runArchived(folder.root, input(), { ++checks == 1 }) {}
        assertEquals(ForgeRun.Stop.COOLING, stopped.stop)
        assertFalse(stopped.draftTested)
        assertEquals(0, calls)
        assertFalse(ForgeArchive.history(folder.root).single().canExport())
        val failed = wiring.runArchived(folder.root, input(), { true }) {}
        assertEquals(1, calls)
        assertEquals(ForgeRun.Stop.REPAIR_DISABLED, failed.stop)
        assertFalse(failed.compiled)
        assertTrue(failed.samples.any { "9/9" in it })
        assertEquals(1, failed.errors.size)
    }

    @Test fun previousInputChangesOnlyOrderAndNeverSkipsControls() {
        val cold = ShortlistStudy.local(template, mobile)!!
        val warm = ShortlistStudy.local(template, mobile, cold.next)!!
        assertEquals(ShortlistProbe(2, 0, 1), cold.next)
        assertTrue(warm.triedPrevious)
        assertEquals(cold.draft, warm.draft)
        assertEquals(cold.search, warm.search)
        assertEquals(cold.witnesses, warm.witnesses)
        assertEquals(1, warm.probes)
        assertEquals(9, warm.controls)
        assertEquals(29, cold.spent)
        assertEquals(23, warm.spent)
        assertNull(ShortlistStudy.local(template + " ", mobile, cold.next))
        assertThrows(IllegalArgumentException::class.java) { ShortlistProbe(2, 2, 1) }
        assertThrows(IllegalArgumentException::class.java) { ShortlistProbe(2, 0, 0) }
        // Пример без расхождения не повторяется в обычном переборе.
        val miss = ShortlistStudy.local(template, mobile, ShortlistProbe(2, 1, 2))!!
        assertEquals(cold.probes, miss.probes)
        assertEquals(cold.next, miss.next)
        assertEquals(cold.draft, miss.draft)
    }

    @Test fun onlySuccessfulArchivedRunsTeachTheSameRevision() = runBlocking {
        var calls = 0
        val wiring = ForgeWiring({
            if (++calls == 1) CompileResult.CompileFailure("", "e: /tmp/S.kt:5:24 Unresolved reference: Locale", 1)
            else CompileResult.Success("")
        }, { _, _ -> error("no inference") })
        val order = input()
        suspend fun run(request: ForgeAdmission.Input) =
            wiring.runArchived(folder.root, request, { true }) {}
        assertFalse(run(order).compiled)
        val first = run(order)
        assertTrue(first.samples.any { "29/43" in it })
        val again = run(order)
        assertTrue(again.samples.any { "23/43" in it })
        assertTrue(again.samples.any { "ответы вычислены заново" in it })
        assertEquals(first.draft, again.draft)
        assertEquals(1, again.attempts)
        assertEquals(3, calls)
        val entry = ForgeArchive.history(folder.root).single { "23/43" in it.describe() }
        assertTrue(entry.exportZip().isNotEmpty())
        val changed = run(order.copy(intake = order.intake.copy(orderSha = "b".repeat(40))))
        assertTrue(changed.samples.any { "29/43" in it })
        val reset = ForgeWiring({ CompileResult.Success("") }, { _, _ -> error("no inference") })
            .runArchived(folder.root, order, { true }) {}
        assertTrue(reset.samples.any { "29/43" in it })
    }
}
