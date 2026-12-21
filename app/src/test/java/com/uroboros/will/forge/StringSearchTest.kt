package com.uroboros.will.forge

import org.junit.Assert.*
import org.junit.Test

class StringSearchTest {
    @Test fun recoverEveryRuleOnMixedTextAndCheckOtherInputs() {
        val distinct = mutableSetOf<String>()
        val inputs = listOf(" Ёж и ёж ", "_Ё_е_", "  Эхо_ ё ", "Straße İ", "")
        for (trim in listOf(false, true)) for (mode in 0..2)
            for (fold in listOf(false, true)) for (spaces in listOf(false, true)) {
                fun expect(x: String): String {
                    var s = if (trim) x.trim() else x
                    if (mode == 1) s = s.lowercase()
                    if (mode == 2) s = s.uppercase()
                    if (fold) s = s.replace("ё", "е").replace("Ё", "Е")
                    if (spaces) s = s.replace(" ", "_")
                    return s
                }
                val rows = inputs.map { StringExamples.Case(it, expect(it)) }
                val result = StringSearch.find(rows)
                assertEquals(ForgeCore.Decision.UNIQUE, result.decision)
                val code = requireNotNull(result.program).code
                distinct += code
                val apply = requireNotNull(StringExamples.parse(code))
                for (other in listOf(" Нижний_Новгород ", " Ё Е ё е ", " _ ", "A B", "ёж🐾"))
                    assertEquals(code, expect(other), apply(other))
                for (limit in 0 until result.spent) {
                    val cut = StringSearch.find(rows, limit)
                    assertEquals(ForgeCore.Decision.BUDGET, cut.decision)
                    assertNull(cut.program)
                    assertTrue(cut.spent <= limit)
                }
            }
        assertEquals(24, distinct.size)
    }

    @Test fun twoDifferentPredictionsSufficeEvenWhenAllRulesFit() {
        val r = StringSearch.find(StringExamples.rows("«1» → «1», «2» → «2»")!!)
        assertEquals(ForgeCore.Decision.AMBIGUOUS, r.decision)
        assertEquals(24, r.meeting.trial.candidates)
        assertEquals(2, r.meeting.trial.evaluations)
        assertEquals("« Ёж и ёж »", r.question)
        assertTrue(r.spent <= ForgeCore.Profile.MOBILE.budget)
        assertNull(r.program)
        val none = StringSearch.find(StringExamples.rows("«а» → «я», «е» → «ы»")!!)
        assertEquals(ForgeCore.Decision.EXHAUSTED, none.decision)
        assertNull(none.program)
    }
}
