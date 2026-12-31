package com.uroboros.llm

import com.dark.gguf_lib.models.DecodingMetrics
import com.dark.gguf_lib.models.GenerationEvent
import com.uroboros.initiative.GapCuriosity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Лестница ответа на поддельном движке: ответы движка — по очереди из списка,
 * конец прогона — как у настоящего: оборванный нами (вызов приборов) — отмена.
 */
class AnswerLadderTest {

    private class Call(val messages: List<Pair<String, String>>, val dry: String?, val stable: Int?, val first: Boolean)

    /** Ответ движка: текст и чем кончится прогон, если его не оборвут. */
    private class Reply(val text: String, val end: GenerationEnd = GenerationEnd.COMPLETED)

    private class FakeEngine(vararg replies: Reply) : AnswerLadder.Engine {
        val left = ArrayDeque(replies.toList())
        val calls = ArrayList<Call>()
        override var lastEnd = GenerationEnd.NOT_STARTED
        override val lastDryFed = 0
        override val wallText = "Я агент на телефоне."
        override fun generate(messages: List<Pair<String, String>>, dryAgainst: String?, stableMessages: Int?, first: Boolean): Flow<GenerationEvent> {
            calls += Call(messages, dryAgainst, stableMessages, first)
            val reply = left.removeFirst()
            return flow {
                lastEnd = GenerationEnd.RUNNING
                for (piece in reply.text.chunked(4)) emit(GenerationEvent.Token(piece))
                emit(GenerationEvent.Metrics(DecodingMetrics(tokensPredicted = reply.text.length / 4 + 1, tokensEvaluated = 100)))
                lastEnd = reply.end
            }.onCompletion { if (it != null) lastEnd = GenerationEnd.CANCELLED }
        }
    }

    private class FakeRibbon(
        private val turns: List<ConversationJournal.Turn> = emptyList(),
        private val own: List<String> = emptyList(),
        private val theirs: List<String> = emptyList(),
        private val speaker: String? = null,
        private val current: String? = null,
        private val requested: String? = null,
        private val progress: com.uroboros.gate.DialogueProgress? = null,
        private val publish: (String) -> String = { it },
    ) : AnswerLadder.Ribbon {
        var closed: Pair<String, String?>? = null
        var hidden: Pair<String, String>? = null
        override fun history() = turns
        override fun requestedAnswer() = requested
        override fun prefer(current: String, other: String) = progress?.prefer(current, other) == true
        override fun ownSpeech() = own
        override fun theirWords() = theirs
        override fun speakerText(question: String) = speaker ?: question
        override fun currentText(question: String) = current ?: question
        override fun messages(without: Set<Int>) =
            listOf(ConversationJournal.ROLE_USER to "Иван: вопрос" + if (without.isEmpty()) "" else " (без $without)")
        override fun messages(without: Set<Int>, withoutRecall: Set<String>) =
            messages(without).map { (role, text) -> role to text + if (withoutRecall.isEmpty()) "" else " (без записей ${withoutRecall.size})" }
        override fun stableMessages(without: Set<Int>) = if (without.isEmpty()) 0 else null
        override fun forPublication(answer: String) = publish(answer)
        override fun close(answer: String, rejected: String?) {
            closed = answer to rejected
        }
        override fun hide(reason: String, first: String, rejected: List<ConversationJournal.Rejected>) {
            hidden = reason to first
        }
    }

    /** Трафарет из слов ответов в тестах: всё прочее — порча. */
    private val words = WordDamage.fromWords(
        ("привет как дела хорошо записей в памяти у меня лес грибы река первый второй третий вариант ответа про " +
            "я люблю гулять по лесу и собирать осенью всё спасибо сегодня мы просто болтаем правильно погода").split(" "),
    )

    private fun ladder(engine: FakeEngine, damage: WordDamage? = words) =
        AnswerLadder(engine, answerLimit = 300, damage = { damage })

    private fun run(
        engine: FakeEngine,
        ribbon: FakeRibbon = FakeRibbon(),
        question: String = "Как дела?",
        desk: String = "Память: записей 677",
        halt: () -> String? = { null },
        damage: WordDamage? = words,
        deskFirst: String? = null,
        deskGate: () -> String? = { null },
    ) = runBlocking { ladder(engine, damage).run(ribbon, question, { desk }, halt, deskFirst = deskFirst, deskGate = deskGate) }

    private val call = "<tool_call>\n{\"name\": \"look_at_instruments\", \"arguments\": {}}\n</tool_call>"

    @Test fun initiativeChecksTheFinalChoiceOnceBeforeJournalAndDelivery() {
        val raw = "Привет! Полгода как мы не говорили. Что нового у тебя за это время?"
        val neutral = "Привет! Что у тебя нового?"
        val ribbon = FakeRibbon(publish = { GapCuriosity.forPublication(it, true) })
        val engine = FakeEngine(Reply(raw))
        val result = run(engine, ribbon, question = "", damage = null)
        assertEquals(1, engine.calls.size)
        assertEquals(raw, result.answer)
        assertEquals(neutral, result.kept)
        assertEquals(neutral to null, ribbon.closed)
        assertEquals(raw, run(FakeEngine(Reply(raw)), question = "Повтори текст", damage = null).kept)
    }

    @Test fun secondChoiceCannotBypassTheGuard() {
        val words = WordDamage.fromWords("мы не говорили полгода привет как дела".split(" "))
        val engine = FakeEngine(Reply("Привет порчаслово."), Reply("Мы не говорили полгода."))
        val ribbon = FakeRibbon(publish = { GapCuriosity.forPublication(it, false) })
        val result = run(engine, ribbon, question = "", damage = words)
        assertEquals(2, engine.calls.size)
        assertEquals("Привет! Что у тебя нового?", result.kept)
        assertEquals(result.kept, ribbon.closed?.first)
    }

    @Test fun oneConfirmedLetterSavesOnlyTheThirdGeneration() {
        for (wrong in listOf("погoда", "погОда")) {
            val first = "Привет порчаслово."
            val second = "Как сегодня $wrong?"
            val engine = FakeEngine(Reply(first), Reply(second))
            val ribbon = FakeRibbon(current = "Какая погода?")
            val result = run(engine, ribbon, "О чём речь?")
            assertEquals(2, engine.calls.size)
            val intercept = checkNotNull(result.intercept)
            assertTrue(intercept.letterRestored)
            assertTrue(intercept.replaced)
            assertEquals(second, intercept.secondAnswer)
            assertNull(intercept.third)
            assertEquals("Как сегодня погода?", result.kept)
            assertEquals(result.kept to first, ribbon.closed)
        }
    }

    @Test fun noGuessFromOthersQuotedTextCodeOrAnUnfinishedPass() {
        val ask = "Какая погода?"
        fun checkThird(text: String, current: String = ask, copy: String? = null) {
            val engine = FakeEngine(Reply("Привет порчаслово."), Reply(text), Reply("1. Привет."))
            val result = run(engine, FakeRibbon(current = current, requested = copy), ask)
            assertEquals(text, 3, engine.calls.size)
            assertFalse(result.intercept!!.letterRestored)
            assertEquals("Привет.", result.kept)
        }
        checkThird("Сегодня погoда.", "Как дела?")
        checkThird("Сегодня погoда.", "Что значит «погода»?")
        checkThird("Сегодня погoда.", copy = "Повтор.")
        checkThird("Сегодня погoда.", "Какая непогода?")
        checkThird("Сегодня погoда.", "Какая Погода?")
        for (text in listOf("«погoда».", "погoда.рф", "погoда погoда.", "погoда порчаслово.", "погoда()", "погoда 42.")) {
            checkThird(text)
        }
        val engine = FakeEngine(Reply("Привет порчаслово."), Reply("Сегодня погoда.", GenerationEnd.CANCELLED))
        val interrupted = run(engine, FakeRibbon(current = ask))
        assertFalse(interrupted.intercept!!.letterRestored)
        assertNull(interrupted.kept)
    }

    @Test fun restoringALetterCannotHideARepeat() {
        val clean = "Сегодня мы просто болтаем про лес и грибы."
        val history = listOf(ConversationJournal.Turn("Как дела?", clean, "Как дела?", at = 100L))
        val engine = FakeEngine(Reply("Привет порчаслово."), Reply(clean.replace("грибы", "грИбы")), Reply("1. Привет."))
        val result = run(engine, FakeRibbon(history, current = "А грибы?"))
        assertEquals(3, engine.calls.size)
        assertFalse(result.intercept!!.letterRestored)
        assertEquals("Привет.", result.kept)
    }

    @Test fun thirdChoosesConfirmedOnlyAmongCleanCandidates() {
        val ask = "Какой фон я выбрала?"
        val history = listOf("Нужен синий фон.", "Пусть фон будет зелёным.").map {
            ConversationJournal.Turn(it, "Хорошо.", it, at = 100L)
        }
        val plan = checkNotNull(com.uroboros.gate.DialogueProgress.screen(ask, 200L) { history })
        fun pick(variants: String, allowed: String): String? {
            val engine = FakeEngine(Reply("Привет повторяюек."), Reply("Привет порчаслово."), Reply(variants))
            val res = run(engine, FakeRibbon(history, progress = plan), ask,
                damage = WordDamage.fromWords(("привет синий " + allowed).split(" ")))
            assertEquals(3, engine.calls.size)
            return res.intercept!!.third!!.chosen
        }
        val answers = "1. Синий.\n2. Зелёный.\n3. Привет."
        assertEquals("Зелёный.", pick(answers, "зелёный"))
        assertEquals("Синий.", pick(answers, "чёрный"))
        assertEquals("Привет.", pick("1. Привет.\n2. Синий.\n3. Зелёный.", "зелёный"))
    }

    @Test fun requestedCopyKeepsTheOtherGuardsAtEveryStep() {
        val q = "Повтори, пожалуйста, свой последний ответ."
        val response = "Первый вариант ответа про лес."
        fun ribbon(answer: String, request: String): FakeRibbon {
            val t = ConversationJournal.Turn("О чём речь?", answer, "О чём речь?", at = 100L)
            return FakeRibbon(listOf(t), requested = EchoIntercept.screenTarget(t, request, 200L))
        }
        val clean = FakeEngine(Reply(response))
        assertEquals(response, run(clean, ribbon(response, q), q).kept)
        assertEquals(1, clean.calls.size)
        val retry = FakeEngine(Reply("Привет порчаслово."), Reply(response))
        assertEquals(response, run(retry, ribbon(response, q), q).kept)
        assertEquals(2, retry.calls.size)
        val three = FakeEngine(Reply("Привет порчаслово."), Reply("Привет повторяюек."),
            Reply("1. $response\n2. Привет.\n3. Всё хорошо."))
        assertEquals(response, run(three, ribbon(response, q), q).intercept!!.third!!.chosen)
        assertEquals(3, three.calls.size)
        val damaged = "Первый вариант ответа про лес порчаслово."
        val guard = FakeEngine(Reply(damaged), Reply("Привет."))
        assertTrue(run(guard, ribbon(damaged, q), q).intercept?.cause is AnswerLadder.Cause.Damage)
        for (different in listOf("Не повторяй свой последний ответ.", "Объясни проще.", "Повтори поиск.")) {
            val engine = FakeEngine(Reply(response), Reply("Привет."))
            assertTrue(run(engine, ribbon(response, different), different).intercept?.cause is AnswerLadder.Cause.Repeat)
        }
    }

    // --- Чужое «я» ---
    @Test fun addressAndFunctionSignatureAreNotTheSpeakersLanguage() {
        assertTrue(ReplyLanguage.english("Hi, Александр!"))
        assertTrue(ReplyLanguage.english("Мария, hello!"))
        assertFalse(ReplyLanguage.wrongLanguage("Hi, Александр!"))
        assertFalse(ReplyLanguage.english("Саша, посмотри пример"))
        assertFalse(ReplyLanguage.english("Объясни, how are you"))
        assertFalse(ReplyLanguage.english("def foo(a): return a"))
        assertFalse(ReplyLanguage.english("def foo(a): return a\nОбъясни"))
        assertTrue(ReplyLanguage.english("What does this do?\ndef foo(a): return a"))
    }

    @Test fun englishTurnKeepsNewWordsAndOnlyUsesCurrentSpeaker() {
        val engine = FakeEngine(Reply("My battery is doing well today."))
        val ribbon = FakeRibbon(current = "Hi, how are you?")
        val result = run(engine, ribbon, "Остальные участники обсуждают музыку")
        assertFalse(result.hidden)
        assertEquals("My battery is doing well today.", ribbon.closed?.first)
        assertEquals(ReplyLanguage.ENGLISH, engine.calls.single().messages.last().second)
    }

    @Test fun wrongLanguageAndMixedLettersUseSameBoundedRetries() {
        val engine = FakeEngine(Reply("Привет."), Reply("Вattery."), Reply("Привет.\nAll good.\nHello."))
        val ribbon = FakeRibbon()
        run(engine, ribbon, "How are you?")
        assertEquals(3, engine.calls.size)
        assertTrue(engine.calls.all { call -> call.messages.any { it.second == ReplyLanguage.ENGLISH } })
        assertEquals("All good.", ribbon.closed?.first)
    }

    @Test fun englishInQuotesAndCodeDoesNotChangeRussianConversation() {
        for (text in listOf("Что означает «How are you?»", "Объясни `fun main() = sayHello()`",
            "Посмотри https://example.com/how/to/help", "Что за ошибка file not found?", "Объясни where the file is stored", "val a = build()", "Kotlin", "👍")) {
            assertFalse(text, ReplyLanguage.english(text))
            assertEquals(ConversationJournal.STUB, ReplyLanguage.stub(text))
        }
        assertTrue(ReplyLanguage.english("Hello!"))
        assertTrue(ReplyLanguage.english("What does «хорошо» mean?"))
        assertFalse(ReplyLanguage.english("Александр, спасибо!"))
        assertTrue(words.check("A fresh idea.", emptySet()).isNotEmpty())
        assertTrue(words.check("A fresh idea.", emptySet(), english = true).isEmpty())
        assertTrue(words.check("coдe", emptySet(), english = true).isNotEmpty())
        assertTrue(words.check("воспаминания", emptySet(), english = true).isNotEmpty())
    }


    private val fencing = listOf("Я состою в клубе исторического фехтования.")

    @Test
    fun `чужое «я» — вторая попытка с DRY против фраз собеседника, ложится вторая`() {
        val e = FakeEngine(Reply("Я состою в клубе исторического фехтования."), Reply("Ты состоишь в клубе фехтования."))
        val r = FakeRibbon(theirs = fencing)
        val res = run(e, r, damage = null)
        val cause = res.intercept?.cause
        assertTrue(cause.toString(), cause is AnswerLadder.Cause.Appropriated)
        assertEquals(fencing.single(), e.calls[1].dry)
        assertEquals("Ты состоишь в клубе фехтования." to "Я состою в клубе исторического фехтования.", r.closed)
        assertFalse(res.intercept!!.secondAppropriates)
    }

    @Test
    fun `чужое «я» и во второй — три варианта, вариант с копией бракуется`() {
        val e = FakeEngine(
            Reply("Я состою в клубе исторического фехтования."),
            Reply("- Я состою в клубе исторического фехтования."),
            Reply("1. Я состою в клубе исторического фехтования.\n2. Ты фехтуешь в клубе.\n3. Привет."),
        )
        val r = FakeRibbon(theirs = fencing)
        val res = run(e, r, damage = null)
        assertTrue(res.intercept!!.secondAppropriates)
        val third = res.intercept!!.third!!
        assertEquals("перепутаны «я» и «ты»", third.variants.first().second)
        assertEquals("Ты фехтуешь в клубе.", third.chosen)
    }

    @Test
    fun `слова текущего собеседника проверяются на всех ступенях`() {
        val sentence = "Я работаю по субботам."
        val correct = "Ты работаешь по субботам."
        val engine = FakeEngine(Reply(sentence), Reply(sentence), Reply("1. $sentence\n2. $correct\n3. Привет."))
        val ribbon = FakeRibbon(speaker = sentence)
        val result = run(engine, ribbon, question = "Слова нескольких людей в группе", damage = null)
        assertTrue(result.intercept?.cause is AnswerLadder.Cause.Appropriated)
        assertEquals(correct, result.kept)
        assertTrue(engine.calls[1].messages.last().second.contains("«Я» — агент"))
        assertTrue(engine.calls[2].messages.last().second.contains("три разных"))
    }

    @Test
    fun `при двух участниках проверка меняет направление через обычную повторную попытку`() {
        val sentence = "Я строю тебе Кузницу."
        val correct = "Ты строишь мне Кузницу."
        val engine = FakeEngine(Reply("Я тебе строю Кузницу."), Reply(correct))
        val result = run(engine, FakeRibbon(speaker = sentence), question = sentence, damage = null)
        assertTrue(result.intercept?.cause is AnswerLadder.Cause.Appropriated)
        assertEquals(correct, result.kept)
        assertEquals(2, engine.calls.size)
        val clean = FakeEngine(Reply(correct))
        assertEquals(correct, run(clean, FakeRibbon(speaker = sentence), question = sentence, damage = null).kept)
        assertEquals(1, clean.calls.size)
    }

    @Test
    fun `путаницу лиц нельзя отправить запасным ответом`() {
        val sentence = "У тебя в памяти сохранилась последняя запись."
        val engine = FakeEngine(Reply(sentence), Reply(sentence), Reply("$sentence\n$sentence\n$sentence"))
        val stencil = WordDamage.fromWords(sentence.trimEnd('.').lowercase().split(' '))
        val result = run(engine, FakeRibbon(speaker = sentence), question = "Слова нескольких людей в группе", damage = stencil)
        assertTrue(result.hidden)
        assertFalse(result.rejectedFirstCanBeSent)
        assertNull(result.kept)
        assertTrue(com.uroboros.gate.ChatTurnMeter.ladderNote(result, sentFirst = false).contains("годного ответа нет"))
    }

    @Test
    fun `без фраз собеседника чужое «я» не ловится`() {
        val e = FakeEngine(Reply("Я состою в клубе исторического фехтования."))
        val r = FakeRibbon()
        assertNull(run(e, r, damage = null).intercept)
    }

    @Test
    fun `цитата в кавычках — не присвоение`() {
        val e = FakeEngine(Reply("Ты говорил: «Я состою в клубе исторического фехтования»."))
        val r = FakeRibbon(theirs = fencing)
        assertNull(run(e, r, damage = null).intercept)
    }

    @Test
    fun `чистый ответ — один проход, ложится как есть, перехвата нет`() {
        val e = FakeEngine(Reply("Привет! Всё хорошо."))
        val r = FakeRibbon()
        val res = run(e, r)
        assertEquals("Привет! Всё хорошо." to null, r.closed)
        assertEquals(1, e.calls.size)
        assertTrue(e.calls[0].first)
        assertEquals(0, e.calls[0].stable)
        assertNull(res.intercept)
        assertFalse(res.glanced)
        assertEquals(GenerationEnd.COMPLETED, res.generationEnd)
    }

    @Test
    fun `вызов приборов — доска и второй проход, ответ его, сказанное до вызова не в ответе`() {
        val e = FakeEngine(Reply("Гляну. $call"), Reply("В памяти у меня 677 записей."))
        val r = FakeRibbon()
        val res = run(e, r)
        assertEquals("В памяти у меня 677 записей." to null, r.closed)
        assertTrue(res.glanced)
        val second = e.calls[1].messages
        assertEquals(ConversationJournal.ROLE_ASSISTANT to Glance.callMessage("Гляну. "), second[1])
        assertTrue(second[2].second.startsWith("<tool_response>\n${Glance.DESK_HEADER}\n"))
        assertTrue("Память: записей 677" in second[2].second)
        assertFalse(e.calls[1].first)
    }

    @Test
    fun `доска по слову вопроса — уже в первом проходе, проход один`() {
        val e = FakeEngine(Reply("В памяти у меня 677 записей."))
        val r = FakeRibbon()
        val res = run(e, r, question = "Сколько записей?", deskFirst = "записей")
        assertEquals("В памяти у меня 677 записей." to null, r.closed)
        assertEquals(1, e.calls.size)
        assertTrue(e.calls[0].first)
        assertEquals(0, e.calls[0].stable)
        val msgs = e.calls[0].messages
        assertEquals(ConversationJournal.ROLE_ASSISTANT to Glance.callMessage(""), msgs[1])
        assertTrue(msgs[2].second.startsWith("<tool_response>\n${Glance.DESK_HEADER}\n"))
        assertTrue("Память: записей 677" in msgs[2].second)
        assertTrue(res.glanced)
        assertEquals("записей", res.deskByCode)
        assertFalse(res.glanceRetried)
    }

    @Test
    fun `доска по слову — вызов модели после неё режется, пусто — один повтор`() {
        val e = FakeEngine(Reply(call), Reply("В памяти у меня 677 записей. $call"))
        val r = FakeRibbon()
        val res = run(e, r, deskFirst = "записей")
        assertTrue(res.glanceRetried)
        assertEquals("В памяти у меня 677 записей." to null, r.closed)
        assertEquals(GenerationEnd.COMPLETED, res.generationEnd)
        assertEquals(2, e.calls.size)
    }

    @Test
    fun `без слова доска не показывается, и пометки нет`() {
        val e = FakeEngine(Reply("Привет! Всё хорошо."))
        val res = run(e)
        assertEquals(1, e.calls.size)
        assertEquals(1, e.calls[0].messages.size)
        assertFalse(res.glanced)
        assertNull(res.deskByCode)
    }

    @Test
    fun `gate отказал в доске по слову - проход обычный, доски в запросе нет, отказ назван`() {
        val e = FakeEngine(Reply("В памяти у меня 677 записей."))
        val r = FakeRibbon()
        val res = run(e, r, question = "Сколько записей?", deskFirst = "записей", deskGate = { "идёт голосовой ход" })
        // Обычный первый проход: одна генерация, запрос без доски и её вызова.
        assertEquals(1, e.calls.size)
        assertEquals(1, e.calls[0].messages.size)
        assertNull(res.deskByCode)
        assertEquals("идёт голосовой ход", res.deskRefusedBy)
        assertFalse(res.glanced)
        assertEquals("В памяти у меня 677 записей." to null, r.closed)
    }

    @Test
    fun `gate отказал, модель позвала приборы сама - доска ей показана, отказ назван`() {
        val e = FakeEngine(Reply("Гляну. $call"), Reply("В памяти у меня 677 записей."))
        val res = run(e, deskFirst = "записей", deskGate = { "тепло" })
        assertNull(res.deskByCode)
        assertEquals("тепло", res.deskRefusedBy)
        // Слово не показало доску, но модель просит сама - её вызов услышан.
        assertTrue(res.glanced)
        assertEquals(2, e.calls.size)
        assertEquals(ConversationJournal.ROLE_ASSISTANT to Glance.callMessage("Гляну. "), e.calls[1].messages[1])
    }

    @Test
    fun `gate спрашивается только по слову - без слова и без доски не спрашивается`() {
        val e = FakeEngine(Reply("Привет! Всё хорошо."))
        var asked = false
        val res = run(e, deskGate = { asked = true; "тепло" })
        assertFalse(asked)
        assertNull(res.deskRefusedBy)
        assertFalse(res.glanced)
    }

    @Test
    fun `доска по слову и перехват — вторая попытка видит ту же доску`() {
        val e = FakeEngine(Reply("Записей у меня повторяюек много."), Reply("В памяти у меня 677 записей."))
        val r = FakeRibbon()
        val res = run(e, r, deskFirst = "записей")
        assertTrue(res.intercept?.cause is AnswerLadder.Cause.Damage)
        assertEquals(2, e.calls.size)
        assertEquals(e.calls[0].messages, e.calls[1].messages)
        assertEquals("В памяти у меня 677 записей." to "Записей у меня повторяюек много.", r.closed)
    }

    @Test
    fun `второй вызов подряд режется, и проход считается кончившимся сам`() {
        val e = FakeEngine(Reply(call), Reply("В памяти у меня 677 записей. $call"))
        val r = FakeRibbon()
        val res = run(e, r)
        assertEquals("В памяти у меня 677 записей." to null, r.closed)
        assertEquals(GenerationEnd.COMPLETED, res.generationEnd)
        assertEquals(2, e.calls.size)
    }

    @Test
    fun `после доски пусто — один повтор, и только один`() {
        val e = FakeEngine(Reply(call), Reply(call), Reply("В памяти у меня 677 записей."))
        val r = FakeRibbon()
        val res = run(e, r)
        assertTrue(res.glanceRetried)
        assertEquals("В памяти у меня 677 записей." to null, r.closed)
        assertEquals(3, e.calls.size)

        val empty = FakeEngine(Reply(call), Reply(call), Reply(call))
        val rr = FakeRibbon()
        val res2 = run(empty, rr)
        assertEquals(3, empty.calls.size)
        assertNull(rr.closed)
        assertEquals(0, res2.tokensSeen)
    }

    @Test
    fun `остановка перед доской — второго прохода нет, и сказано чем`() {
        val e = FakeEngine(Reply("Сейчас гляну. $call"))
        val r = FakeRibbon()
        val res = run(e, r, halt = { "сторож: нагрев" })
        assertEquals(1, e.calls.size)
        assertEquals("сторож: нагрев", res.haltedBy)
        assertTrue(res.glanced)
    }

    @Test fun timeoutAfterEmptyDeskCannotStartAnotherPass() {
        val engine = FakeEngine(Reply(""), Reply("", GenerationEnd.WATCHDOG_TIMEOUT))
        val ribbon = FakeRibbon()
        val result = run(engine, ribbon, deskFirst = "записей")
        assertTrue(result.glanceRetried)
        assertEquals(2, engine.calls.size)
        assertEquals(GenerationEnd.WATCHDOG_TIMEOUT, result.generationEnd)
        assertNull(result.kept)
        assertNull(ribbon.closed)
    }

    @Test fun timedOutRetryKeepsOnlyTheCheckedCompleteAnswer() {
        val first = "Я люблю гулять по лесу и собирать грибы осенью."
        val turns = listOf(ConversationJournal.Turn(userContent = "Что любишь?", agentContent = first, question = "Что любишь?"))
        val ribbon = FakeRibbon(turns)
        val engine = FakeEngine(Reply(first), Reply("Спасибо, у меня", GenerationEnd.WATCHDOG_TIMEOUT))
        val result = run(engine, ribbon)
        assertEquals(GenerationEnd.WATCHDOG_TIMEOUT, result.intercept?.secondEnd)
        assertEquals(first, result.kept)
        assertEquals(2, engine.calls.size)
    }

    @Test fun technicalTermKeepsTheOriginalQuestion() {
        val detector = com.uroboros.memory.nav.TestVerbs.stencil
        val good = "Интересно, какой конфиг собираешь?"
        val ask = "Собираю новый компьютер."
        assertEquals(listOf("конфиг"), detector.check(good, emptySet()))
        val engine = FakeEngine(Reply(good))
        assertEquals(good, run(engine, FakeRibbon(current = ask), ask, damage = detector).kept)
        assertEquals(1, engine.calls.size)
        for (sample in listOf("Измени промпт.", "Нейросеть отвечает.", "Открой системник.")) {
            assertTrue(sample, detector.checkReply(sample, emptySet(), false).isEmpty())
        }
        for (word in "конфиг конфига конфигу конфигом конфиге конфиги конфигов конфигам конфигами конфигах".split(" ")) {
            assertTrue(word, detector.checkReply(word, emptySet(), false).isEmpty())
        }
    }

    @Test fun aKnownTermDoesNotExcuseDamageOrEcho() {
        val detector = com.uroboros.memory.nav.TestVerbs.stencil
        for (bad in listOf("Конфиг людьмами", "конФиг", "конфиг新", "кoнфиг", "конффиг", "конфигамиами", "конфиг wipe", "промптт", "нейросетямиами", "систеМник")) {
            assertTrue(bad, detector.checkReply(bad, emptySet(), false).isNotEmpty())
        }
        val ask = "Покажи конфиг домашнего сервера."
        val engine = FakeEngine(Reply(ask), Reply("Можешь уточнить вопрос?"))
        assertEquals("Можешь уточнить вопрос?", run(engine, FakeRibbon(current = ask), ask, damage = detector).kept)
        assertEquals(2, engine.calls.size)
    }

    @Test fun aDamagedCandidateCannotDiscardItsCleanTwin() {
        val bad = "Сегодня поГода."
        val clean = "Сегодня погода."
        fun decide(third: String, question: String = "Как дела?"): AnswerLadder.Third {
            val engine = FakeEngine(Reply("Порчаслово."), Reply("Порчаслово."), Reply(third))
            val result = run(engine, question = question)
            assertEquals(3, engine.calls.size)
            val choice = checkNotNull(result.intercept?.third)
            assertTrue(choice.variants.size <= 3)
            assertEquals(choice.chosen, result.kept)
            return choice
        }
        assertEquals(clean, decide("$bad\n$clean\nПорчаслово.").chosen)
        assertEquals(clean, decide("$clean\n$bad\nПорчаслово.").chosen)
        assertEquals("Привет.", decide("$bad\n$clean\nПривет.").chosen)
        assertEquals("Привет.", decide("$bad\n$clean\nПорчаслово.\nПривет.").chosen)
        assertTrue(decide("$bad\nСегодня погоДа.\nПорчаслово.").hidden)
        val repeated = "Сегодня мы просто болтаем про лес и грибы."
        val echo = decide("Сегодня мы просто болтаем про лес и грИбы.\n$repeated\nПорчаслово.", repeated)
        assertTrue(echo.variants.toString(), echo.hidden)
        assertTrue(echo.variants.any { it.first == repeated && it.second != null })
        // Приоритет у готового ответа. Ночное зеркало сохраняет собственную меру дублей.
        assertEquals(listOf(bad), com.uroboros.memory.dream.Mirror.parse("$bad\n$clean"))
        assertEquals(1, decide("$bad\n$bad\n$bad").variants.size)
    }

    @Test
    fun `порча — вторая попытка на том же запросе, чистая вторая ложится, первый отброшен`() {
        val e = FakeEngine(Reply("Привет, всё повторяюек хорошо."), Reply("Привет, всё хорошо."))
        val r = FakeRibbon()
        val res = run(e, r)
        assertTrue(res.intercept?.cause is AnswerLadder.Cause.Damage)
        assertEquals("Привет, всё хорошо." to "Привет, всё повторяюек хорошо.", r.closed)
        assertEquals(0, e.calls[1].stable)
        assertNull(e.calls[1].dry)
    }

    @Test fun thirdAttemptOnlyReceivesAnswersVisibleToTheModel() {
        val prompt = "Пользователь молчит больше часа. Пока пользователь этого не видел, со мной было: " +
            "замедление. Расскажи пользователю об этом одной-двумя фразами, от себя."
        val report = ConversationJournal.Turn(prompt, "Сообщение о нагреве.", "")
        val talk = ConversationJournal.Turn("Где?", "Возле озера.", "Где?")
        val e = FakeEngine(Reply("Привет повторяюек."), Reply("Привет порчаслово."),
            Reply("Первый вариант ответа про лес."))
        run(e, FakeRibbon(listOf(talk, report, report, report)))
        assertEquals(talk.agentContent, e.calls[2].dry)
    }

    @Test
    fun `порча и во второй — три варианта, взят первый годный`() {
        val e = FakeEngine(
            Reply("Привет повторяюек."),
            Reply("Привет порчаслово."),
            Reply("Вариант кривойслов.\nПервый вариант ответа про лес.\nВторой вариант ответа про реку."),
        )
        val r = FakeRibbon()
        val res = run(e, r)
        val third = res.intercept!!.third!!
        assertEquals("Первый вариант ответа про лес.", third.chosen)
        assertEquals("Первый вариант ответа про лес." to "Привет повторяюек.", r.closed)
        assertEquals(ConversationJournal.ROLE_SYSTEM to AnswerLadder.THREE_VARIANTS_ASK, e.calls[2].messages.last())
        assertTrue(e.calls[2].dry != null)
    }

    @Test
    fun `годного нет ни в одном — канал решает, что значит «скрыть», первый ответ ему отдан`() {
        val e = FakeEngine(Reply("Привет повторяюек."), Reply("Привет порчаслово."), Reply("Кривойслов раз.\nКривойслов два."))
        val r = FakeRibbon()
        val res = run(e, r)
        assertTrue(res.hidden)
        assertNull(r.closed)
        assertEquals("Привет повторяюек.", r.hidden!!.second)
    }

    @Test
    fun `повтор прошлого ответа — вторая попытка без хода-образца и без снимка`() {
        val past = "Я люблю гулять по лесу и собирать грибы осенью."
        val turns = listOf(ConversationJournal.Turn(userContent = "Что любишь?", agentContent = past, question = "Что любишь?"))
        val e = FakeEngine(Reply(past), Reply("Спасибо, у меня всё хорошо."))
        val r = FakeRibbon(turns)
        val res = run(e, r, question = "Как дела?")
        val cause = res.intercept?.cause
        assertTrue(cause is AnswerLadder.Cause.Repeat)
        assertEquals(setOf(0), (cause as AnswerLadder.Cause.Repeat).without)
        assertTrue("(без [0])" in e.calls[1].messages[0].second)
        assertNull(e.calls[1].stable)
        assertEquals("Спасибо, у меня всё хорошо." to past, r.closed)
    }

    @Test
    fun `копия записи своей речи — вторая попытка без этой записи, ходы и снимок на месте`() {
        val own = "Я говорил в прошлом разговоре, на днях: «Я люблю гулять по лесу и собирать грибы осенью.»."
        val e = FakeEngine(Reply("Я люблю гулять по лесу и собирать грибы осенью."), Reply("Спасибо, у меня всё хорошо."))
        val r = FakeRibbon(own = listOf(own))
        val res = run(e, r, question = "Как дела?")
        val cause = res.intercept?.cause as AnswerLadder.Cause.Repeat
        assertEquals(emptySet<Int>(), cause.without)
        assertEquals(setOf(own), cause.withoutRecall)
        assertTrue("(без записей 1)" in e.calls[1].messages[0].second)
        assertEquals(0, e.calls[1].stable)
        assertEquals("Спасибо, у меня всё хорошо." to "Я люблю гулять по лесу и собирать грибы осенью.", r.closed)
    }

    /** Проверка на молчание: ответ по делу рядом с записью своей речи не перехватывается. */
    @Test
    fun `запись своей речи без копии — перехвата нет`() {
        val own = "Я говорил в прошлом разговоре, на днях: «Я люблю гулять по лесу и собирать грибы осенью.»."
        val e = FakeEngine(Reply("Спасибо, у меня всё хорошо."))
        val res = run(e, FakeRibbon(own = listOf(own)), question = "Как дела?")
        assertNull(res.intercept)
        assertEquals(1, e.calls.size)
    }

    @Test
    fun `оборванный ответ с порчей скрывается без повторного прогона`() {
        val e = FakeEngine(Reply("Привет повторяюек", end = GenerationEnd.WATCHDOG_CRITICAL))
        val r = FakeRibbon()
        val res = run(e, r)
        assertNull(res.intercept)
        assertEquals(GenerationEnd.WATCHDOG_CRITICAL, res.generationEnd)
        assertEquals(1, e.calls.size)
        assertTrue(res.hidden)
        assertNull(r.closed)
    }

    @Test
    fun `остановка перед второй попыткой скрывает испорченный ответ`() {
        val e = FakeEngine(Reply("Привет, всё повторяюек хорошо."))
        val r = FakeRibbon()
        val res = run(e, r, halt = { "аварийный стоп" })
        assertNull(res.intercept)
        assertEquals("аварийный стоп", res.haltedBy)
        assertTrue(res.hidden)
        assertNull(r.closed)
        assertEquals(1, e.calls.size)
    }

    @Test
    fun `обрыв второй или третьей попытки не возвращает испорченный ответ`() {
        for (replies in listOf(
            arrayOf(Reply("Привет повторяюек."), Reply("Привет", GenerationEnd.WATCHDOG_CRITICAL)),
            arrayOf(Reply("Привет повторяюек."), Reply("Привет порчаслово."), Reply("Привет", GenerationEnd.WATCHDOG_CRITICAL)),
        )) {
            val engine = FakeEngine(*replies)
            val ribbon = FakeRibbon()
            val result = run(engine, ribbon)
            assertTrue(result.hidden)
            assertNull(result.kept)
            assertNull(ribbon.closed)
            assertEquals(replies.size, engine.calls.size)
        }
    }

    @Test
    fun `детектор не загружен — порча не ловится, ход ложится как есть`() {
        val e = FakeEngine(Reply("Привет повторяюек."))
        val r = FakeRibbon()
        val res = run(e, r, damage = null)
        assertNull(res.intercept)
        assertEquals("Привет повторяюек." to null, r.closed)
    }

    @Test fun timeoutBeforeFirstTokenDoesNotRetryOrChooseAnAnswer() {
        val engine = FakeEngine(Reply("", GenerationEnd.WATCHDOG_TIMEOUT))
        val ribbon = FakeRibbon()
        val result = run(engine, ribbon)
        assertEquals(1, engine.calls.size)
        assertEquals(0, result.tokensSeen)
        assertEquals(GenerationEnd.WATCHDOG_TIMEOUT, result.generationEnd)
        assertNull(result.intercept)
        assertNull(result.kept)
        assertNull(ribbon.closed)
        assertNull(ribbon.hidden)
    }

    @Test
    fun `ноль знаков — ход не ложится`() {
        val e = FakeEngine(Reply(""))
        val r = FakeRibbon()
        val res = run(e, r)
        assertEquals(0, res.tokensSeen)
        assertNull(r.closed)
        assertNull(r.hidden)
    }

    @Test
    fun `петля до потолка — правило с потолком канала`() {
        val looped = (1..6).joinToString(" ") { "Я люблю гулять по лесу и собирать грибы осенью." }
        assertTrue(AnswerLadder.loopAtCeiling(looped, 300, 300) != null)
        assertNull(AnswerLadder.loopAtCeiling(looped, 299, 300))
    }

    @Test fun keptSentenceIsVerbatimAndUsesOnlyTwoGenerations() {
        com.uroboros.memory.nav.TestVerbs.install()
        val message = "Заказал новый комплект оперативной памяти."
        val question = "Какой процессор выбрал?"
        val spoiled = "Желаю усПехов."
        val echoed = "Новый комплект оперативной памяти. $question"
        val source = AnswerLadder.SentenceSource.SECOND
        for ((first, second, expected) in listOf(
            Triple(spoiled, echoed, source),
            Triple(echoed, spoiled, AnswerLadder.SentenceSource.FIRST),
            Triple(spoiled, "$spoiled $question", source),
            Triple(spoiled, "$question СпасИбо!", source),
        )) {
            val engine = FakeEngine(Reply(first), Reply(second), Reply("1. Привет."))
            val ribbon = FakeRibbon()
            val r = run(engine, ribbon, message, damage = com.uroboros.memory.nav.TestVerbs.stencil)
            val i = checkNotNull(r.intercept)
            assertEquals("$first / $second / $i", expected, i.sentenceSource)
            assertEquals(2, engine.calls.size)
            assertEquals(question, r.kept)
            assertEquals(question to first, ribbon.closed)
            assertEquals(first, r.answer)
            assertEquals(second, i.secondAnswer)
            assertTrue(i.replaced)
            assertFalse(i.letterRestored)
            assertFalse(r.hidden)
            assertNull(i.third)
            assertTrue(com.uroboros.gate.ChatTurnMeter.ladderNote(r, false).contains(expected.note))
        }
    }

    @Test fun cleanSecondAndLetterRepairHavePriorityOverShortening() {
        val ask = "Как сегодня погода?"
        val first = "СпасИбо! Мы любим собирать грибы."
        val stencil = com.uroboros.memory.nav.TestVerbs.stencil
        for (second in listOf("Сегодня прекрасная погода.", "Сегодня прекрасная погОда.")) {
            val engine = FakeEngine(Reply(first), Reply(second))
            val r = run(engine, FakeRibbon(), ask, damage = stencil)
            assertEquals(2, engine.calls.size)
            assertNull(r.intercept!!.sentenceSource)
            assertEquals("Сегодня прекрасная погода.", r.kept)
        }
    }

    @Test fun preserveTheConditionWhenItsLetterCanBeRestored() {
        val ask = "Расскажу после обеда."
        val second = "Какой процессор выбрал? Только поСле доставки."
        val engine = FakeEngine(Reply("Желаю усПехов."), Reply(second))
        val r = run(engine, FakeRibbon(), ask, damage = com.uroboros.memory.nav.TestVerbs.stencil)
        assertTrue(r.intercept!!.letterRestored)
        assertNull(r.intercept!!.sentenceSource)
        assertEquals("Какой процессор выбрал? Только после доставки.", r.kept)
    }

    @Test fun noRemovalOfConditionsRolesOrArbitraryDamage() {
        com.uroboros.memory.nav.TestVerbs.install()
        val ask = "Заказал новый комплект оперативной памяти."
        val intro = "Новый комплект оперативной памяти."
        val good = "Какой процессор выбрал?"
        val damaged = "Желаю усПехов."
        fun third(answer: String, current: String = ask, copy: String? = null,
                  history: List<ConversationJournal.Turn> = emptyList(), board: String? = null) {
            val engine = FakeEngine(Reply(damaged), Reply(answer), Reply("1. Привет."))
            val ribbon = FakeRibbon(history, current = current, requested = copy)
            val r = run(engine, ribbon, ask, damage = com.uroboros.memory.nav.TestVerbs.stencil, deskFirst = board)
            assertEquals("$current / $answer", 3, engine.calls.size)
            assertNull(r.intercept!!.sentenceSource)
            assertEquals("Привет.", r.kept)
        }
        third("$intro $good", current = "Другой участник чата.")
        third("$intro $good", current = "Не заказал новый комплект оперативной памяти.")
        third("$intro $good", current = "Если заказал новый комплект оперативной памяти, проверь заказ.")
        third("$intro $good", current = "Заказал новый комплект оперативной памяти?")
        third("$intro $good", copy = "Повтор.")
        third("$intro $good", board = "заряд")
        third("$intro $good", current = "")
        third("$intro $good", current = "Повтори последний ответ.")
        third("$intro Какой он будет?")
        third("$intro Какой проЦессор выбрал?")
        third("$intro $good", history = listOf(ConversationJournal.Turn("Тема", good, "Тема", at = 1L)))
        third("$damaged $intro")
        third("$damaged Я заказал новый комплект оперативной памяти.")
        for (text in listOf(
            "ТоЛько после проверки. $good", "$good Если ты не протИв.",
            "Я ошИбся. $good", "$good Не сейЧас.", "СпасИбо, но нет. $good",
            "СпасИбо! Скажи.", "$damaged «$good»", "$damaged 1. $good",
            "$damaged $good Продолжение.", "$damaged\n$good", "$damaged Какой процессор выбрал",
            "$damaged Какой процессор выбрал 2?", "$damaged Но какой процессор выбрал?",
        )) third(text)
    }

    @Test fun noSentenceAfterWatchdogOrAtTheTokenCeiling() {
        val good = "СпасИбо! Какой процессор выбрал?"
        val damaged = "Желаю усПехов."
        val stencil = com.uroboros.memory.nav.TestVerbs.stencil
        val engine = FakeEngine(Reply(good), Reply(good, GenerationEnd.WATCHDOG_TIMEOUT))
        val r = run(engine, damage = stencil)
        assertEquals(2, engine.calls.size)
        assertNull(r.intercept!!.sentenceSource)
        assertNull(r.kept)
        val stopped = FakeEngine(Reply(good), Reply(damaged))
        val halted = run(stopped, halt = { if (stopped.calls.size == 2) "стоп" else null }, damage = stencil)
        assertEquals(2, stopped.calls.size)
        assertNull(halted.intercept!!.sentenceSource)
        val capped = FakeEngine(Reply(damaged), Reply(good), Reply("1. Привет."))
        val result = runBlocking {
            AnswerLadder(capped, good.length / 4 + 1, { stencil }).run(FakeRibbon(), "Как дела?", null, { null })
        }
        assertEquals(3, capped.calls.size)
        assertNull(result.intercept!!.sentenceSource)
    }

    @Test fun thirdTriesAllWholeVariantsBeforeKeepingASentence() {
        com.uroboros.memory.nav.TestVerbs.install()
        val message = "Заказал новый комплект оперативной памяти."
        val damaged = "Желаю усПехов."
        val good = "Какой процессор выбрал?"
        val part = "Новый комплект оперативной памяти. $good"
        fun check(variants: String, expected: String?, number: Int?) {
            val engine = FakeEngine(Reply(damaged), Reply(damaged), Reply(variants))
            val ribbon = FakeRibbon()
            val r = run(engine, ribbon, message, damage = com.uroboros.memory.nav.TestVerbs.stencil)
            val third = checkNotNull(r.intercept?.third)
            assertEquals(variants, 3, engine.calls.size)
            assertEquals(variants, expected, r.kept)
            assertEquals(expected, third.chosen)
            assertEquals(expected == null, r.hidden)
            assertEquals(number, third.sentenceNumber)
            if (number != null) {
                assertTrue(third.variants.all { it.second != null })
                assertEquals(expected to damaged, ribbon.closed)
                assertTrue(com.uroboros.gate.ChatTurnMeter.ladderNote(r, false).contains("№$number"))
            }
        }
        check("1. $damaged\n2. $part\n3. СпасИбо!", good, 2)
        check("1. $part\n2. Привет.", "Привет.", null)
        check("1. «$part»", null, null)
        check("1. $part\n2. $call", null, null)
        check("1. $damaged Только при услОвии.", null, null)
    }
}
