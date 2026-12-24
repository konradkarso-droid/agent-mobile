package com.uroboros.memory.judge

import com.uroboros.memory.Sticker
import com.uroboros.memory.judge.lab.ForgeReview
import com.uroboros.memory.nav.TestVerbs
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class CourtShadowTest {
    private val a = Sticker(id = 12345, content = "Я это говорил.")
    private val b = Sticker(id = 67890, content = "Я такого не говорил.")
    private val c = Sticker(id = 54321, content = "Я говорил об этом.")
    private val dispute = MemoryJudge.Verdict.DISPUTE.name
    private val other = MemoryJudge.Verdict.NO_DISPUTE.name
    private fun CourtShadow.read() = review(TestVerbs.lemmas, null, { true }, { 0L })

    @Test fun countsActualRequestsSeparatelyFromSkippedLayerReads() {
        val shadow = CourtShadow()
        repeat(4) { shadow.textRequest() }
        val cost = shadow.cost(7, 1)
        assertTrue(cost.contains("Запросов текста 4 · чтений слоя 7"))
        assertTrue(cost.contains("Пропущено обратных чтений слоя · 1"))
        assertFalse(cost.contains("мс"))
    }

    @Test fun oneQuestionForOneSourceWithoutUsingHumanMarksAsEvidence() {
        val shadow = CourtShadow()
        shadow.saved(a, b, '1', '1', dispute, HumanVerdict.MISS.name)
        shadow.saved(c, a, '1', '1', dispute, HumanVerdict.CONFIRMED.name)
        val r = shadow.read()
        assertEquals(2, r.checked)
        assertEquals(1, r.repeats)
        assertEquals(a.id, r.questions.single().link)
        assertEquals(ForgeReview.Check.LINK, r.questions.single().check)
        assertEquals(1, r.flaggedMisses)
        assertEquals(1, r.flaggedConfirmed)
        assertEquals(r, shadow.read())
        for (row in listOf(a, b, c)) {
            assertFalse(r.summary().contains(row.id.toString()))
            assertFalse(r.detail().contains(row.content))
        }
    }

    @Test fun noCrossingBetweenEqualTextsWithDifferentIds() {
        val shadow = CourtShadow()
        shadow.saved(a, b, '4', '2', other)
        shadow.saved(a.copy(id = 1), b.copy(id = 2), '2', '4', other)
        val r = shadow.read()
        assertEquals(2, r.questions.size)
        assertEquals(0, r.repeats)
        assertTrue(r.questions.all { it.link == null })
    }

    @Test fun neverResurrectsUnavailableOrUnreadableRecords() {
        val shadow = CourtShadow()
        for (row in listOf(null, a, b.copy(rejectedAt = 1L), b.copy(reviewPending = true),
            b.copy(content = "а".repeat(JudgeRun.MAX_RECORD_CHARS + 1)))) {
            shadow.saved(a, row, '1', '1', dispute)
        }
        shadow.saved(a, b, '1', null, dispute)
        shadow.saved(a, b, '4', '?', other)
        shadow.saved(a, b, '1', '1', other)
        shadow.saved(a, b, '2', '2', other)
        val r = shadow.read()
        assertEquals(8, r.excluded)
        assertEquals(0, r.checked)
        assertTrue(r.questions.isEmpty())
    }

    @Test fun disputesComeFirstAndTruncationIsVisible() {
        val shadow = CourtShadow()
        repeat(CourtShadow.LIMIT + 3) { shadow.saved(a, b.copy(id = it + 1L), '4', '2', other) }
        shadow.saved(a, c, '1', '1', dispute, HumanVerdict.MISS.name)
        val r = shadow.read()
        assertEquals(CourtShadow.LIMIT, r.checked)
        assertEquals(CourtShadow.LIMIT + 4, r.candidates)
        assertEquals(1, r.misses)
        assertNotNull(r.stop)
    }

    @Test fun missingDictionaryProtectionAndTimeLimitDoNotInventAdvice() {
        val shadow = CourtShadow()
        shadow.saved(a, b, '1', '1', dispute)
        shadow.saved(a, c, '1', '1', dispute)
        assertEquals(0, shadow.review(null, null, { true }).checked)
        assertEquals(0, shadow.review(TestVerbs.lemmas, null, { false }).checked)
        var tick = 0
        val partial = shadow.review(TestVerbs.lemmas, null, { true }) {
            if (++tick <= 2) 0L else CourtShadow.BUDGET_NS
        }
        assertEquals(1, partial.checked)
        assertTrue(partial.stop.orEmpty().contains("времени"))
    }

    @Test(expected = CancellationException::class)
    fun cancellationIsNotATroubleWithData() {
        val shadow = CourtShadow()
        shadow.saved(a, b, '1', '1', dispute)
        shadow.review(TestVerbs.lemmas, null, { throw CancellationException() })
    }
}
