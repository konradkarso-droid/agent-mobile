package com.uroboros.initiative

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class FirstOfSourcesTest {
    @Test fun noticeWinsWithoutGeneratingOrPublishingDuringSelection() = runBlocking {
        var published = false
        var shown = false
        val notice = InitiativeSource.Offer.Notice("дом") { show ->
            published = true
            show("Телефон")
            "Телефон"
        }
        val choices = FirstOfSources(listOf(
            object : InitiativeSource {
                override suspend fun offer() = InitiativeSource.Offer.Silent("пусто")
            },
            object : InitiativeSource {
                override suspend fun offer() = notice
            },
            object : InitiativeSource {
                override suspend fun offer(): InitiativeSource.Offer = error("лишний источник")
            }
        ))
        val selected = choices.offer()
        assertSame(notice, selected)
        assertFalse(published)
        assertEquals("Телефон", (selected as InitiativeSource.Offer.Notice).publish { shown = true })
        assertTrue(shown)
    }
}
