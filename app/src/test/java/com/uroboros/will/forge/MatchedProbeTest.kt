package com.uroboros.will.forge

import com.uroboros.will.forge.ForgeCore.MatchedProbe
import com.uroboros.will.forge.ForgeCore.MatchedProbe.Effect
import org.junit.Test

class MatchedProbeTest {
    private val a = MatchedProbe.Trial("volume@1", "первая", mapOf("a" to "12", "b" to "3"), false)
    private val b = a.copy(source = "вторая", conditions = mapOf("b" to "3", "a" to "13"), failed = true)

    @Test fun compareOnlyMatchedObservations() {
        check(MatchedProbe.compare(a, b, "a") == Effect.APPEARED)
        check(MatchedProbe.compare(b, a, "a") == Effect.CLEARED)
        check(MatchedProbe.compare(a, b.copy(failed = false), "a") == Effect.BOTH_PASS)
        check(MatchedProbe.compare(a.copy(failed = true), b, "a") == Effect.BOTH_FAIL)
    }

    @Test fun noMeasurementIsNotAConfirmation() {
        check(MatchedProbe.compare(a, b.copy(failed = null), "a") == Effect.UNOBSERVED)
        check(MatchedProbe.compare(a.copy(failed = null), b, "a") == Effect.UNOBSERVED)
    }

    @Test fun cannotCancelDifferentRevisionsRepeatedSourcesOrOtherConditions() {
        for (invalid in listOf(b.copy(key = "volume@2"), b.copy(source = a.source), b.copy(source = ""),
            b.copy(conditions = a.conditions), b.copy(conditions = mapOf("a" to "13")),
            b.copy(conditions = b.conditions + ("c" to "0")),
            b.copy(conditions = b.conditions + ("b" to "4")), b.copy(conditions = b.conditions + ("a" to ""))))
            check(MatchedProbe.compare(a, invalid, "a") == Effect.INCOMPARABLE)
        check(MatchedProbe.compare(a, b, "c") == Effect.INCOMPARABLE)
        check(MatchedProbe.compare(a, b, "b") == Effect.INCOMPARABLE)
    }
}
