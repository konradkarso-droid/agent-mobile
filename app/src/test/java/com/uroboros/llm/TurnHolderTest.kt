package com.uroboros.llm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * Строка «чей ход» для экрана. Проверяется только сборка текста: сам замок
 * живёт в [ConversationTurns] и без движка в тесте не собирается.
 */
class TurnHolderTest {

    private val clock: (Long) -> String = { "14:03" }

    @Test
    fun `чужой ход без нашего называется по имени и со временем`() {
        assertEquals("Идёт ход: телеграм · с 14:03", TurnHolder("телеграм", 1L).line(waiting = false, clock))
    }

    @Test
    fun `наш ход нажат, замок держит чужой - экран стоит в очереди`() {
        assertEquals(
            "Жду очереди. Идёт ход: телеграм · с 14:03",
            TurnHolder("телеграм", 1L).line(waiting = true, clock),
        )
    }

    @Test
    fun `имя экрана отличимо от любого чужого`() {
        assertNotEquals(TurnHolder.SCREEN, "телеграм")
        assertNotEquals(TurnHolder.SCREEN, "перенос на этот телефон")
    }
}
