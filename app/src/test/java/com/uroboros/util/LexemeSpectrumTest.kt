package com.uroboros.util

import org.junit.Assert.*
import org.junit.Test

class LexemeSpectrumTest {
    @Test fun grammarLikeExpectationIsCountedNotHardCoded() {
        val trainer = LexemeSpectrum.Trainer()
        trainer.accept(listOf("INTEGER_LITERAL", "MUL", "INTEGER_LITERAL"))
        trainer.accept(listOf("INTEGER_LITERAL", "MUL", "IDENTIFIER"))
        trainer.accept(listOf("INTEGER_LITERAL", "MUL", "INTEGER_LITERAL"))
        val spectrum = trainer.snapshot()
        val prediction = spectrum.predict("INTEGER_LITERAL", "MUL")
        assertEquals(2, prediction.contextLength)
        assertEquals(3L, prediction.observations)
        assertEquals("INTEGER_LITERAL", prediction.expected)
        assertEquals(listOf("INTEGER_LITERAL", "IDENTIFIER"), prediction.candidates.map { it.token })
        assertEquals(1, spectrum.predict("UNSEEN", "MUL").contextLength)
        assertNull(spectrum.predict("MUL", "NOT_A_TOKEN").expected)
    }

    @Test fun tiesAndMissingContextsAreSeparateFromWrongPredictions() {
        val trainer = LexemeSpectrum.Trainer()
        trainer.accept(listOf("A", "B"))
        trainer.accept(listOf("A", "C"))
        val spectrum = trainer.snapshot()
        assertNull(spectrum.predict(LexemeSpectrum.START, "A").expected)
        val points = mutableListOf<LexemeSpectrum.Point>()
        val score = spectrum.evaluate(listOf("A", "Z"), points::add)
        assertEquals(LexemeSpectrum.Comparison.MATCH, points[0].comparison)
        assertEquals(LexemeSpectrum.Comparison.TIE, points[1].comparison)
        assertEquals(LexemeSpectrum.Comparison.UNKNOWN, points[2].comparison)
        assertEquals(LexemeSpectrum.Score(matches = 1, ties = 1, unknown = 1), score)
    }

    @Test fun codeUnitsDoNotInventCrossBoundaryTransitions() {
        val trainer = LexemeSpectrum.Trainer()
        trainer.accept(listOf("A"))
        trainer.accept(listOf("B"))
        val spectrum = trainer.snapshot()
        assertEquals(LexemeSpectrum.END, spectrum.predict(LexemeSpectrum.START, "A").expected)
        assertEquals(setOf("A", "B"), spectrum.lexemes().map { it.token }.toSet())
        assertNull(spectrum.predict("A", LexemeSpectrum.END).expected)
    }

    @Test fun evaluationCannotLearnFromItsOwnAnswersOrChangeOldSnapshot() {
        val trainer = LexemeSpectrum.Trainer()
        trainer.accept(listOf("A", "B"))
        val frozen = trainer.snapshot()
        val before = frozen.contexts()
        repeat(3) { frozen.evaluate(listOf("A", "C")) }
        trainer.accept(listOf("A", "C"))
        trainer.accept(listOf("A", "C"))
        assertEquals(before, frozen.contexts())
        assertEquals("B", frozen.predict(LexemeSpectrum.START, "A").expected)
        assertEquals("C", trainer.snapshot().predict(LexemeSpectrum.START, "A").expected)
    }

    @Test fun firstTokenOfUnseenUnitHasNoForecastWithoutTraining() {
        val empty = LexemeSpectrum.Trainer().snapshot()
        assertEquals(LexemeSpectrum.Score(unknown = 2), empty.evaluate(listOf("fun")))
    }

    @Test(expected = IllegalArgumentException::class)
    fun noSilentEmptyUnit() {
        LexemeSpectrum.Trainer().snapshot().evaluate(emptyList())
    }
}
