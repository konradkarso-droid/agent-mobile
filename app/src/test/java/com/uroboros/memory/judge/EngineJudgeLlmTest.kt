package com.uroboros.memory.judge

import com.dark.gguf_lib.models.GenerationEvent
import com.uroboros.llm.GenerationEnd
import com.uroboros.llm.LiveReadOrder
import com.uroboros.llm.ModelGateway
import com.uroboros.llm.ModelReply
import com.uroboros.llm.collectModelReply
import com.uroboros.safety.HomeEvents.Work
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class EngineJudgeLlmTest {
    @Test fun rolesBudgetAndLiveReadSurviveTheAdapter() = runBlocking {
        val read = LiveReadOrder(2, "", 3)
        val engine = ModelGateway { messages, tokens, order, work ->
            assertEquals(listOf("system" to "задача", "user" to "вход"), messages)
            assertEquals(2, tokens)
            assertSame(read, order)
            assertEquals(Work.JUDGE, work)
            flowOf(GenerationEvent.Progress(0.1f), GenerationEvent.Token(" "),
                GenerationEvent.Token("1"), GenerationEvent.Done)
                .collectModelReply({ GenerationEnd.COMPLETED }, { error("штатный ответ") })
        }
        assertEquals(" 1", EngineJudgeLlm(engine, work = Work.JUDGE).answer("задача", "вход", read))
    }

    @Test fun emptyCompletionLeavesThePairUnreadable() = runBlocking {
        val requests = mutableListOf<String>()
        val llm = EngineJudgeLlm(ModelGateway { messages, _, read, work ->
            requests += messages.last().second
            assertNull(read)
            assertEquals(Work.MEMORY, work)
            flowOf(GenerationEvent.Done).collectModelReply({ GenerationEnd.COMPLETED }, { "" })
        })
        val result = MemoryJudge.judge(llm, "а", "б")
        assertEquals(MemoryJudge.Verdict.UNREADABLE, result.verdict)
        assertEquals(listOf(MemoryJudge.request("а", "б"), MemoryJudge.request("б", "а")), requests)
    }

    @Test fun incompleteFirstVoteCannotReachTheOtherOrder() = runBlocking {
        for (end in GenerationEnd.values().filterNot { it == GenerationEnd.COMPLETED }) {
            var calls = 0
            val llm = EngineJudgeLlm(ModelGateway { _, _, _, _ ->
                calls++
                flowOf(GenerationEvent.Token("1")).collectModelReply({ end }, { "прервано" })
            })
            val error = runCatching { MemoryJudge.judge(llm, "а", "б") }.exceptionOrNull()
            assertEquals(end, (error as JudgeGenerationException).end)
            assertEquals("прервано", error.message)
            assertEquals(1, calls)
        }
    }

    @Test fun completedFlagCannotRepairBrokenStream() = runBlocking {
        suspend fun collect(vararg events: GenerationEvent) = flowOf(*events)
            .collectModelReply({ GenerationEnd.COMPLETED }, { "" }) as ModelReply.Interrupted
        val one = GenerationEvent.Token("1")
        assertEquals(GenerationEnd.UNEXPLAINED, collect(one).end)
        assertEquals(GenerationEnd.ENGINE_ERROR, collect(one, GenerationEvent.Done, one).end)
        assertEquals(ModelReply.Interrupted(GenerationEnd.ENGINE_ERROR, "сбой"),
            collect(one, GenerationEvent.Error("сбой"), GenerationEvent.Done))
    }

    @Test fun cancellationRemainsCancellation() = runBlocking {
        val stop = CancellationException("стоп")
        val llm = EngineJudgeLlm(ModelGateway { _, _, _, _ -> throw stop })
        assertSame(stop, runCatching { llm.answer("а", "б") }.exceptionOrNull())
    }
}
