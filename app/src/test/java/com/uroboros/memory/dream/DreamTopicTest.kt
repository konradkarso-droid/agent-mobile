package com.uroboros.memory.dream

import com.uroboros.llm.LiveReadOrder
import com.uroboros.llm.MemoryModel
import com.uroboros.llm.ModelReply
import com.uroboros.safety.HomeEvents.Work
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DreamTopicTest {

    private class Model(override var loadFingerprint: String? = "A") : MemoryModel {
        var calls = 0
        var change = false
        var interrupt = false
        override suspend fun <T> withDeterministicSampling(block: suspend () -> T) = block()
        override suspend fun complete(messages: List<Pair<String, String>>, maxTokens: Int,
                                      liveRead: LiveReadOrder?, work: Work): ModelReply {
            assertEquals(DreamTopic.SYSTEM, messages.first().second)
            assertEquals(DreamTopic.ANSWER_TOKENS, maxTokens)
            assertEquals(Work.MEMORY, work)
            calls++
            if (interrupt) throw com.uroboros.memory.judge.JudgeGenerationException("нет ответа")
            if (change) loadFingerprint = "Б"
            return ModelReply.Completed("цвета радуги")
        }
    }

    @Test fun noTokensForEmptyVocabularyOrRepeatsWithinOnePass() = runBlocking {
        val model = Model()
        val texts = listOf("Цвета радуги", "Летняя погода")
        val rows = listOf(listOf("..."), texts, texts, listOf("..."), texts.reversed())
        val result = DreamTopicStep.select(rows, model) { null }
        assertEquals(2, model.calls)
        assertEquals(listOf("цвета радуги"), result.accepted)
        assertEquals(3, result.dropped.size)
        assertTrue(result.answered)
        assertNull(result.stoppedBy)
        DreamTopicStep.select(listOf(texts), model) { null }
        assertEquals(3, model.calls)
    }

    @Test fun noReuseAfterReloadWithoutFingerprintOrAfterStop() = runBlocking {
        val texts = listOf("Цвета радуги")
        for (model in listOf(Model(null), Model().apply { change = true })) {
            DreamTopicStep.select(listOf(texts, texts), model) { null }
            assertEquals(2, model.calls)
        }
        val broken = Model().apply { interrupt = true }
        val failed = DreamTopicStep.select(listOf(texts, texts), broken) { null }
        assertFalse(failed.answered)
        assertTrue(failed.stoppedBy.orEmpty().contains("нет ответа"))
        assertEquals(1, broken.calls)
        var allowed = 1
        val stopped = DreamTopicStep.select(listOf(listOf("?"), texts), Model()) {
            if (allowed-- > 0) null else "пауза"
        }
        assertEquals("пауза", stopped.stoppedBy)
        assertFalse(stopped.answered)
        val model = Model()
        val skipped = DreamTopicStep.select(List(DreamTopic.MAX_ATTEMPTS) { listOf("...") } + listOf(texts), model) { null }
        assertTrue(skipped.accepted.isEmpty())
        assertEquals(0, model.calls)
    }

    // --- Фраза ---

    @Test
    fun `фраза из тем собирается кодом`() {
        assertEquals("Этой ночью мне снилось: радуга.", DreamTopic.line(listOf("радуга")))
        assertEquals("Этой ночью мне снилось: радуга и чай.", DreamTopic.line(listOf("радуга", "чай")))
        assertEquals(
            "Этой ночью мне снилось: радуга, чай и рубанок.",
            DreamTopic.line(listOf("радуга", "чай", "рубанок")),
        )
    }

    @Test
    fun `тем нет — строки нет`() {
        assertNull(DreamTopic.line(emptyList()))
        assertNull(DreamTopic.line(DreamTopic.load("")))
        assertNull(DreamTopic.line(DreamTopic.load(null)))
    }

    @Test
    fun `хранение тем туда и обратно`() {
        assertEquals(listOf("радуга", "чай"), DreamTopic.load(DreamTopic.store(listOf("радуга", "чай"))))
    }

    // --- Разбор и проверка ответа модели ---

    @Test
    fun `ответ модели — первая строка без кавычек и точки`() {
        assertEquals(DreamTopic.Parsed.Topic("цвета радуги"), DreamTopic.parse("«цвета радуги».\nещё что-то"))
    }

    @Test
    fun `слишком длинная тема отброшена`() {
        assertTrue(DreamTopic.parse("сон про цвета большой радуги") is DreamTopic.Parsed.Refused)
    }

    @Test
    fun `тема из слов записей проходит, досочинённая — нет`() {
        val records = listOf("Цвета радуги: красный, оранжевый", "Колодка рубанка из берёзы")
        assertNull(DreamTopic.check("цвета радуги", records))
        assertTrue(DreamTopic.check("морской прибой", records)!!.contains("нет в записях сна"))
    }

    // --- Подача ---

    @Test
    fun `подаётся только на вопрос к агенту`() {
        val line = "Этой ночью мне снилось: радуга."
        assertNull(DreamTopic.refusal(line, toAgent = true, alreadyInRibbon = false, stored = "тема"))
        assertEquals("вопрос не к агенту", DreamTopic.refusal(line, toAgent = false, alreadyInRibbon = false, stored = "тема"))
    }

    @Test
    fun `не второй раз в той же ленте`() {
        val line = "Этой ночью мне снилось: радуга."
        assertEquals(
            "уже рассказан в этой ленте",
            DreamTopic.refusal(line, toAgent = true, alreadyInRibbon = true, stored = "тема"),
        )
    }

    @Test
    fun `без тем молчит с причиной`() {
        assertEquals("шага тем у последней ночи не было", DreamTopic.refusal(null, toAgent = true, alreadyInRibbon = false, stored = null))
        assertEquals("ночью ни одна тема и ни один вывод не приняты", DreamTopic.refusal(null, toAgent = true, alreadyInRibbon = false, stored = ""))
    }

    @Test
    fun `просьба без второго лица адреса агент не даёт — и сна не получает`() {
        val address = com.uroboros.memory.nav.Coordinates.questionAddress("Расскажи сон")
        val line = "Этой ночью мне снилось: радуга."
        val toAgent = address == com.uroboros.memory.nav.Coordinates.Address.AGENT
        assertEquals("вопрос не к агенту", DreamTopic.refusal(line, toAgent, alreadyInRibbon = false, stored = "тема"))
    }

    // --- Прибор ---

    @Test
    fun `счёт за сутки — только ходы с временем в пределах суток`() {
        val now = 10 * DreamTopic.DAY_MS
        assertEquals(2, DreamTopic.toldWithinDay(listOf(now - 1000, now - DreamTopic.DAY_MS + 1, now - DreamTopic.DAY_MS - 1, null), now))
    }

    @Test
    fun `строка прибора`() {
        assertEquals("Сон в зеркале: рассказан за сутки: 1 · в этом ходе подан", DreamTopic.meter(1, null))
        assertEquals(
            "Сон в зеркале: рассказан за сутки: 0 · в этом ходе молчу — вопрос не к агенту",
            DreamTopic.meter(0, "вопрос не к агенту"),
        )
    }

    @Test
    fun `строка прибора в чате называет чат`() {
        assertEquals(
            "Сон в зеркале (Иван): рассказан за сутки: 1 · в этом ходе подан",
            DreamTopic.meter(1, null, "Иван"),
        )
    }

    // --- Телеграм ---

    private val night = "Этой ночью мне снилось: переезд, клод и радуга."

    @Test
    fun `в личке владельца на вопрос к агенту — подаётся`() {
        assertNull(DreamTopic.chatRefusal(night, ownerDirect = true, toAgent = true, alreadyInChat = false, stored = "переезд"))
    }

    @Test
    fun `молчит — не личка владельца, даже на вопрос к агенту`() {
        // Темы ночи — из всей памяти: в группу и другому человеку они не идут.
        assertEquals(
            DreamTopic.NOT_OWNER_DIRECT,
            DreamTopic.chatRefusal(night, ownerDirect = false, toAgent = true, alreadyInChat = false, stored = "переезд"),
        )
    }

    @Test
    fun `молчит — в личке, но вопрос не к агенту или уже рассказано в этом чате`() {
        assertEquals("вопрос не к агенту", DreamTopic.chatRefusal(night, true, toAgent = false, alreadyInChat = false, stored = "переезд"))
        assertEquals("уже рассказан в этой ленте", DreamTopic.chatRefusal(night, true, toAgent = true, alreadyInChat = true, stored = "переезд"))
        assertEquals("шага тем у последней ночи не было", DreamTopic.chatRefusal(null, true, toAgent = true, alreadyInChat = false, stored = null))
    }

    @Test
    fun `сны спрашиваются с самой новой записи`() {
        val dreams = listOf("10,11", "100,101", "100,102", "104,187", "5,187")
        val ordered = DreamTopic.newestFirst(dreams, { it.split(",").map(String::toLong) }, { it })
        assertEquals(listOf("104,187", "5,187", "100,102", "100,101", "10,11"), ordered)
    }

    @Test
    fun `вывод ночи идёт за темами с подписью сна, а один — без тем`() {
        assertEquals(
            "Этой ночью мне снилось: радуга. Во сне мне подумалось, что всё связано с цветом.",
            DreamTopic.line(listOf("радуга"), "всё связано с цветом"),
        )
        assertEquals("Во сне мне подумалось, что всё связано с цветом.", DreamTopic.line(emptyList(), "всё связано с цветом"))
        assertNull(DreamTopic.line(emptyList(), null))
    }

    // ---- Несказанная ночь ----

    private val topics = listOf("рубанок", "температура и заряд")
    private val line = "Этой ночью мне снилось: рубанок и температура и заряд."

    @Test
    fun `несказанные ночи — с темами и позже последнего рассказа`() {
        assertEquals(3, DreamTopic.untoldNights(listOf(1, 5, 9, 12), lastToldAt = 4))
        assertEquals("не рассказывалась ни разу — все", 4, DreamTopic.untoldNights(listOf(1, 5, 9, 12), null))
        assertEquals(0, DreamTopic.untoldNights(listOf(1, 5), lastToldAt = 7))
    }

    @Test
    fun `в теме снов — общая основа с темами, привет не тема`() {
        assertTrue(DreamTopic.inTopic("Купил новый рубанок", topics))
        assertFalse(DreamTopic.inTopic("Привет! Ты как?", topics))
        assertFalse(DreamTopic.inTopic("", topics))
    }

    private fun refuse(
        untold: Int,
        reply: String = "Привет! Ты как?",
        lastNightUntold: Boolean = true,
        l: String? = line,
    ) = DreamTopic.unpromptedRefusal(l, topics, lastNightUntold, untold, reply)

    @Test
    fun `без вопроса — молчит, пока не набралось и не в теме`() {
        assertEquals(
            "не в теме снов — ночей без рассказа 3 из ${CuriosityAsk.TELL_PILED}",
            refuse(untold = 3),
        )
        assertNull("набралось", refuse(untold = CuriosityAsk.TELL_PILED))
        assertNull("в теме — и одна ночь годится", refuse(untold = 1, reply = "Купил новый рубанок"))
    }

    @Test
    fun `без вопроса — молчит о рассказанной ночи и без тем`() {
        assertEquals("последняя ночь уже рассказана", refuse(untold = 9, lastNightUntold = false))
        assertEquals("у последней ночи ни темы, ни вывода", refuse(untold = 9, l = null))
    }

    @Test
    fun `путь «пишу первым» — пустая реплика, в теме не бывает`() {
        assertEquals(
            "не в теме снов — ночей без рассказа 1 из ${CuriosityAsk.TELL_PILED}",
            refuse(untold = 1, reply = ""),
        )
    }
}
