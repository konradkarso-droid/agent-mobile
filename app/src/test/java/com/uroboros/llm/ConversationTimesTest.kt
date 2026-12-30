package com.uroboros.llm

import com.uroboros.gate.OwnerFirst
import com.uroboros.initiative.FirstOfSources
import com.uroboros.initiative.GapSource
import com.uroboros.initiative.InitiativeDecision
import com.uroboros.initiative.InitiativeSource
import com.uroboros.llm.ConversationTimes.Moment
import com.uroboros.llm.ConversationTimes.Snapshot
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.util.TimeZone

class ConversationTimesTest {
    private val hour = 3_600_000L
    private val week = 7 * 24 * hour
    private val now = Moment(1_800_000_000_000, 2 * week, 4)
    private fun ago(ms: Long) = Moment(now.at - ms, now.elapsed - ms, now.boot)
    private val turns = object : ConversationHistory {
        override fun history() = emptyList<ConversationJournal.Turn>()
        override suspend fun readArchive() = emptyList<JournalArchiveTurn>()
    }

    @Test fun aRecentPrivateAnswerAlsoResetsTheFallback() = runBlocking {
        val previous = ConversationTimes.Initiative(ago(week / 2), "вопрос")
        val local = Snapshot(ago(week), previous)
        val reply = ago(2 * hour).copy(eventAt = now.at - 2 * week)
        assertTrue(OwnerFirst.matchesTurn(previous.at, previous.at))
        assertTrue(local.withReply(ago(week)).waiting)
        assertTrue(local.withReply(previous.moment).waiting)
        assertSame(local, local.withReply(null))
        val merged = local.withReply(reply)
        assertTrue(local.waiting)
        assertFalse(merged.waiting)
        assertEquals(2 * hour, merged.owner!!.silenceUntil(now))
        val source = FirstOfSources(emptyList())
        val offer = source.offer(GapSource(turns, merged.owner!!.silenceUntil(now)))
        assertTrue(offer is InitiativeSource.Offer.Silent)
        assertTrue((offer as InitiativeSource.Offer.Silent).reason.contains("2 ч из 24"))
        val later = source.offer(GapSource(turns, 24 * hour)) as InitiativeSource.Offer.Say
        assertTrue(later.gapQuestion)
        assertFalse(later.line.contains("24"))
        assertEquals(ago(hour), Snapshot(ago(hour), previous).withReply(reply).owner)
    }

    @Test fun clockJumpsNeverInventAWeekOrUnlockAnotherMessage() {
        for (jump in listOf(-week, week)) {
            val changed = now.copy(at = now.at + jump)
            val recent = ago(hour / 2)
            assertEquals(hour / 2, recent.silenceUntil(changed))
            val earlier = ConversationTimes.Initiative(ago(hour), "вопрос")
            assertFalse(Snapshot(changed, earlier).waiting)
            assertTrue(Snapshot(recent, ConversationTimes.Initiative(changed, "другой")).waiting)
            val inputs = InitiativeDecision.Inputs(false, false, true, null, false, null, recent.at,
                null, changed.at, null, true, recent.silenceUntil(changed), false)
            assertEquals(InitiativeDecision.Kind.SILENCE_SHORT, InitiativeDecision.check(inputs)?.kind)
        }
    }

    @Test fun processRestartTimeZoneAndNewBoot() {
        val stored = mapOf("reply" to ago(week).at, "reply/elapsed" to ago(week).elapsed, "reply/boot" to 4,
            "reply/event" to (now.at + week))
        val loaded = ConversationTimes.moment(stored, "reply")!!
        val oldZone = TimeZone.getDefault()
        try {
            for (id in listOf("Pacific/Honolulu", "Asia/Tokyo")) {
                TimeZone.setDefault(TimeZone.getTimeZone(id))
                assertEquals(week, loaded.silenceUntil(now))
            }
        } finally {
            TimeZone.setDefault(oldZone)
        }
        assertEquals(hour, loaded.silenceUntil(now.copy(boot = 5, elapsed = hour)))
        assertEquals(0L, loaded.silenceUntil(now.copy(boot = 5, at = now.at - 2 * week)))
        val legacy = ConversationTimes.moment(mapOf("reply" to ago(hour).at), "reply")!!
        assertEquals(hour, legacy.silenceUntil(now))
        assertEquals(0L, legacy.copy(at = now.at + hour).silenceUntil(now))
        assertNull(ConversationTimes.moment(emptyMap<String, Long>(), "reply"))
    }
}
