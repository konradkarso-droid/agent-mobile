package com.uroboros.initiative

import com.uroboros.llm.ConversationJournal
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Любопытство разрыва (GapCuriosity): порог по теме и ходу, строка модели. */
class GapCuriosityTest {

    private val hour = 60L * 60 * 1000

    private fun turn(question: String, agent: String = "Понятно.") =
        ConversationJournal.Turn(userContent = question, agentContent = agent, question = question)

    private val withTopic = listOf(turn("Сегодня весь день строгал рубанком доску для стеллажа"))

    @Test
    fun `тема есть, ход у собеседника - порог 12 часов`() {
        val refuse = GapCuriosity.decide(11 * hour, withTopic)
        assertTrue(refuse is GapCuriosity.Decision.Refuse)
        assertEquals("разрыв — молчание 11 ч из 12 (тема есть, ход у собеседника)", (refuse as GapCuriosity.Decision.Refuse).reason)
        assertTrue(GapCuriosity.decide(12 * hour, withTopic) is GapCuriosity.Decision.Ask)
    }

    @Test
    fun `ход у агента - порог 6 часов`() {
        val talk = listOf(turn("Сегодня весь день строгал рубанком доску для стеллажа"), turn("Ок."))
        assertTrue(GapCuriosity.decide(6 * hour, talk) is GapCuriosity.Decision.Ask)
        assertTrue(GapCuriosity.decide(5 * hour, talk) is GapCuriosity.Decision.Refuse)
    }

    @Test
    fun `темы нет - сутки, и спрашивает что нового`() {
        assertTrue(GapCuriosity.decide(23 * hour, emptyList()) is GapCuriosity.Decision.Refuse)
        val ask = GapCuriosity.decide(25 * hour, emptyList()) as GapCuriosity.Decision.Ask
        assertEquals("что нового", ask.what)
        assertTrue("что нового" in ask.line)
        assertFalse("25" in ask.line)
        val longBreak = GapCuriosity.decide(180 * 24 * hour, emptyList()) as GapCuriosity.Decision.Ask
        assertEquals(ask.line, longBreak.line)
    }

    @Test
    fun `строка называет тему как то, о чём говорили`() {
        val ask = GapCuriosity.decide(13 * hour, withTopic) as GapCuriosity.Decision.Ask
        assertTrue(ask.line, ask.line.startsWith("В приложении говорили о: «"))
        assertFalse("13" in ask.line)
        assertTrue("что нового" in ask.line)
        assertEquals(GapCuriosity.TOPIC_WORDS, GapCuriosity.topic(withTopic).size)
    }

    @Test
    fun `собеседник ещё не писал - молчит`() {
        assertTrue(GapCuriosity.decide(null, withTopic) is GapCuriosity.Decision.Refuse)
    }

    @Test fun noManufacturedGapOnEitherRoute() {
        for (claim in listOf(
            "Привет! Полгода как мы не говорили. Что нового у тебя за это время?",
            "Не общались шесть месяцев!", "Давно мы с тобой не разговаривали.",
            "Уже пол-года тишины.", "С нашей последней беседы прошла неделя.",
            "Мы не переписывались 12 часов.", "Мы не виделись год."
        )) for (gap in listOf(false, true)) {
            assertEquals(claim, "Привет! Что у тебя нового?", GapCuriosity.forPublication(claim, gap))
        }
        for (claim in listOf("We haven't talked in six months.", "It's been half a year since we last spoke.")) {
            assertEquals(claim, "Hi! What's new with you?", GapCuriosity.forPublication(claim, false))
        }
        for (claim in listOf("Что изменилось за эти полгода?", "Что нового с июля?", "Как дела с 01.02.2026?"))
            assertEquals(claim, "Привет! Что у тебя нового?", GapCuriosity.forPublication(claim, true))
    }

    @Test fun keepRealTopicsAndUnrelatedDates() {
        assertEquals("Проверил 12 записей. Нашёл 2 совпадения.", GapCuriosity.forPublication(
            "Привет! Мы не общались полгода. Проверил 12 записей. Нашёл 2 совпадения.", false))
        for (text in listOf("Как дела со стеллажом?", "Привет! Что нового?", "Как продвигается вторая часть?",
            "Как работает Falcon 7B?", "Что нового с базой v38?"))
            assertEquals(text, GapCuriosity.forPublication(text, true))
        for (text in listOf("Как прошли испытания за полгода?", "Ты хотел проверить это через 6 часов.",
            "Сборка не выходит уже 2 дня.", "The report covers six months.", "Версия 38 открылась."))
            assertEquals(text, GapCuriosity.forPublication(text, false))
    }
}
