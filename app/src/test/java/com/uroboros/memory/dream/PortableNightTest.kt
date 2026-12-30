package com.uroboros.memory.dream

import com.uroboros.llm.ConversationHistory
import com.uroboros.llm.ConversationJournal.Turn
import com.uroboros.llm.GenerationEnd
import com.uroboros.llm.JournalArchiveTurn
import com.uroboros.llm.ModelGateway
import com.uroboros.llm.ModelReply
import com.uroboros.llm.RecordSplit
import com.uroboros.memory.RecordChunks
import com.uroboros.safety.HomeEvents.Work
import java.lang.reflect.Proxy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PortableNightTest {
    @Test fun liveHistoryFirstThenOnlyLastArchiveInTurnOrder() = runBlocking {
        val live = listOf(Turn("текст", "ответ", "вопрос"))
        var history = live
        var archive: List<JournalArchiveTurn>? = null
        var reads = 0
        val reader = object : ConversationHistory {
            override fun history() = history
            override suspend fun readArchive(): List<JournalArchiveTurn>? {
                reads++
                return archive
            }
        }
        assertEquals(ConversationHistory.LastTalk(live, null), reader.lastTalk())
        assertEquals(0, reads)
        history = emptyList()
        assertNull(reader.lastTalk())
        archive = emptyList()
        assertEquals(ConversationHistory.LastTalk(emptyList(), null), reader.lastTalk())
        fun row(group: Int, turn: Int) = JournalArchiveTurn(group, turn, "текст", "ответ",
            "вопрос $turn", "[]", 0, "test", 0, null, turn.toLong(), null, null, null)
        archive = listOf(row(4, 2), row(2, 8), row(4, 1))
        val last = checkNotNull(reader.lastTalk())
        assertEquals(4, last.archiveIndex)
        assertEquals(listOf(1L, 2L), last.turns.map { it.at })
    }

    @Test fun mirrorStoresOnlyCompletedPredictions() = runBlocking {
        val saved = mutableListOf<MirrorVariant>()
        val dao = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(MirrorDao::class.java)) { _, method, args ->
            check(method.name == "insertAll")
            saved.addAll((args[0] as List<*>).map { it as MirrorVariant })
            Unit
        } as MirrorDao
        val talk = ConversationHistory.LastTalk(listOf(Turn("скрытые данные", "привет", "добрый день")), null)
        var calls = 0
        var result: ModelReply = ModelReply.Interrupted(GenerationEnd.WATCHDOG_TIMEOUT, "перерыв")
        val engine = ModelGateway { messages, budget, read, work ->
            calls++
            check(work == Work.MIRROR && read == null && budget == MirrorStep.ANSWER_TOKENS)
            check("скрытые данные" !in messages.last().second)
            result
        }
        suspend fun night(why: String? = null) = MirrorStep.run(dao, engine, 1, talk, false) { why }
        night("защита")
        assertEquals(0, calls)
        assertTrue("перерыв" in night())
        result = ModelReply.Completed("")
        night()
        assertTrue(saved.isEmpty())
        result = ModelReply.Completed("Расскажи про рубанки")
        night()
        assertEquals(listOf("Расскажи про рубанки"), saved.map { it.text })
        assertEquals(3, calls)
    }

    @Test fun repeatedNightAfterRestartUsesTheReceiptUntilThereIsAReply() = runBlocking {
        var untouched = true
        var calls = 0
        var stored: String? = null
        val dao = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(MirrorDao::class.java)) { _, method, _ ->
            when (method.name) {
                "insertAll" -> Unit
                "awaitingFirstReply" -> untouched
                else -> error(method.name)
            }
        } as MirrorDao
        val talk = ConversationHistory.LastTalk(listOf(Turn("скрыто", "привет", "добрый день", at = 1L)), null)
        val model = ModelGateway { _, _, _, _ ->
            calls++
            ModelReply.Completed("Расскажи про ремонт рубанка")
        }
        suspend fun night(at: Long) = MirrorStep.run(dao, model, at, talk, true,
            ledger = MirrorPending({ stored }, { stored = it })) { null }
        night(2L)
        assertTrue(night(3L).contains("ждёт первой реплики"))
        assertEquals(1, calls)
        untouched = false
        night(4L)
        assertEquals(2, calls)
    }

    @Test fun cacheEndsAtTheFirstStopAndRemainsOptional() = runBlocking {
        val store = object : RecordSplit.Cache {
            override var on = false
            override var nightLine: String? = null
            override suspend fun candidates() = List(RecordChunks.BATCH + 1) {
                RecordChunks.Candidate("автор", "событие $it", 0L)
            }
        }
        var batches = 0
        val builder = RecordSplit.Builder { lines, finish ->
            assertFalse(finish)
            assertEquals(RecordChunks.BATCH, lines.size)
            batches++
            RecordSplit.Build(stopped = true)
        }
        suspend fun night() = RecordChunkStep.run(store, builder, 1_000_000_000L) { null }
        night()
        assertEquals(0, batches)
        store.on = true
        val outcome = night()
        assertEquals(outcome, store.nightLine)
        assertEquals(1, batches)
    }
}
