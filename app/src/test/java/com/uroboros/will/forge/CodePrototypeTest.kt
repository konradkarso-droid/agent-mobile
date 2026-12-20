package com.uroboros.will.forge

import com.uroboros.llm.LiveReadOrder
import com.uroboros.util.LexemeSpectrum
import com.uroboros.util.LocalContinuation
import com.uroboros.will.CompileResult
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipInputStream

class CodePrototypeTest {
    @get:Rule val folder = TemporaryFolder()
    private val id = "forge-prefix-study"
    private val root = listOf(File("."), File("..")).first { File(it, "CHECKLIST.md").isFile }
    private val input = ForgeAdmission.read(id) {
        when (it) {
            "revision" -> "a".repeat(40)
            "CHECKLIST.md" -> File(root, it).readText()
            "$id.md" -> File(root, "docs/orders/$it").readText()
            "$id.kt" -> File(root, "app/src/main/java/com/uroboros/util/LocalContinuation.kt").readText()
            "audit.map" -> """"util/LocalContinuation.kt":"L1","""
            else -> error(it)
        }
    }
    private val fixed = input.initialDraft + """
        object LexemeSpectrum {
            data class Candidate(val token: String)
            interface Prediction {
                val expected: String?
                fun shortlist(limit: Int): List<Candidate>
            }
        }
    """.trimIndent()
    private val signal = CodePrototype.Signal("model", byteArrayOf(127,0,-12))

    @Test fun orderIsExclusive() {
        assertTrue(LiveReadOrder(2,"text").accepts(true))
        assertFalse(LiveReadOrder(2,"text").accepts(false))
        assertTrue(LiveReadOrder(2,"",16).accepts(false))
        assertFalse(LiveReadOrder(2,"",16).accepts(true))
        assertEquals(0, LiveReadOrder(2,"text").outputTokens)
        assertTrue(runCatching { LiveReadOrder(2,"text",16) }.isFailure)
        assertTrue(runCatching { LiveReadOrder(2,"",65) }.isFailure)
        assertEquals(16, LiveReadOrder(2,"",16).outputTokens)
    }

    @Test fun quantizationAndNoMeasurement() {
        assertArrayEquals(byteArrayOf(-127,0,127), CodePrototype.quantize(floatArrayOf(-3f,0f,3f)))
        assertNull(CodePrototype.quantize(floatArrayOf(Float.POSITIVE_INFINITY)))
        assertNull(CodePrototype.quantize(floatArrayOf(Float.NaN)))
        assertNull(CodePrototype.quantize(FloatArray(10)))
        assertNull(CodePrototype.quantize(FloatArray(CodePrototype.MAX_WIDTH+1) { 1f }))
    }

    @Test fun disambiguationAndScope() {
        val x = CodePrototype.Pattern("model","signature","shape","lexemes",byteArrayOf(2,1))
        fun previous(p: CodePrototype.Pattern) = CodePrototype.Example("older", p, true)
        val invalid = sequenceOf(x.copy(model="different"),x.copy(signature="changed"),
            x.copy(vector=byteArrayOf(1)),x.copy(vector=byteArrayOf(0,0)),x.copy(vector=byteArrayOf(-128,0)))
        assertNull(CodePrototype.nearest(x, invalid.map(::previous)))
        assertNull(CodePrototype.nearest(x, sequenceOf(previous(x),previous(x))))
        val m = CodePrototype.nearest(x,sequenceOf(previous(x.copy(shape="another"))))!!
        assertFalse(m.sameShape)
        assertTrue(m.sameLexical)
        assertEquals(1.0,m.cosine,1e-8)
    }

    @Test fun wholeFunctionOnly() {
        val a = PrototypeBook.parse("fun f(x:Int):Int = x + 1",signal)!!
        val b = PrototypeBook.parse("fun f(x:Int):Int = x + 2",signal)!!
        assertEquals(a.signature,b.signature)
        assertEquals(a.shape,b.shape)
        assertEquals(a.lexical,b.lexical)
        assertNull(PrototypeBook.parse("fun f() = 1",signal))
        assertNull(PrototypeBook.parse("fun broken(",signal))
        assertNull(PrototypeBook.parse("fun f():Int=1\nfun g():Int=2",signal))
        assertNotNull(PrototypeBook.parse(fixed,signal))
    }

    @Test fun earlierRunOnlyAndExportExcludesVector() = runBlocking {
        var calls = 0
        val wiring = ForgeWiring({ draft ->
            if (draft == fixed) {
                val rows = ForgeArchive.history(folder.root).map { File(it.dir, PrototypeBook.FILE) }
                assertEquals(calls, rows.count { it.isFile })
                CompileResult.Success("")
            } else CompileResult.CompileFailure("","e: /tmp/c.kt:1:2 unresolved reference",1)
        }, { _, _ -> error("second generation") }).apply {
            observeRepair = { _, _ -> calls++; CodePrototype.Draft(fixed,signal) }
        }
        suspend fun run() = wiring.runArchived(folder.root,input,{true}) {}
        assertTrue(run().compiled)
        val first = ForgeArchive.history(folder.root).single()
        assertFalse(JSONObject(File(first.dir, PrototypeBook.FILE).readText()).has("previous"))
        assertTrue(run().compiled)
        val second = ForgeArchive.history(folder.root).single { it.dir != first.dir }
        val row = JSONObject(File(second.dir, PrototypeBook.FILE).readText())
        assertEquals(first.dir.name, row.getString("previous"))
        assertTrue(row.getBoolean("previousCompiled"))
        assertTrue(row.isNull("behavior"))
        assertTrue(second.describe().contains("Поведение не проверено"))
        val prior = JSONObject(File(second.dir, ForgeArchive.FORECAST).readText())
        assertEquals("PROTOTYPE", prior.getString("basis"))
        assertTrue(prior.getBoolean("build"))
        assertTrue(prior.isNull("control"))
        assertEquals("MATCH", JSONObject(File(second.dir, "report.json").readText()).getString("buildForecast"))
        val entries = ZipInputStream(second.exportZip().inputStream()).use { zip ->
            buildMap { while (true) { val part = zip.nextEntry ?: break; put(part.name,zip.readBytes().decodeToString()) } }
        }
        assertEquals(setOf("final.kt","report.json"),entries.keys)
        assertFalse(entries.getValue("report.json").contains("q8"))
        assertEquals(2,calls)
        File(first.dir, "draft-2.kt").appendText(" ")
        assertFalse(PrototypeBook.snapshot(second.dir,input,fixed,CodePrototype.Draft(fixed,signal)).has("previous"))
    }

    @Test fun noSignalStillCompilesAndNoRepairMakesNoCall() = runBlocking {
        var calls = 0
        val wiring = ForgeWiring({ draft ->
            if (draft==fixed) CompileResult.Success("")
            else CompileResult.CompileFailure("", "e: /tmp/c.kt:1:2 unresolved reference", 1)
        }, { _,_ -> error("unexpected generation") }).apply {
            observeRepair = { _, _ -> calls++; CodePrototype.Draft(fixed,null,"короткий ответ") }
        }
        assertTrue(wiring.runArchived(folder.root,input,{true}) {}.compiled)
        assertTrue(ForgeArchive.history(folder.root).single().describe().contains("короткий ответ"))
        assertTrue(wiring.runArchived(folder.root,input.copy(initialDraft=fixed),{true}) {}.compiled)
        assertEquals(1,calls)
    }

    @Test fun localRankCanOnlyPromoteAnExistingOption() {
        val prediction = LexemeSpectrum.Prediction(2,listOf(
            LexemeSpectrum.Candidate("x",5), LexemeSpectrum.Candidate("y",2)))
        fun last(observed: String): String? {
            val memory = LocalContinuation()
            return listOf("<START>","a","b","c","d","e",observed,"a","b","c","d","e")
                .map { memory.rank(prediction,it) }.last()
        }
        assertEquals("y",last("y"))
        assertEquals("x",last("z"))
        assertEquals("x", LocalContinuation().rank(prediction,"<START>"))
    }

    @Test fun onlyMissingDeclarationIsRequested() = runBlocking {
        var calls = 0
        val suffix = fixed.removePrefix(input.initialDraft)
        val wiring = ForgeWiring({ text ->
            if (text == input.initialDraft)
                CompileResult.CompileFailure("", "uroboros_tote/s.kt:12:26: error: unresolved reference 'LexemeSpectrum'.", 1)
            else {
                assertEquals(input.initialDraft + "\n" + suffix, text)
                CompileResult.Success("")
            }
        }, { _, _ -> error("лишний вызов") }).apply {
            observeRepair = { system, request ->
                calls++
                assertEquals(ForgeRepair.PREFIX_SYSTEM, system)
                assertFalse(request.contains("fun rank"))
                CodePrototype.Draft(suffix, signal)
            }
        }
        val result = wiring.runArchived(folder.root, input, { true }) {}
        assertEquals(1, calls)
        assertTrue(result.compiled)
        assertEquals(2, result.attempts)
        assertTrue(ForgeArchive.history(folder.root).single().describe().contains("int8"))
    }

    @Test fun cannotSmuggleOtherDeclarationsOrChangeInput() {
        val suffix = fixed.removePrefix(input.initialDraft)
        assertNull(ForgeRepair.appendSpectrum(input.initialDraft, suffix+"\nfun extra() = 0"))
        assertNull(ForgeRepair.appendSpectrum(input.initialDraft, suffix.replace("String?", "Int")))
        val errors = listOf(ForgeRepair.ForgeError("s.kt", 12, 26, "Unresolved reference: LexemeSpectrum"))
        assertFalse(ForgeRepair.missingSpectrum(id, input.initialDraft + " ", errors))
        assertFalse(ForgeRepair.missingSpectrum("another", input.initialDraft, errors))
        assertFalse(ForgeRepair.missingSpectrum(id, input.initialDraft, emptyList()))
    }

    @Test fun rejectedResponseExplainsReasonWithoutSavingOutput() = runBlocking {
        val wiring = ForgeWiring({ CompileResult.CompileFailure("", "e: /tmp/c.kt:1:2 unresolved reference",1) },
            { _, _ -> error("лишний вызов") }).apply {
            observeRepair = { _, _ -> CodePrototype.Draft(null, reason = "модель не загружена") }
        }
        val result = wiring.runArchived(folder.root,input,{true}) {}
        assertEquals("модель не загружена", result.stopReason)
        assertTrue(ForgeArchive.history(folder.root).single().describe().contains("модель не загружена"))
        assertEquals(1, result.attempts)
        assertNotEquals(ForgeRepair.rejection("  ", fixed), ForgeRepair.rejection(fixed, fixed))
    }
}
