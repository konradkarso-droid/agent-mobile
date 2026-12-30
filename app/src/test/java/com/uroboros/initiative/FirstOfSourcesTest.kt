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

    private class Source(val name: String) : InitiativeSource {
        var ready = true
        var checks = 0
        var sentAt = 0L
        var appended = 0
        override suspend fun offer(): InitiativeSource.Offer {
            checks++
            if (!ready) return InitiativeSource.Offer.Silent("нет $name")
            return InitiativeSource.Offer.Say(name, name, { sentAt = it }, { appended++ }, "сон $name")
        }
    }

    @Test fun onlyAppendedTurnsHandOverAndNeitherSideCanSendDuringSelection() = runBlocking {
        val study = Source("итог")
        val personal = Source("вопрос")
        val gap = Source("перерыв")
        val choices = FirstOfSources(listOf(personal), study, gap)
        suspend fun pick() = choices.offer() as InitiativeSource.Offer.Say
        assertEquals("итог", pick().line)
        assertEquals(0L, study.sentAt)
        pick().onSent(42L)
        // Даже afterSend не гарантирует, что в ленту попадёт годный ответ.
        assertEquals(42L, study.sentAt)
        assertEquals(0, study.appended)
        pick().onAppended()
        assertEquals(1, study.appended)
        assertEquals(0L, personal.sentAt)
        assertEquals(0, personal.appended)
        assertEquals("вопрос", pick().line)
        val waiting = pick()
        assertEquals("сон вопрос", waiting.dreamNote)
        assertTrue(waiting.what.contains("очередь"))
        waiting.onSent(64L)
        waiting.onAppended()
        assertEquals(64L, personal.sentAt)
        assertEquals(1, personal.appended)
        assertEquals("итог", pick().line)
        assertEquals(0, gap.checks)
    }

    @Test fun forecastRejectsLongPromptsWithoutSpendingThemOrFallingBackToSmallTalk() = runBlocking {
        var limit = 5
        val report = Source("исследование")
        val thought = Source("личная тема")
        val short = Source("вопрос")
        val gap = Source("как")
        val choices = FirstOfSources(listOf(thought, short), report, gap) { it.length <= limit }
        assertTrue((choices.offer() as InitiativeSource.Offer.Silent).reason.contains("места"))
        limit = 6
        val selected = choices.offer() as InitiativeSource.Offer.Say
        assertEquals("вопрос", selected.line)
        selected.onAppended()
        assertEquals(1, short.appended)
        assertEquals(0, thought.appended + report.appended + gap.checks)
        limit = 20
        assertEquals("исследование", (choices.offer() as InitiativeSource.Offer.Say).line)
    }

    @Test fun everyCombinationOfSixSourcesPicksAtMostOneFittingMessage() = runBlocking {
        // У каждого источника три состояния — пусто, помещается, слишком длинно.
        for (case in 0 until 729) {
            var states = case
            val all = List(6) { index ->
                val state = states % 3
                states /= 3
                Source(index.toString().repeat(state)).apply { ready = state > 0 }
            }
            val choices = FirstOfSources(all.subList(1, 5), all.first(), all.last()) { it.length == 1 }
            val specific = all.take(5).filter { it.ready }
            val expected = specific.ifEmpty { listOf(all.last()) }.firstOrNull { it.name.length == 1 }
            repeat(2) { pass ->
                val say = choices.offer() as? InitiativeSource.Offer.Say
                assertEquals("вариант $case", expected?.name, say?.line)
                assertTrue(all.all { it.checks <= pass + 1 && it.sentAt == 0L && it.appended == 0 })
                if (pass == 1) say?.onAppended?.invoke()
            }
            assertEquals(if (expected == null) 0 else 1, all.sumOf { it.appended })
        }
    }

    @Test fun aDifferentSourceCannotInheritPriority() = runBlocking {
        val report = Source("итог")
        val name = Source("имя")
        val dream = Source("сон")
        val choices = FirstOfSources(listOf(name, dream), report)
        (choices.offer() as InitiativeSource.Offer.Say).onAppended()
        name.ready = false
        assertEquals("итог", (choices.offer() as InitiativeSource.Offer.Say).line)
    }

    @Test fun staleOffersDisappearAndFallbackDoesNotCompete() = runBlocking {
        val report = Source("итог")
        val person = Source("тема")
        val gap = Source("перерыв")
        val choices = FirstOfSources(listOf(person), report, gap)
        suspend fun pick() = choices.offer() as InitiativeSource.Offer.Say
        pick().onAppended()
        assertEquals("тема", pick().line)
        person.ready = false
        assertEquals("итог", pick().line)
        report.ready = false
        assertEquals("перерыв", pick().line)
        gap.ready = false
        assertEquals("нет итог; нет тема; нет перерыв",
            (choices.offer() as InitiativeSource.Offer.Silent).reason)
        person.ready = true
        assertEquals("тема", pick().line)
    }
}
