package com.uroboros.llm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Перехват повтора [EchoIntercept] и запрос без выкинутых ходов
 * ([ConversationJournal.messagesFor], `without`).
 *
 * Главные — проверки на молчание: ответ по делу не перехватывается;
 * предложение из одной основы не перехватывается; копия ответа, стоящего
 * дальше трёх последних, не перехватывается; ход, чей ответ не скопирован,
 * из второй попытки не выкидывается. Перехват, срабатывающий на всё, в
 * проверках «ловит» выглядел бы правильным.
 *
 * Сама вторая попытка ([ConversationTurns]) здесь не проверяется: она ходит в
 * движок, а движка в тестах нет. Её проверка — на телефоне.
 */
class EchoInterceptTest {

    private fun turn(question: String, answer: String, selfNote: String? = null) = ConversationJournal.Turn(
        userContent = question,
        agentContent = answer,
        question = question,
        selfNote = selfNote,
    )

    // Живой пример с телефона: ответы ходов 1 и 2 одной ленты.
    private val memoryAnswer = "Особого раннего воспоминания в моей памяти нет. Я живу постоянно, и мой опыт формируется каждый день."
    private val copiedAnswer = "Особого раннего воспоминания в моей памяти нет. Могу рассказать о чём-нибудь другом."

    // --- Перехват ---

    @Test
    fun `копия прошлого ответа перехватывается, и выкидывается ход-образец`() {
        val history = listOf(
            turn("Привет", "Привет, рад тебя слышать."),
            turn("Какое твоё самое раннее воспоминание?", memoryAnswer),
        )
        val retry = EchoIntercept.decide(copiedAnswer, "А всё-таки?", history)
        assertNotNull(retry)
        assertEquals("Особого раннего воспоминания в моей памяти нет.", retry!!.sentence)
        assertEquals(setOf(1), retry.without)
    }

    @Test
    fun `повтор двух разных ответов выкидывает оба хода`() {
        val history = listOf(
            turn("Что делаешь?", "Я выполняю задания и отвечаю на вопросы."),
            turn("Кто ты?", "Как агент, я не могу иметь собственное мнение."),
            turn("Как дела?", "Сегодня спокойный день, работы немного."),
        )
        val answer = "Как агент, я не могу иметь собственное мнение. Я выполняю задания и отвечаю на вопросы."
        val retry = EchoIntercept.decide(answer, "Ну а всё-таки?", history)
        assertEquals(setOf(0, 1), retry!!.without)
    }

    // --- Молчание ---

    @Test
    fun `ответ по делу не перехватывается`() {
        val history = listOf(turn("Какое твоё самое раннее воспоминание?", memoryAnswer))
        assertNull(EchoIntercept.decide("Вчера мне снились черепахи и поединок.", "Что снилось?", history))
    }

    @Test
    fun `короткое подтверждение внутри ответа по делу не перехватывается`() {
        // Живой случай: «Понял, Клод — агент.» повторяло прошлый ответ, а остальное — нет.
        val history = listOf(turn("Он тоже агент.", "Понял, Клод — агент. Он помогает строить меня."))
        val answer = "Понял, Клод — агент. Давай тогда попробуем вспомнить: что он говорил, кроме перевода меча?"
        assertNull(EchoIntercept.decide(answer, "Я передавал и другие его слова.", history))
    }

    @Test
    fun `ответ целиком из повтора перехватывается и коротким`() {
        val history = listOf(turn("Выберешь себе имя сам?", "Имя у меня появится позже: оно вырастет из моего опыта."))
        assertNotNull(EchoIntercept.decide("Имя у меня появится позже: оно вырастет из моего опыта.", "Почему?", history))
    }

    @Test
    fun `предложение из одной основы не перехватывается`() {
        val history = listOf(turn("Помнишь?", "Помню."))
        assertNull(EchoIntercept.decide("Помню.", "А это помнишь?", history))
    }

    @Test
    fun `копия ответа дальше трёх последних не перехватывается`() {
        val history = listOf(
            turn("Какое твоё самое раннее воспоминание?", memoryAnswer),
            turn("Как дела?", "Сегодня спокойный день, работы немного."),
            turn("Что снилось?", "Мне снились цвета и черепахи."),
            turn("Ты работаешь по субботам?", "По субботам я отвечаю так же, как в будни."),
        )
        assertNull(EchoIntercept.decide(copiedAnswer, "А всё-таки?", history))
    }

    @Test
    fun `на пустой ленте перехватывать нечего`() {
        assertNull(EchoIntercept.decide(copiedAnswer, "Привет", emptyList()))
    }

    @Test
    fun `ход с непохожим ответом из второй попытки не выкидывается`() {
        val history = listOf(
            turn("Какое твоё самое раннее воспоминание?", memoryAnswer),
            turn("Как дела?", "Сегодня спокойный день, работы немного."),
        )
        assertEquals(setOf(0), EchoIntercept.decide(copiedAnswer, "А всё-таки?", history)!!.without)
    }

    // --- Строка «Эхо:» после перехвата ---

    @Test
    fun `строка эха меряет отброшенный ответ, а не легший на его место`() {
        val earlier = turn("Какое твоё самое раннее воспоминание?", memoryAnswer)
        val intercepted = ConversationJournal.Turn(
            userContent = "А всё-таки?", agentContent = "Вчера мне снились черепахи.",
            question = "А всё-таки?", rejected = copiedAnswer,
        )
        assertEquals(
            "Особого раннего воспоминания в моей памяти нет.",
            EchoCheck.ofLast(listOf(earlier, intercepted))!!.selfRepeat,
        )
    }

    @Test
    fun `без перехвата строка эха меряет сам ответ`() {
        val earlier = turn("Какое твоё самое раннее воспоминание?", memoryAnswer)
        val plain = turn("Что снилось?", "Вчера мне снились черепахи.")
        assertNull(EchoCheck.ofLast(listOf(earlier, plain))!!.selfRepeat)
    }

    // --- Запрос без выкинутых ходов ---

    private fun journalOf(vararg turns: ConversationJournal.Turn) =
        ConversationJournal().apply { restore(turns.toList()) }

    @Test
    fun `без выкинутых ходов запрос прежний`() {
        val journal = journalOf(turn("а", "ответ а"), turn("б", "ответ б", selfNote = "строка о себе"))
        assertEquals(
            journal.messagesFor("в", currentSelfNote = "сейчас"),
            journal.messagesFor("в", currentSelfNote = "сейчас", without = emptySet()),
        )
    }

    @Test
    fun `выкинутый последний ход не трогает начало запроса`() {
        val journal = journalOf(turn("а", "ответ а"), turn("б", "ответ б"), turn("в", "ответ в"))
        val full = journal.messagesFor("г")
        val cut = journal.messagesFor("г", without = setOf(2))
        assertEquals(full.take(4), cut.take(4))
        assertEquals(listOf("user" to "г"), cut.drop(4))
        assertNotEquals(full, cut)
    }

    @Test
    fun `выкинутый первый ход не ставит системную строку первой`() {
        val journal = journalOf(turn("а", "ответ а"), turn("б", "ответ б", selfNote = "строка о себе"))
        val cut = journal.messagesFor("в", currentSelfNote = "сейчас", without = setOf(0))
        assertNotEquals("system", cut.first().first)
        assertEquals("user" to "б", cut.first())
    }

    @Test
    fun `выкинуты все ходы — запрос как на пустой ленте`() {
        val journal = journalOf(turn("а", "ответ а", selfNote = "о себе"))
        assertEquals(
            listOf("assistant" to "сейчас", "user" to "б"),
            journal.messagesFor("б", currentSelfNote = "сейчас", without = setOf(0)),
        )
        assertEquals(ConversationJournal().messagesFor("б", currentSelfNote = "сейчас"), journal.messagesFor("б", currentSelfNote = "сейчас", without = setOf(0)))
    }

    // Копия записи своей речи — случай с телефона: на «Что снилось?» записи
    // «твои слова» и «я говорил» из одного прошлого разговора, и ответ — та
    // самая прошлая реплика агента слово в слово.

    private val ownLine = "Я говорил в прошлом разговоре, на днях: «Из бесед помню не всё — сон выбирает самое важное, и иногда снилось недёшево.»."
    private val userLine = "Твои слова в прошлом разговоре, с неделю назад: «Да, это из давнего разговора. Приснилось неважное, такое бывает. Что-нибудь ещë снилось?»."
    private val recall = userLine + "\n" + ownLine

    @Test
    fun `копия записи своей речи — вторая попытка без этой строки вспоминания`() {
        val answer = "Из бесед помню не всё — сон выбирает самое важное, и иногда снилось недёшево. В этот раз приснилось неважное, такое бывает."
        val retry = EchoIntercept.decide(answer, "Что снилось?", emptyList(), EchoIntercept.ownSpeech(recall))
        assertNotNull(retry)
        assertEquals(emptySet<Int>(), retry!!.without)
        assertEquals(setOf(ownLine), retry.withoutRecall)
        assertEquals(userLine, EchoIntercept.recallWithout(recall, retry.withoutRecall))
    }

    @Test
    fun `копия своей записи и названные сны — тоже перехват`() {
        val answer = "Из бесед помню не всё — сон выбирает самое важное, и иногда снилось недёшево. Этой ночью мне приснилось: запись, стихи и температура."
        assertNotNull(EchoIntercept.decide(answer, "Что снилось?", emptyList(), EchoIntercept.ownSpeech(recall)))
    }

    /** Проверка на молчание: ответ по строке о ночи рядом с теми же записями не перехватывается. */
    @Test
    fun `ответ своими словами рядом с записью своей речи — перехвата нет`() {
        val answer = "Мне приснилось: запись, стихи и температура."
        assertNull(EchoIntercept.decide(answer, "Что снилось?", emptyList(), EchoIntercept.ownSpeech(recall)))
    }

    /** Проверка на молчание: слова владельца из записи — не своя речь, их копия этим перехватом не ловится. */
    @Test
    fun `своя речь — только строки «Я говорил»`() {
        assertEquals(listOf(ownLine), EchoIntercept.ownSpeech(recall))
        assertEquals(emptyList<String>(), EchoIntercept.ownSpeech(null))
        assertNull(EchoIntercept.decide("Да, это из давнего разговора. Приснилось неважное, такое бывает.", "Что снилось?", emptyList(), EchoIntercept.ownSpeech(userLine)))
    }

    @Test
    fun `вспоминание без последней строки — null, без строк — прежнее`() {
        assertNull(EchoIntercept.recallWithout(ownLine, setOf(ownLine)))
        assertEquals(recall, EchoIntercept.recallWithout(recall, emptySet()))
        assertEquals("Из бесед помню не всё — сон выбирает самое важное, и иногда снилось недёшево.", EchoIntercept.quoteOf(ownLine))
    }
}

class EchoForecastTest {
    private val q = "Что случилось?"
    private val a = "Сначала проверю исходную программу в отдельной копии."
    private val b = "Садовник посадил на клумбе тюльпаны и розы."
    private fun turn(answer: String, discarded: String? = null, at: Long? = 100L) =
        ConversationJournal.Turn(q, answer, q, at = at, rejected = discarded)

    @Test fun compareOnlyEarlierKeptAndRejectedReplies() {
        val forecast = EchoForecast()
        val clean = listOf(turn(a), turn(b))
        val kept = listOf(turn(a), turn(a))
        val fixed = listOf(turn(a), turn(b, a))
        assertEquals(EchoForecast.Past.CLEAR, forecast.before(clean, q, 101))
        assertEquals(EchoForecast.Past.KEPT, forecast.before(kept, q, 101))
        assertEquals(EchoForecast.Past.REPLACED, forecast.before(fixed, q, 101))
        assertEquals(EchoForecast.Past.BOTH, forecast.before(fixed + turn(b), q, 101))
        assertEquals(EchoForecast.Past.CLEAR, forecast.before(kept.dropLast(1), q, 101))
        assertNull(forecast.before(kept, q, 4_000_000))
        assertNull(forecast.before(kept, "", 101))
        assertNull(forecast.before(listOf(turn(a, at = null), turn(a)), q, 101))
        assertNull(forecast.before(emptyList(), q, 101))
        assertEquals(EchoForecast.Past.CLEAR, forecast.before(kept + turn(a, at = 4_000_000), q, 4_000_001))
    }

    @Test fun previousThreeAreComparedWithTheirOwnPriorThree() {
        val forecast = EchoForecast()
        val trail = listOf(turn(a), turn("Да."), turn("Нет."), turn(a), turn("Да."), turn("Нет."))
        assertEquals(EchoForecast.Past.KEPT, forecast.before(trail, q, 101))
        assertEquals(EchoForecast.Past.CLEAR, forecast.before(trail + turn("Хорошо."), q, 102))
        val signal = forecast.before(trail, q, 103)
        forecast.after(signal, trail, q, a, b)
        forecast.after(null, trail, q, a, a)
        val report = forecast.summary()
        check("Повтор остался · ходов 1, повторов сначала 1, в итоге 0" in report)
        check(a !in report && b !in report && q !in report)
    }
}

class RequestedRepeatTest {
    private val q = "Повтори свой ответ дословно."
    private val text = "Сначала проверю исходную программу в отдельной копии."
    private val last = ConversationJournal.Turn("Что делать?", text, "Что делать?", at = 100L)

    @Test fun onlyTheWholeRequestedAnswerInTheSameConversation() {
        for (request in listOf(q, "Повтори, пожалуйста, свой последний ответ!", "Можешь повторить ответ?",
            "Повторите дословно.", "Please repeat your last answer.", "Could you repeat what you just said?")) {
            val target = EchoIntercept.screenTarget(last, request, 200L)
            assertEquals(text, target)
            assertNull(EchoIntercept.decide(text, request, listOf(last), requested = target))
            assertNotNull(EchoIntercept.decide("$text $text", request, listOf(last), requested = target))
            assertNotNull(EchoIntercept.decide(text, request, listOf(last)))
        }
        for (request in listOf("Не повторяй ответ.", "Ты сказал «Повтори ответ»", "Повтори команду",
            "Повтори свой ответ другими словами", "Повтори, какой фон я выбрал?", "Ещё раз",
            "Repeat the search", "Don't repeat your answer", "Repeat your last answer and send it.")) {
            assertNull(EchoIntercept.screenTarget(last, request, 200L))
            assertNotNull(EchoIntercept.decide(text, request, listOf(last), requested = text))
        }
        assertNull(EchoIntercept.screenTarget(last, q, 4_000_000L))
        assertNull(EchoIntercept.screenTarget(last.copy(at = null), q, 200L))
        assertNull(EchoIntercept.screenTarget(last.copy(question = ""), q, 200L))
        assertNull(EchoIntercept.screenTarget(last, q, 99L))
        assertNotNull(EchoIntercept.decide(text, q, listOf(last, last.copy(agentContent = "Нет.")), requested = text))
    }

    @Test fun oneRequestedCopyIsNotTrainingEvidenceForTheNextMistake() {
        val forecast = EchoForecast()
        val previous = listOf(last)
        val prediction = forecast.before(previous, q, 200L)
        assertEquals(EchoForecast.Past.REQUEST, prediction)
        forecast.after(prediction, previous, q, text, text)
        val history = previous + last.copy(question = q, userContent = q, at = 200L)
        assertEquals(EchoForecast.Past.CLEAR, forecast.before(history, "А дальше?", 300L))
        check("по просьбе" in EchoCheck.meter(EchoCheck.ofLast(history)))
        check("Просили повторить дословно · ходов 1, повторов сначала 1, в итоге 1" in forecast.summary())
        check(text !in forecast.summary())
        assertNotNull(EchoIntercept.decide(text, "А дальше?", history))
    }
}
