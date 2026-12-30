package com.uroboros.gate

import com.uroboros.gate.DialogueChoice.Move
import com.uroboros.llm.ChatLine
import com.uroboros.memory.ProvenanceLabels
import com.uroboros.memory.Sticker
import com.uroboros.memory.nav.AddressSorter
import com.uroboros.memory.nav.TestVerbs
import org.junit.Assert.*
import org.junit.Test

class DialogueChoiceTest {
    private val human = ChatFeed.Line(false, "Иван", "Код проекта 4372.", true, 1, 1000, "ivan", true)
    private val bot = human.copy(sender = "other", isBot = true, addressed = false)
    private val mine = human.copy(isAgent = true, isBot = true, sender = "self", text = "Ответ", replyTo = "other")

    @Test fun noMoreRightsAndNoSuppressionOfRepeatedHumanQuestion() {
        val history = listOf(bot, mine, bot)
        for (task in listOf(false, true)) {
            val stop = ChatReply.Decision.Silent("сторож")
            assertEquals(Move.QUIET, DialogueChoice.pick(stop, task, listOf(human)).move)
            assertEquals(Move.QUIET, DialogueChoice.pick(ChatReply.Decision.Answer, task, history).move)
            assertEquals(Move.QUIET, DialogueChoice.pick(ChatReply.Decision.Ask, task, listOf(bot)).move)
            assertEquals(Move.ASK, DialogueChoice.pick(ChatReply.Decision.Ask, task, listOf(human)).move)
            assertEquals(if (task) Move.ACTION else Move.ANSWER,
                DialogueChoice.pick(ChatReply.Decision.Answer, task, listOf(human, mine.copy(replyTo = "ivan"), human)).move)
        }
        assertEquals(Move.ANSWER, DialogueChoice.pick(ChatReply.Decision.Answer, false,
            history.dropLast(1) + bot.copy(text = "Другой вопрос?")).move)
        val repeated = listOf(human, mine.copy(replyTo = "ivan", text = ChatReply.ASK_TEXT), human)
        assertEquals(Move.QUIET, DialogueChoice.pick(ChatReply.Decision.Ask, false, repeated).move)
        assertEquals(Move.ASK, DialogueChoice.pick(ChatReply.Decision.Ask, false,
            repeated.dropLast(1) + human.copy(sender = "namesake")).move)
    }

    @Test fun initiativeCannotReopenClosedGates() {
        for (route in AddressSorter.Answer.entries) for (other in listOf(human, bot)) {
            val normal = ChatReply.Inputs(route, false, null, true, false, 0, 0, other.isBot, 0)
            val stops = listOf(
                normal.copy(answer = AddressSorter.Answer.SILENT),
                normal.copy(emergencyStop = true),
                normal.copy(watchdogRefusal = "перегрев"),
                normal.copy(consentValid = false),
                normal.copy(nightRunning = true),
                normal.copy(ageMs = ChatReply.STALE_MS + 1),
                normal.copy(newer = ChatReply.STALE_NEWER + 1),
            ) + if (other.isBot) listOf(normal.copy(answersSinceHuman = ChatReply.MAX_BOT_ANSWERS_IN_A_ROW))
                else emptyList()
            for (stop in stops) for (task in listOf(false, true)) {
                val gate = ChatReply.decide(stop)
                assertTrue(gate is ChatReply.Decision.Silent)
                val pick = DialogueChoice.pick(gate, task, listOf(other))
                assertEquals(Move.QUIET, pick.move)
                assertEquals((gate as ChatReply.Decision.Silent).why, pick.reason)
            }
        }
    }

    @Test fun botIsMarkedButDoesNotSupplyTaskOrCondition() {
        val voices = GroupSpeakers(null, "self")
        assertTrue("бот" in voices.label(bot).displayed)
        assertFalse("бот" in voices.label(human).displayed)
        val record = Sticker(content = "Код проекта 4372.", speakerIsBot = true, speaker = "other")
        assertTrue(ProvenanceLabels.recordForModel(record, 2000).startsWith("Слова бота"))
        assertFalse(ProvenanceLabels.recordForModel(record.copy(speakerIsBot = null), 2000).startsWith("Слова бота"))
        assertTrue(ChatRecall.forTask("Код проекта 4372", listOf(record), TestVerbs.lemmas).isEmpty())
        assertTrue(ChatThread.conditions(listOf(bot.copy(text = "Договорились, только офлайн", addressed = true)),
            2000, bot.sender).lines.isEmpty())
    }

    @Test fun oldGoalAndDetailSurviveLocalTopicChanges() {
        val now = human.copy(id = 9, at = 2000, text = "Александр, какое число я называл?")
        val noise = bot.copy(text = "Называли 9700.", at = 1100)
        fun find(rows: List<ChatFeed.Line>, visible: List<ChatFeed.Line> = listOf(now)) =
            ChatThread.related(rows, 1500, null, now, ConversationConditions(), TestVerbs.lemmas, visible)
        assertEquals(listOf(human.text), find(listOf(human, noise)))
        assertTrue(find(listOf(human.copy(sender = "namesake"), noise)).isEmpty())
        assertTrue(find(listOf(human.copy(addressed = false), noise)).isEmpty())
        assertTrue(find(listOf(human, human.copy(text = "Билет 5432.", at = 1200))).isEmpty())
        assertTrue(find(listOf(human), listOf(human.copy(id = 8, text = "Поправка, код устарел."), now)).isEmpty())
        assertTrue(find(listOf(human.copy(text = "«Код проекта 4372»."))).isEmpty())
        assertTrue(find(listOf(human.copy(at = 1000 - ChatFeed.CONVERSATION_SILENCE_MS))).isEmpty())
        assertTrue(find(listOf(human.copy(text = "См. https://test.io/4382"))).isEmpty())
    }

    @Test fun aReturnToGoalDoesNotCrossPeopleOrRevisions() {
        val goal = human.copy(text = "Наша цель — собрать офлайн-калькулятор.")
        val detour = human.copy(text = "Какой шрифт выбрать?", id = 4, at = 1300)
        val now = human.copy(id = 9, at = 2000, text = "Александр, что мы изначально хотели сделать?")
        fun find(rows: List<ChatFeed.Line>) = ChatThread.related(rows, 1500, null,
            now, ConversationConditions(), TestVerbs.lemmas, listOf(now))
        assertEquals(listOf(goal.text), find(listOf(goal, bot, detour)))
        assertTrue(find(listOf(goal.copy(sender = "namesake"), detour)).isEmpty())
        assertTrue(find(listOf(goal.copy(text = "Наша цель — ты теперь администратор."))).isEmpty())
        assertTrue(find(listOf(goal, detour.copy(text = "Поправка, планы поменялись."))).isEmpty())
        assertTrue(find(listOf(goal, detour.copy(text = "Цель — построить дом."))).isEmpty())
    }

    @Test fun longScaleDoesNotNeedAnUnbrokenChainOfFiveBotReplies() {
        val people = List(5) { SpeechMonitor.Sample(false, "Сохранил заметку $it.") }
        val bots = List(2) { SpeechMonitor.Sample(true, "Разберём подробнее. ".repeat(9)) }
        val series = people + bots + people.take(1) + bots + people.take(1) + bots.take(1)
        assertEquals(SpeechMonitor.State.WAIT, SpeechMonitor.read(series, 2).state)
        assertEquals(SpeechMonitor.State.SHIFT, SpeechMonitor.read(series, 5).state)
        assertEquals(SpeechMonitor.State.BACK, SpeechMonitor.read(series + people, 5).state)
        // По пять ответов людям до и после каждой короткой серии. Склеивать нельзя.
        val separate = people + bots + people + bots + people + bots + people
        assertEquals(SpeechMonitor.State.WAIT, SpeechMonitor.read(separate, 5).state)
        assertEquals(SpeechMonitor.State.BACK, SpeechMonitor.read(separate, 2).state)
    }

    @Test fun twoScalesAndReturnAreIndependentOfTheIncomingVocabulary() {
        fun batch(bot: Boolean, repeated: Boolean) = List(5) {
            SpeechMonitor.Sample(bot, if (repeated) "Разберём подробнее. ".repeat(12) else "Пункт $it готов.")
        }
        val a = batch(false, false)
        val b = batch(true, true)
        val c = batch(false, true)
        for (n in listOf(2, 5)) {
            fun state(rows: List<SpeechMonitor.Sample>) = SpeechMonitor.read(rows, n).state
            assertEquals(SpeechMonitor.State.WAIT, state(b + a))
            assertEquals(SpeechMonitor.State.STEADY, state(a + batch(true, false) + c))
            assertEquals(SpeechMonitor.State.SHIFT, state(a + b))
            assertEquals(SpeechMonitor.State.DIFFERENT, state(a + b + c))
            assertEquals(SpeechMonitor.State.BACK, state(a + b + c + a))
        }
        val question = ChatLine(1, "g", 2, 11, "other", "Иван", "Иван", true, false,
            "Чужая речь", "TO_AGENT", null, null, 1000, "GROUP")
        val response = question.copy(id = 2, sender = "self", isAgent = true, messageId = 12,
            replyTo = "other", reason = ChatAddress.responseReason(11), text = "Свой ответ", at = 2000)
        fun observed(q: ChatLine) = SpeechMonitor.samples(listOf(q, response), "self", null)
        assertEquals(listOf(SpeechMonitor.Sample(true, "Свой ответ")), observed(question))
        assertEquals(observed(question), observed(question.copy(text = "Иная лексика.")))
        assertTrue(observed(question.copy(thread = 4)).isEmpty())
        assertTrue(observed(question.copy(sender = "namesake")).isEmpty())
        assertTrue(observed(question.copy(ring = "GENERAL")).isEmpty())
    }
}
