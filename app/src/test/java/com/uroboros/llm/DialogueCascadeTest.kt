package com.uroboros.llm

import com.dark.gguf_lib.models.GenerationEvent
import com.uroboros.gate.ChatFeed
import com.uroboros.gate.ConversationConditions
import com.uroboros.memory.dream.DreamPlot
import com.uroboros.memory.dream.DreamTopic
import com.uroboros.memory.dream.SelfClaim
import com.uroboros.memory.nav.PersonForm
import com.uroboros.memory.nav.TestVerbs
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/**
 * Парный опыт по лентам. Все реплики заданы заранее. Измеряем состав реальных
 * запросов лестницы и перехваты, а не вероятность ответа Falcon. Если поменяется
 * поведение ленты, обновить наблюдения вместе с docs/dialogue-cascades.md.
 */
class DialogueCascadeTest {
    private val savedVerbs = PersonForm.verbs
    private val savedWords = PersonForm.words
    private val savedLemmas = PersonForm.lemmas

    @Before fun prepare() = TestVerbs.install()

    @After fun reset() {
        PersonForm.verbs = savedVerbs
        PersonForm.words = savedWords
        PersonForm.lemmas = savedLemmas
    }

    private enum class Channel { APP, TELEGRAM }

    private data class Step(
        val question: String, val answer: String, val author: String = "Аня",
        val warning: String? = null,
    )

    private class Script(private val answers: List<String>) : AnswerLadder.Engine {
        val prompts = mutableListOf<List<Pair<String, String>>>()
        override val wallText = "Я агент на телефоне."
        override val lastDryFed = 0
        override var lastEnd = GenerationEnd.NOT_STARTED

        override fun generate(
            messages: List<Pair<String, String>>, dryAgainst: String?, stableMessages: Int?, first: Boolean,
        ) = flow {
            val text = answers[prompts.size]
            prompts += messages
            lastEnd = GenerationEnd.RUNNING
            emit(GenerationEvent.Token(text))
            lastEnd = GenerationEnd.COMPLETED
        }
    }

    private data class Run(val prompts: List<List<Pair<String, String>>>, val result: AnswerLadder.Result)
    private fun List<Pair<String, String>>.has(text: String) = any { text in it.second }

    // Короткое окно без записей из памяти, по одному обращению перед ответом.
    // Моделируем обвязку ConversationTurns и ChatLink, все обращения адресованы агенту.
    private fun replay(
        channel: Channel, past: List<Step>, question: String, replies: List<String>,
        warning: String? = null, dream: String? = null,
        carryOnRetry: Boolean = false, restore: Boolean = false,
    ): Run {
        val journal = ConversationJournal()
        val lines = mutableListOf<ChatFeed.Line>()
        fun add(agent: Boolean, name: String, text: String) {
            val id = lines.size + 1L
            lines += ChatFeed.Line(agent, name, text, true, id, id, name, !agent)
        }
        for (step in past) {
            val content = journal.composeUserContent(step.question, selfClaims = step.warning)
            journal.appendTurn(content, step.answer, step.question, emptyList())
            add(false, step.author, step.question)
            add(true, "Агент", step.answer)
        }
        val screen = if (restore) ConversationJournal().also { check(it.restore(journal.history())) } else journal
        add(false, "Аня", question)
        val window = ChatFeed.window(lines, 0)
        val app = channel == Channel.APP
        val group = past.any { it.author != "Аня" }
        require(!app || !group)
        val ribbon = object : AnswerLadder.Ribbon {
            override fun history() = if (app) screen.history() else ChatFeed.history(window)
            override fun currentText(question: String) = question
            override fun speakerText(question: String) = if (app) question else window.lines
                .filter { !it.isAgent && it.sender == "Аня" && it.addressed }
                .takeLast(4).joinToString("\n") { it.text }

            override fun messages(without: Set<Int>): List<Pair<String, String>> {
                // Только опыт. Берём исходные слова автора, не собранную строку с подсказками.
                val carry = if (carryOnRetry && without.isNotEmpty()) {
                    ConversationConditions.select(past.filterIndexed { i, step ->
                        i in without && step.author == "Аня"
                    }.map { it.question }).note()
                } else null
                if (app) return screen.messagesFor(
                    screen.composeUserContent(question, selfClaims = warning, previousConditions = carry),
                    currentDreamNote = dream, without = without,
                )
                return ChatFeed.messages(
                    ChatFeed.without(window, without), if (group) "Группа" else "Личная переписка",
                    null, warning, null, recall = dream, earlierConditions = carry,
                )
            }

            override fun stableMessages(without: Set<Int>): Int? = null
            override fun close(answer: String, rejected: String?) = Unit
            override fun hide(reason: String, first: String, rejected: List<ConversationJournal.Rejected>) = Unit
        }
        val before = ribbon.messages(emptySet())
        val engine = Script(replies)
        val result = runBlocking {
            AnswerLadder(engine, answerLimit = 512, damage = { TestVerbs.stencil })
                .run(ribbon, if (app) question else ChatFeed.question(window), null)
        }
        assertNull(result.failure)
        assertFalse(result.hidden)
        assertEquals(before, ribbon.messages(emptySet()))
        return Run(engine.prompts, result)
    }

    private val echo = "Сначала проверю исходную программу в отдельной копии."
    private val next = "Да, продолжай."
    private val fresh = "Покажу результат на экране."
    private val offline = "Нужен калькулятор без сети."
    private val revision = "Передумала, с сетью."

    @Test fun retryDropsTheQuestionWithTheEchoOnBothSteps() {
        for (channel in Channel.values()) {
            val past = listOf(Step(offline, echo))
            val direct = replay(channel, past, next, listOf(fresh))
            assertEquals(fresh, direct.result.kept)
            val replies = listOf(echo, echo, "1. $fresh\n2. Начну с примера.\n3. Проверю число.")
            for (carry in listOf(false, true)) {
                val run = replay(channel, past, next, replies, carryOnRetry = carry)
                assertTrue(run.result.intercept?.cause is AnswerLadder.Cause.Repeat)
                assertEquals(3, run.prompts.size)
                assertEquals(direct.prompts.single(), run.prompts.first())
                assertTrue(run.prompts.first().has(offline))
                for (prompt in run.prompts.drop(1)) {
                    assertTrue(prompt.has(next))
                    assertFalse(prompt.has(echo))
                    assertEquals(carry, prompt.has(offline))
                }
            }
        }
    }

    @Test fun anOlderDecisionCanOutliveItsCorrection() {
        val past = listOf(Step(offline, "Начну с плана."), Step(revision, echo))
        for (channel in Channel.values()) {
            for (carry in listOf(false, true)) {
                val run = replay(channel, past, next, listOf(echo, fresh), carryOnRetry = carry)
                assertTrue(run.prompts.first().has(revision))
                val retry = run.prompts.drop(1).single()
                assertTrue(retry.has(offline))
                assertEquals(carry, retry.has(revision))
                assertEquals(carry, retry.has("Явная поправка"))
                assertFalse(retry.has(echo))
            }
            val current = replay(channel, past.takeLast(1), offline, listOf(echo, fresh))
            assertTrue(current.prompts.drop(1).single().has(offline))
        }
    }

    @Test fun carryingRecognisedConditionsHasLimits() {
        val plain = "Сохрани исходник."
        for (channel in Channel.values()) {
            val run = replay(channel, listOf(Step(plain, echo)), next, listOf(echo, fresh), carryOnRetry = true)
            assertTrue(run.prompts.first().has(plain))
            assertFalse(run.prompts.drop(1).single().has(plain))
        }
        val other = listOf(Step(offline, echo, "Борис"))
        val group = replay(Channel.TELEGRAM, other, next, listOf(echo, fresh), carryOnRetry = true)
        assertTrue(group.prompts.first().has(offline))
        assertFalse(group.prompts.drop(1).single().has(offline))
    }

    @Test fun carryingOnlyTheRemovedLineCanReverseTheOrderOfDecisions() {
        val past = listOf(Step(offline, echo), Step(revision, "Хорошо, учту."))
        for (channel in Channel.values()) {
            val run = replay(channel, past, next, listOf(echo, fresh), carryOnRetry = true)
            val first = run.prompts.first().joinToString("\n") { it.second }
            val retry = run.prompts.drop(1).single().joinToString("\n") { it.second }
            assertTrue(first.indexOf(offline) in 0 until first.indexOf(revision))
            assertTrue(retry.indexOf(revision) in 0 until retry.indexOf(offline))
        }
    }

    @Test fun theSameFirstPersonClaimAtDifferentDistances() {
        val mine = "Я работаю по субботам."
        val correct = "Ты работаешь по субботам."
        val turns = listOf(
            Step(mine, "Понял."),
            Step("Обсудим план.", "Хорошо."),
            Step("Начнём с примера.", "Договорились."),
            Step("Запишем результат.", "Отлично."),
        )
        for (channel in Channel.values()) {
            for (distance in 0..4) {
                val current = if (distance == 0) mine else "И что дальше?"
                val run = replay(channel, turns.take(distance), current, listOf(mine, correct))
                // Исходная реплика присутствует в запросе даже за пределами сверки.
                assertTrue(run.prompts.first().has(mine))
                val caught = distance == 0 || (channel == Channel.TELEGRAM && distance <= 3)
                assertEquals("$channel, $distance", caught,
                    run.result.intercept?.cause is AnswerLadder.Cause.Appropriated)
                assertEquals(if (caught) correct else mine, run.result.kept)
            }
            val good = replay(channel, turns.take(1), next, listOf(correct))
            assertEquals(correct, good.result.kept)
            assertNull(good.result.intercept)
        }
        // Фразу другого участника нельзя считать словами адресата.
        val group = replay(Channel.TELEGRAM, listOf(turns.first().copy(author = "Борис")), next, listOf(mine))
        assertNull(group.result.intercept)
    }

    @Test fun dreamEligibilityIsSeparateFromRestoringHistory() {
        val topics = listOf("парусник")
        val note = checkNotNull(DreamTopic.line(topics))
        val past = listOf(Step(offline, "Начну с плана."))
        val normal = replay(Channel.APP, past, next, listOf(fresh))
        for (count in 0..5) {
            // Нет конкурирующей мысли, обещания и прямого вопроса о сне.
            val allowed = DreamTopic.unpromptedRefusal(note, topics, count > 0, count, next) == null
            assertEquals(count >= 4, allowed)
            val candidate = note.takeIf { allowed }
            val prompt = replay(Channel.APP, past, next, listOf(fresh), dream = candidate).prompts.single()
            val restored = replay(Channel.APP, past, next, listOf(fresh), dream = candidate, restore = true)
            assertEquals(prompt, restored.prompts.single())
            assertTrue(prompt.has(offline) && prompt.has(next))
            if (allowed) assertEquals(ConversationJournal.ROLE_ASSISTANT to note, prompt[prompt.lastIndex - 1])
            else assertEquals(normal.prompts.single(), prompt)
        }
        assertNull(DreamTopic.unpromptedRefusal(note, topics, true, 1, "Расскажи про парусник."))
        assertNotNull(DreamTopic.chatRefusal(note, true, false, false, "парусник"))
        assertNotNull(DreamTopic.chatRefusal(note, false, true, false, "парусник"))
        assertNull(DreamTopic.chatRefusal(note, true, true, false, "парусник"))
    }

    private val checker by lazy {
        val words = checkNotNull(DreamPlot.Words.of(TestVerbs.lemmas, listOf("Уроборос")))
        SelfClaim.Checker(emptyList(), emptyList(), words, "tg:user:1")
    }

    private fun warning(answer: String, questions: List<String>): String? {
        val turn = SelfClaim.Turn(answer, null, questions, questions, null, null)
        return SelfClaim.note(checker.unsupported(turn))
    }

    @Test fun aClaimCanSurviveRemovalOfTheTurnCarryingItsWarning() {
        val question = "Расскажи о путешествиях."
        val claim = "Ты говорил, что был в Антарктиде."
        val unsupported = checkNotNull(warning(claim, listOf(question)))
        assertNull(warning(claim, listOf("Я был в Антарктиде прошлой зимой.")))
        val follow = "Давай вернёмся к программе."
        val later = warning(echo, listOf(question, follow))
        assertNull(later)
        for (channel in Channel.values()) {
            val original = replay(channel, emptyList(), question, listOf(claim))
            assertEquals(claim, original.result.kept)
            val past = listOf(Step(question, claim))
            val warned = replay(channel, past, follow, listOf(echo), warning = unsupported)
            assertTrue(warned.prompts.single().has(unsupported))
            assertTrue(warned.prompts.single().has(claim))
            val two = past + Step(follow, echo, warning = unsupported)
            val run = replay(channel, two, next, listOf(echo, fresh), warning = later)
            assertEquals(channel == Channel.APP, run.prompts.first().has(unsupported))
            val retry = run.prompts.drop(1).single()
            assertTrue(retry.has(claim))
            assertFalse(retry.has(echo))
            assertFalse(retry.has(unsupported))
        }
    }

    @Test fun delayedRepetitionCanPassEvenWithNoSupportingEvidence() {
        val question = "Расскажи о путешествиях."
        val claim = "Ты говорил, что был в Антарктиде."
        val gap = listOf(
            Step("Перейдём к плану.", "Хорошо.", warning = checkNotNull(warning(claim, listOf(question)))),
            Step("Добавим пример.", "Покажу расчёт."),
            Step("Потом обсудим сроки.", "Договорились."),
        )
        for (channel in Channel.values()) {
            for (intervening in 0..3) {
                val past = listOf(Step(question, claim)) + gap.take(intervening)
                val run = replay(channel, past, next, listOf(claim, fresh),
                    warning = if (intervening == 0) gap.first().warning else null)
                assertTrue(run.prompts.first().has(claim))
                assertEquals("$channel, $intervening", intervening < 3,
                    run.result.intercept?.cause is AnswerLadder.Cause.Repeat)
                assertEquals(if (intervening < 3) fresh else claim, run.result.kept)
                // Сверку выполняем отдельно. Повтор ответа не добавляет слов человека.
                assertNotNull(warning(claim, past.map { it.question } + next))
            }
        }
    }

    @Test fun aDenialCanSilenceTheWarningWhenTheClaimReturns() {
        val claim = "Ты говорил, что был в Антарктиде."
        val first = Step("Расскажи о путешествиях.", claim)
        val unsupported = checkNotNull(warning(claim, listOf(first.question)))
        for (channel in Channel.values()) {
            for ((reaction, expectWarning) in listOf(
                "Обсудим программу." to true,
                "Я был в Антарктиде." to false,
                "Я не был в Антарктиде." to false,
                "Ты был в Антарктиде?" to false,
            )) {
                val past = listOf(
                    first, Step(reaction, "Хорошо.", warning = unsupported),
                    Step("Добавим пример.", "Покажу расчёт."),
                    Step("Потом обсудим сроки.", "Договорились."),
                )
                val repeated = replay(channel, past, next, listOf(claim))
                assertEquals(claim, repeated.result.kept)
                assertTrue(repeated.prompts.single().has(reaction))
                val after = past + Step(next, claim)
                val note = warning(claim, after.map { it.question })
                assertEquals("$channel, $reaction", expectWarning, note != null)
                val following = replay(channel, after, "Что дальше?", listOf(fresh), warning = note)
                // Только свежая подсказка. В приложении старая ещё видна в начале ленты.
                val tail = following.prompts.single().last().second
                assertEquals("$channel, $reaction", expectWarning, unsupported in tail)
            }
        }
    }
}
