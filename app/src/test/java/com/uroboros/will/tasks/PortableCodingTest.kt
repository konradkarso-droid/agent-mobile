package com.uroboros.will.tasks

import com.dark.gguf_lib.models.DecodingMetrics
import com.dark.gguf_lib.models.GenerationEvent
import com.uroboros.llm.GenerationEnd
import com.uroboros.memory.ConfidenceLevel
import com.uroboros.memory.SourceKind
import com.uroboros.safety.HomeEvents.Work
import com.uroboros.safety.SafetyZone
import com.uroboros.safety.SafetyZoneSource
import com.uroboros.util.StructuralBoundary.ShrinkResult
import com.uroboros.util.StructuralBoundary.ShrinkVerdict
import com.uroboros.will.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PortableCodingTest {
    private class Desk : SafetyZoneSource, FragmentCompiler {
        override val zone = MutableStateFlow(SafetyZone.COMFORT)
        val inputs = mutableListOf<String>()
        val limits = mutableListOf<Int>()
        val prompts = mutableListOf<String>()
        var alternating = false
        val reports = mutableListOf<String>()
        val snapshots = mutableListOf<String>()
        val answers = mutableListOf<String>()
        val pending = SimplePendingQuerySource()
        var refused: CompileResult? = null
        var end = GenerationEnd.COMPLETED
        var output: (Int) -> Flow<GenerationEvent> = { limit ->
            val text = if (limit == 150) "в работе" else inputs.first().replace("return tota", "return total")
            flowOf(GenerationEvent.Token(text), GenerationEvent.Metrics(DecodingMetrics(tokensPredicted = 12)),
                GenerationEvent.Done)
        }

        override suspend fun compile(fragment: String): CompileResult {
            inputs += fragment
            return refused ?: if ("return total" in fragment) CompileResult.Success("")
                else CompileResult.CompileFailure("", if (alternating) "ошибка в tota ${inputs.size % 2}" else "ошибка в tota", 1)
        }

        override suspend fun measureBytecodeSize(fragment: String) = error("нет спорного сокращения")

        val task = KotlinCodingTask(
            this,
            KotlinCodingTask.Model({ prompt, limit, work ->
                check(work == Work.CODE)
                if (limit == 512) check("ошибка в tota" in prompt)
                prompts += prompt
                limits += limit
                output(limit)
            }, { end }, { "причина $end" }, { "защита" }),
            KotlinCodingTask.Memory({ snapshots += it }, { snapshots.isNotEmpty() }, { text, source, confidence ->
                check(source == SourceKind.AGENT_INFERRED && confidence == ConfidenceLevel.INFERRED)
                reports += text
            }),
            this, pendingQuerySource = pending, onAnswer = { answers += it },
        )
    }

    @Test fun codeAndErrorMustBothReturnAndOnlyVerifiedRepairCanExit() = runBlocking {
        for (fixed in listOf(false, true)) {
            val d = Desk()
            d.alternating = true
            d.output = {
                val code = when {
                    fixed && d.prompts.last().contains("по кругу") -> d.inputs.first().replace("return tota", "return total")
                    d.inputs.size % 2 == 1 -> d.inputs.first().replace("return tota", "return tot")
                    else -> d.inputs.first()
                }
                flowOf(GenerationEvent.Token(code), GenerationEvent.Done)
            }
            val result = d.task.run()
            assertFalse(d.prompts.take(3).any { it.contains("по кругу") })
            assertTrue(d.prompts[3].contains("по кругу"))
            assertEquals(d.inputs.size - 1, d.limits.size)
            assertTrue(d.limits.all { it == 512 })
            if (fixed) {
                assertTrue(result is ToteResult.Success)
                assertEquals(4, d.limits.size)
                assertEquals(d.inputs.last(), d.snapshots.single())
            } else {
                assertTrue(result is ToteResult.HardStopped)
                assertEquals(9, d.limits.size)
                assertTrue(d.task.getDebugLog().contains("Повторился цикл"))
                assertTrue(d.snapshots.isEmpty())
            }
        }
    }

    @Test fun onlyVerifiedRepairSavesSnapshot() = runBlocking {
        val d = Desk()
        d.pending.submit("Как дела?")
        val result = d.task.run() as ToteResult.Success
        assertEquals(2, result.iterations)
        assertEquals(listOf(150, 512), d.limits)
        assertTrue("в работе" in d.answers.single())
        assertEquals(d.inputs.last(), d.snapshots.single())
        assertEquals(result.finalState.code, d.snapshots.single())
        assertTrue("12 из 512" in d.task.getDebugLog())
        assertFalse("return" in d.reports.single())
    }

    @Test fun permissionAndAvailabilityAreNotCompilerErrors() = runBlocking {
        for (refusal in listOf(CompileResult.Denied("закрытый путь"), CompileResult.Unavailable("закрытый путь"))) {
            val d = Desk()
            d.refused = refusal
            d.pending.submit("Вопрос")
            val result = d.task.run() as ToteResult.Evacuated
            assertEquals(1, result.iterations)
            assertEquals(0, result.distinctFailures)
            assertEquals(1, d.inputs.size)
            assertTrue(d.limits.isEmpty() && d.snapshots.isEmpty())
            assertEquals("Вопрос", d.pending.poll())
            assertFalse("закрытый путь" in d.reports.single())
        }
    }

    @Test fun brokenOrEmptyGenerationNeverReachesCompiler() = runBlocking {
        val token = GenerationEvent.Token("чужой фрагмент")
        for ((end, events) in listOf(
            GenerationEnd.WATCHDOG_CRITICAL to flowOf(token),
            GenerationEnd.WATCHDOG_TIMEOUT to flowOf(token, GenerationEvent.Done),
            GenerationEnd.ENGINE_ERROR to flowOf(token, GenerationEvent.Error("закрытый путь")),
            GenerationEnd.COMPLETED to flowOf(token),
            GenerationEnd.COMPLETED to flowOf(GenerationEvent.Done),
        )) {
            val d = Desk()
            d.end = end
            d.output = { events }
            val result = d.task.run() as ToteResult.Evacuated
            assertEquals(d.inputs.single(), result.lastState.code)
            assertEquals(listOf(512), d.limits)
            assertTrue(d.snapshots.isEmpty())
            assertFalse("чужой фрагмент" in d.reports.single() || "закрытый путь" in d.reports.single())
        }
    }

    @Test fun cancellationNeverSavesFailureOrSnapshot() = runBlocking {
        for (end in listOf(GenerationEnd.STOPPED_BY_CALLER, GenerationEnd.CANCELLED, GenerationEnd.RUNNING)) {
            val d = Desk()
            d.end = end
            if (end == GenerationEnd.RUNNING) d.output = { flow { throw CancellationException("стоп") } }
            assertTrue(runCatching { d.task.run() }.exceptionOrNull() is CancellationException)
            assertTrue(d.snapshots.isEmpty() && d.reports.isEmpty())
            assertEquals(1, d.inputs.size)
        }
    }

    @Test fun interruptedQueryCannotLeakPartialTextOrStartAnotherGeneration() = runBlocking {
        val d = Desk()
        d.pending.submit("Как дела?")
        val normal = d.output
        d.output = { flowOf(GenerationEvent.Token("неполный ответ")) }
        d.end = GenerationEnd.WATCHDOG_TIMEOUT
        assertTrue(d.task.run() is ToteResult.Evacuated)
        assertFalse("неполный ответ" in d.answers.single())
        assertEquals(listOf(150), d.limits)
        d.output = normal
        d.end = GenerationEnd.COMPLETED
        assertTrue(d.task.run() is ToteResult.Success)
        assertEquals(listOf(150, 512), d.limits)
    }

    @Test fun criticalZoneKeepsPendingQuestionAndSkipsGeneration() = runBlocking {
        val d = Desk()
        d.zone.value = SafetyZone.CRITICAL
        d.pending.submit("Вопрос")
        assertTrue(d.task.run() is ToteResult.Evacuated)
        assertTrue(d.limits.isEmpty())
        assertEquals("Вопрос", d.pending.poll())
    }

    @Test fun bytecodeNeedsTwoValidMeasurementsOnlyInGrayZone() = runBlocking {
        val gray = ShrinkResult("f", 10, 4, 0.6, ShrinkVerdict.NEEDS_CONFIRMATION, "до", "после")
        val reads = mutableListOf<String>()
        var first: BytecodeMeasurement = BytecodeMeasurement.Denied("отказ")
        var second: BytecodeMeasurement = BytecodeMeasurement.Success(90)
        val test = BytecodeShrinkEscalator { source ->
            reads += source
            if (source == "до") first else second
        }
        val clean = gray.copy(verdict = ShrinkVerdict.CLEAN)
        assertEquals(clean, test.refine(clean))
        assertTrue(reads.isEmpty())
        assertEquals(gray, test.refine(gray))
        assertEquals(listOf("до"), reads)
        first = BytecodeMeasurement.Success(100)
        reads.clear()
        assertEquals(ShrinkVerdict.CLEAN, test.refine(gray).verdict)
        assertEquals(listOf("до", "после"), reads)
        second = BytecodeMeasurement.Success(40)
        assertEquals(ShrinkVerdict.SUSPICIOUS, test.refine(gray).verdict)
        second = BytecodeMeasurement.Success(0)
        assertEquals(gray, test.refine(gray))
    }

    @Test fun finalVerificationCanAlsoBeRefused() = runBlocking {
        val cycle = ToteEngine<Int>(
            test = StepTest { value ->
                if (value == 1) throw StepUnavailable("нет допуска")
                StepOutcome(false, false, "start")
            },
            operate = StepOperate { _, _ -> 1 }, watchdog = Desk(), maxIterations = 1, verifyLastOperation = true,
        )
        val result = cycle.run(0) as ToteResult.Evacuated
        assertEquals(1, result.lastState)
        assertEquals("нет допуска", result.reason)
    }
}
