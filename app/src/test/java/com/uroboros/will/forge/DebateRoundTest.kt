package com.uroboros.will.forge

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Пины на дельтах редакций живого прогона спора 31.08.2026: план выгрузки
 * прошёл три ревизии; спор остановлен на NO_PROGRESS.
 */
class DebateRoundTest {

    private val rev1 = listOf("serialize", "export", "проверяемая выгрузка")
    private val rev2 = listOf("export", "serialize", "проверяемая выгрузка")
    private val rev3 = listOf("export", "serialize")

    @Test
    fun `rev1 к rev2 - тот же набор в другом порядке - REORDERED`() {
        assertEquals(DebateOutcome.REORDERED, DebateRound.outcome(rev1, rev2))
    }

    @Test
    fun `rev2 к rev3 - снята проверяемая выгрузка - STEP_REMOVED`() {
        assertEquals(DebateOutcome.STEP_REMOVED, DebateRound.outcome(rev2, rev3))
    }

    @Test
    fun `тождество плюс инвариант - INVARIANT_ADDED`() {
        assertEquals(
            DebateOutcome.INVARIANT_ADDED,
            DebateRound.outcome(rev3, rev3, listOf("стирание не идёт раньше выгрузки")),
        )
    }

    @Test
    fun `тождество - NO_PROGRESS - стоп спора`() {
        assertEquals(DebateOutcome.NO_PROGRESS, DebateRound.outcome(rev3, rev3))
    }

    @Test
    fun `нет материала для сравнения даже если добавлен инвариант`() {
        assertEquals(DebateOutcome.BOTH_EMPTY, DebateRound.outcome(emptyList(), emptyList()))
        assertEquals(DebateOutcome.BOTH_EMPTY, DebateRound.outcome(listOf("  "), listOf("\t"), listOf("проверить")))
        assertEquals(DebateOutcome.BOTH_EMPTY, DebateRound.outcome(emptyList(), emptyList(), listOf("проверить")))
    }

    @Test
    fun `одна пустая редакция сохраняет направление изменения`() {
        assertEquals(DebateOutcome.INVARIANT_ADDED, DebateRound.outcome(emptyList(), rev1))
        assertEquals(DebateOutcome.STEP_REMOVED, DebateRound.outcome(rev1, emptyList()))
    }
}
