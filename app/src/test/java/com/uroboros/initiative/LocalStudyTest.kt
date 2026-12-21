package com.uroboros.initiative

import com.uroboros.memory.dream.Gaps
import com.uroboros.memory.dream.Mirror
import com.uroboros.memory.dream.MirrorVariant
import com.uroboros.memory.nav.LemmaDictionary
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

    @Test fun ordinaryMissesAreSeparateFromUncheckableGuesses() {
        val report = LocalStudy.Score(128, 58, 0, 0).report()
        assertTrue("70" in report)
        assertTrue("58 из 128" in report)
        assertTrue("Совпадений — 0" in report)
        val conflict = LocalStudy.Score(1, 1, 1, 1).report()
        assertTrue("расходятся" in conflict)
        assertFalse("не совпало" in conflict)
    }

    @Test fun vagueQuestionDoesNotSendAnAdverbToTheIndex() {
        val vague = Gaps.Turn("Подскажи, когда точно это случилось?", "Не знаю точно, когда это случилось.", 1)
        assertTrue(Gaps.of(listOf(vague)).isNotEmpty())
        assertNull(LocalStudy.topic(listOf(vague)) { false })
        assertEquals(turn.question, LocalStudy.topic(listOf(turn, vague)) { false }?.question)
        assertNull(LocalStudy.topic(listOf(turn, vague)) { it == turn.question })
    }

    @Test fun sharedSubjectMustComeFromTheAdmissionAndMayBeOneName() {
        val dictionary = LemmaDictionary.read(sequenceOf(
            "LEM1", "T 1", "NOUN", "E 1", "||0", "P 1", "|0", "S 1", "0байкал 0",
        ))
        val lake = Gaps.Turn("Где точно Байкал?", "Не знаю, где точно Байкал.", 1)
        val topic = LocalStudy.topic(listOf(lake), dictionary) { false }!!
        assertEquals(listOf("байкал"), topic.terms)
        assertNull(LocalStudy.topic(listOf(lake.copy(answer = "Не знаю точно.")), dictionary) { false })
        assertTrue(LocalStudy.matches(topic, listOf(LocalStudy.Page("https://a.example", "Точно такие же условия."))).isEmpty())
        val term = Gaps.Turn("Что такое Kotlin?", "Не знаю, что такое Kotlin.", 1)
        assertEquals(listOf("kotlin"), LocalStudy.topic(listOf(term)) { false }!!.terms)
    }

    @Test fun sourcesStayIdentifiableAndEncodedSeparatorsRemainEncoded() {
        val topic = LocalStudy.topic(listOf(turn)) { false }!!
        val url = "https://a.example/Рубанок"
        val reserved = "https://b.example/doc%2Fpage"
        val pages = listOf(
            LocalStudy.Page(java.net.URI(url).toASCIIString(), "Колодка рубанка из дерева."),
            LocalStudy.Page(reserved, "Колодка рубанка из металла."),
        )
        val report = LocalStudy.report(topic, LocalStudy.matches(topic, pages))
        assertTrue(url in report)
        assertTrue(reserved in report)
        assertTrue("колодка, рубанка" in report)
    }
}
