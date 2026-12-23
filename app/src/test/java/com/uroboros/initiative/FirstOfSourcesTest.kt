package com.uroboros.initiative

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class FirstOfSourcesTest {
    @Test fun firstQuestionWinsWithoutSendingDuringSelection() = runBlocking {
        var sent = false
        val question = InitiativeSource.Offer.Say("вопрос", "обещание", { sent = true }, {})
        val choices = FirstOfSources(listOf(
            object : InitiativeSource {
                override suspend fun offer() = InitiativeSource.Offer.Silent("пусто")
            },
            object : InitiativeSource {
                override suspend fun offer() = question
            },
            object : InitiativeSource {
                override suspend fun offer(): InitiativeSource.Offer = error("лишний источник")
            }
        ))
        val selected = choices.offer()
        assertSame(question, selected)
        assertFalse(sent)
    }
}
