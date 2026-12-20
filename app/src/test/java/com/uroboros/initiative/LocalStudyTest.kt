package com.uroboros.initiative

import com.uroboros.memory.dream.Gaps
import com.uroboros.memory.dream.Mirror
import com.uroboros.memory.dream.MirrorVariant
import org.junit.Assert.*
import org.junit.Test

class LocalStudyTest {
    private val turn = Gaps.Turn("Какая колодка рубанка?", "Не знаю, какая колодка рубанка.", 1)
    private fun variant(text: String, excluded: String = "") = MirrorVariant(
        nightAt = 1, kind = "NEXT", text = text, fromTurn = 1, toTurn = 3,
        excludedStems = excluded, repliesSeen = Mirror.CHECK_WINDOW,
    )

    @Test fun oneSessionTwoStepsNoWorkAfterExpiryOrClockRollback() {
        assertNull(LocalStudy.next(0, 100, false, false))
        assertNull(LocalStudy.next(100, 99, false, false))
        assertNull(LocalStudy.next(100, 100 + LocalStudy.TERM, true, false))
        assertEquals(LocalStudy.Step.MIRROR, LocalStudy.next(100, 100, false, false))
        assertEquals(LocalStudy.Step.GAP, LocalStudy.next(100, 101, true, false))
        assertNull(LocalStudy.next(100, 102, true, true))
    }

    @Test fun missedImpossibleAndUnfinishedPredictionsAreDifferent() {
        val ok = variant("Деревянная колодка рубанка")
        val impossible = ok.copy(excludedStems = Mirror.joinStems(
            com.uroboros.memory.RiskTrigger.significantStems(ok.text)))
        val rows = listOf(ok, impossible, variant("Рубанок"), ok.copy(repliesSeen = 1),
            ok.copy(fulfilledAt = 2, repliesSeen = 1))
        assertEquals(LocalStudy.Score(4, 2, 1, 0), LocalStudy.mirror(rows))
        assertEquals(1, LocalStudy.mirror(listOf(impossible.copy(fulfilledAt = 2))).inconsistent)
        assertEquals(0, LocalStudy.mirror(emptyList()).closed)
        assertEquals(LocalStudy.VARIANTS, LocalStudy.mirror(List(500) { ok }).closed)
    }

    @Test fun oneReplyCanSettleSeveralPredictionsButCountsOnce() {
        val hit = variant("Деревянная колодка рубанка").copy(fulfilledAt = 42L)
        val score = LocalStudy.mirror(listOf(hit, hit.copy(nightAt = 2L), hit.copy(fulfilledAt = 43L)))
        assertEquals(3, score.hits)
        assertEquals(2, score.replyEvents)
        assertTrue("моментов ответа с совпадением 2" in score.report())
    }

    @Test fun skipClosedPersonalAskedAndForbidden() {
        assertNotNull(LocalStudy.topic(listOf(turn)) { false })
        assertNull(LocalStudy.topic(listOf(turn)) { true })
        assertNull(LocalStudy.topic(listOf(turn, Gaps.Turn("Колодка рубанка деревянная.", "Спасибо.", 1))) { false })
        assertNull(LocalStudy.topic(listOf(Gaps.Turn("Что знаешь обо мне?", "Нет информации о вас.", 1))) { false })
        assertNull(LocalStudy.topic(listOf(turn.copy(answer = turn.answer + " А какая колодка рубанка?"))) { false })
        assertNull(LocalStudy.topic(listOf(turn) + List(LocalStudy.TURNS) { Gaps.Turn("Что?", "Да.", 1) }) { false })
    }

    @Test fun twoHostsAndDifferentExcerptsAreRequired() {
        val topic = LocalStudy.topic(listOf(turn)) { false }!!
        val a = LocalStudy.Page("https://a.example/doc", "Колодка рубанка бывает деревянной.")
        val b = LocalStudy.Page("https://b.example/doc", "Колодка рубанка бывает металлической.")
        val pages = listOf(a, b.copy(url = "https://www.a.example/test"), a.copy(url = "https://c.example"),
            b.copy(url = "file:///test"), b.copy(body = "Колодка бывает разной."), b)
        val hits = LocalStudy.matches(topic, pages)
        assertEquals(listOf(a.url, b.url), hits.map { it.url })
        assertTrue("остаётся открытым" in LocalStudy.report(topic, hits))
        assertEquals(1, LocalStudy.matches(topic, List(LocalStudy.PAGES) { a } + b).size)
        assertTrue(LocalStudy.matches(topic, emptyList()).isEmpty())
    }
}
