package com.uroboros.memory.dream

import com.uroboros.llm.ConversationJournal
import com.uroboros.memory.RiskTrigger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Зеркало ([Mirror]): сборка запроса из ленты, разбор ответа модели в
 * варианты, сверка «сбылось» и окно сверки. Проверки на молчание стоят рядом
 * с проверками срабатывания: лишнее «сбылось» заставило бы принять шум за
 * догадку, а в этом и весь смысл мерки.
 *
 * Чего эти тесты НЕ проверяют: что модель на деле даст три варианта, что они
 * дойдут до базы и что сверка стоит в ходе в нужном месте. Это проводка
 * (MirrorStep, MirrorChecker, MainActivity), её проверяет владелец на телефоне.
 */
class MirrorTest {

    private fun turn(question: String, agent: String, user: String = "ЗАПИСЬ-ПАМЯТИ $question") =
        ConversationJournal.Turn(userContent = user, agentContent = agent, question = question)

    private fun ready(history: List<ConversationJournal.Turn>) =
        Mirror.request(history) as Mirror.Request.Ready

    // ---- Сборка запроса ----

    @Test
    fun `подставленные записи памяти в запрос не попадают`() {
        val history = listOf(
            turn("Как дела?", "Хорошо.", user = "Скрытая запись про колодки\nКак дела?"),
        )
        val request = ready(history)
        assertFalse(request.text.contains("Скрытая"))
        assertFalse(request.text.contains("колодки"))
        assertTrue(request.text.contains("Как дела?"))
        assertTrue(request.text.contains("Хорошо."))
        assertFalse("колодк" in request.excludedStems.joinToString())
    }

    @Test
    fun `берутся последние три хода`() {
        val history = (1..5).map { turn("вопрос$it", "ответ$it") }
        val request = ready(history)
        assertFalse(request.text.contains("вопрос2"))
        assertFalse(request.text.contains("ответ2"))
        assertTrue(request.text.contains("вопрос3"))
        assertTrue(request.text.contains("ответ5"))
        assertEquals(3, request.fromTurn)
        assertEquals(5, request.toTurn)
    }

    @Test
    fun `короткая лента — все ходы с первого`() {
        val request = ready(listOf(turn("один", "два")))
        assertEquals(1, request.fromTurn)
        assertEquals(1, request.toTurn)
    }

    @Test
    fun `ход без реплики владельца — только ответ агента`() {
        val request = ready(listOf(turn("", "Я написал первым.")))
        assertEquals("Агент: Я написал первым.", request.text)
    }

    @Test
    fun `длинный разговор обрезается с конца`() {
        val long = "а".repeat(Mirror.MAX_CHARS * 2)
        val request = ready(listOf(turn("начало разговора", long + " КОНЕЦ")))
        assertEquals(Mirror.MAX_CHARS, request.text.length)
        assertTrue(request.text.endsWith("КОНЕЦ"))
        assertFalse(request.text.contains("начало"))
    }

    @Test
    fun `пустая лента — молчание с причиной`() {
        val request = Mirror.request(emptyList())
        assertEquals(Mirror.Request.Silent("лента пуста, в архиве разговоров нет"), request)
    }

    @Test
    fun `разговор из архива — так и сказано в отчёте ночи`() {
        val request = Mirror.request(listOf(turn("один", "два")), archiveIndex = 88) as Mirror.Request.Ready
        assertEquals(88, request.archiveIndex)
        assertEquals(
            "Зеркало: смотрело на архив, разговор 88, ходы 1–1, вариантов 3",
            Mirror.lookedOutcome(1, 1, 3, archiveIndex = request.archiveIndex),
        )
        assertEquals("Зеркало: смотрело на ходы 1–1, вариантов 3", Mirror.lookedOutcome(1, 1, 3))
    }

    // ---- Только догадки о реплике владельца ----

    @Test
    fun `пометка собеседника снимается, вариант агента отбрасывается`() {
        val owned = Mirror.ownerVariants(
            listOf("Собеседник: Расскажи про рубанки", "Агент: Да, всё в порядке.", "Что с погодой?")
        )
        assertEquals(listOf("Расскажи про рубанки", "Что с погодой?"), owned.variants)
        assertEquals(1, owned.droppedAgent)
        assertEquals(0, owned.droppedSocial)
    }

    @Test
    fun `вариант из одного обычая отбрасывается, с делом — остаётся`() {
        val owned = Mirror.ownerVariants(listOf("Собеседник: Доброе утро!", "Доброе утро! Проснулся?", "Спасибо."))
        assertEquals(listOf("Доброе утро! Проснулся?"), owned.variants)
        assertEquals(2, owned.droppedSocial)
    }

    @Test
    fun `голос агента без пометки не отбрасывается — этого правило не умеет`() {
        val owned = Mirror.ownerVariants(listOf("Сплетить оказалось моей ошибкой, извини."))
        assertEquals(1, owned.variants.size)
    }

    @Test
    fun `отброшенное видно в отчёте ночи`() {
        val owned = Mirror.Owned(listOf("Что с погодой?"), droppedAgent = 2, droppedSocial = 1)
        assertEquals(
            "Зеркало: смотрело на ходы 1–2, вариантов 1 · отброшено: ответ агента 2, обычай 1",
            Mirror.lookedOutcome(1, 2, 1, owned = owned),
        )
        assertEquals(
            "Зеркало: смотрело на ходы 1–2, вариантов 0 · отброшено: ответ агента 3",
            Mirror.lookedOutcome(1, 2, 0, owned = Mirror.Owned(emptyList(), 3, 0)),
        )
    }

    // ---- Разбор ответа ----

    @Test
    fun `нумерация, маркеры и кавычки снимаются`() {
        val answer = "1. «Расскажи про рубанки»\n2) А что с погодой?\n• \"Когда поедем на дачу?\""
        assertEquals(
            listOf("Расскажи про рубанки", "А что с погодой?", "Когда поедем на дачу?"),
            Mirror.parse(answer),
        )
        assertEquals(
            listOf("Расскажи про рубанки", "А что с погодой?", "Когда поедем на дачу?"),
            Mirror.parse("- Расскажи про рубанки\n* А что с погодой?\n— Когда поедем на дачу?"),
        )
    }

    @Test
    fun `пустые строки пропускаются`() {
        assertEquals(listOf("Первый вариант", "Второй вариант"), Mirror.parse("\n\nПервый вариант\n   \nВторой вариант\n"))
    }

    @Test
    fun `дубли по основам убираются`() {
        val answer = "Расскажи про рубанки\nРасскажи про рубанки!\nЧто с погодой?"
        assertEquals(listOf("Расскажи про рубанки", "Что с погодой?"), Mirror.parse(answer))
    }

    @Test
    fun `больше трёх — остаются первые три`() {
        val answer = "Про рубанки\nПро погоду\nПро дачу\nПро машину"
        assertEquals(listOf("Про рубанки", "Про погоду", "Про дачу"), Mirror.parse(answer))
    }

    @Test
    fun `пустой ответ — ноль вариантов`() {
        assertTrue(Mirror.parse("").isEmpty())
        assertTrue(Mirror.parse("  \n 1. \n - ").isEmpty())
    }

    // ---- Сверка ----

    @Test
    fun `две общие основы — сбылось`() {
        val checked = Mirror.check("Расскажи про рубанки и стамески", emptySet(), 0, "Хочу про рубанки и стамески")
        assertNotNull(checked)
        assertEquals(1, checked!!.repliesSeen)
        assertEquals(RiskTrigger.significantStems("рубанки стамески"), checked.fulfilledWords)
    }

    @Test
    fun `обычай не сбывается — приветствие в обеих репликах не в счёт`() {
        val checked = Mirror.check(
            "Доброе утро! Проснулся?", emptySet(), 0, "Доброго утра. Как спалось, чего нового у тебя?",
        )
        assertEquals(Mirror.Checked(1, null), checked)
    }

    @Test
    fun `обычай рядом с делом не мешает сбыться делу`() {
        val checked = Mirror.check("Привет! Расскажи про рубанки и стамески", emptySet(), 0, "Привет, хочу про рубанки и стамески")
        assertEquals(RiskTrigger.significantStems("рубанки стамески"), checked!!.fulfilledWords)
    }

    @Test
    fun `одна общая основа — не сбылось`() {
        val checked = Mirror.check("Расскажи про рубанки и стамески", emptySet(), 0, "Хочу про рубанки")
        assertEquals(Mirror.Checked(1, null), checked)
    }

    @Test
    fun `основа из разговора, на который смотрело зеркало, не засчитывается`() {
        val excluded = RiskTrigger.significantStems("Мы говорили про рубанки")
        val checked = Mirror.check("Расскажи про рубанки и стамески", excluded, 0, "Хочу про рубанки и стамески")
        assertEquals(Mirror.Checked(1, null), checked)
    }

    @Test
    fun `окно — четвёртая реплика не сверяется`() {
        val variant = "Расскажи про рубанки и стамески"
        var seen = 0
        repeat(Mirror.CHECK_WINDOW) {
            val checked = Mirror.check(variant, emptySet(), seen, "Сегодня была хорошая погода")!!
            seen = checked.repliesSeen
        }
        assertEquals(Mirror.CHECK_WINDOW, seen)
        assertNull(Mirror.check(variant, emptySet(), seen, "Хочу про рубанки и стамески"))
    }

    @Test
    fun `основы переживают строку базы`() {
        val stems = setOf("рубан", "стамеск")
        assertEquals(stems, Mirror.splitStems(Mirror.joinStems(stems)))
        assertTrue(Mirror.splitStems(null).isEmpty())
        assertTrue(Mirror.splitStems("").isEmpty())
    }
}

class MirrorLevelsTest {
    private val dictionary get() = com.uroboros.memory.nav.TestVerbs.lemmas
    private fun guess(text: String, night: Long = 1L, prior: String = "") = MirrorVariant(
        nightAt = night, kind = "NEXT", text = text, fromTurn = 1, toTurn = 3,
        excludedStems = Mirror.joinStems(RiskTrigger.significantStems(prior)),
    )
    private fun measure(text: String, reply: String, prior: String = "") =
        requireNotNull(MirrorLevels.measure(listOf(guess(text, prior = prior)), reply, 10, dictionary, null))

    @Test fun longIncomingReplySkipsOnlyTheAdditionalLevelMeasurement() {
        val prediction = "Расскажи про рубанки и стамески"
        for (size in 1499..1501) {
            val reply = "Хочу про рубанки и стамески. ".padEnd(size, 'а')
            assertNotNull(Mirror.check(prediction, emptySet(), 0, reply)?.fulfilledWords)
            val observation = MirrorLevels.measure(listOf(guess(prediction)), reply, 10, dictionary, null)
            assertEquals(size <= 1500, observation != null)
        }
    }

    @Test fun topicTypeAndSurfaceAreDistinct() {
        val topicOnly = measure("Где рубанок?", "Мастер работает рубанком.")
        assertEquals("1000-", topicOnly)
        assertEquals("0100-", measure("Где рубанок?", "Где корзина?"))
        assertEquals("1111-", measure("Где деревянный рубанок?", "Где деревянный рубанок?"))
        assertEquals('-', measure("Где рубанок?", "Где рубанок? Мастер ушёл.")[1])
    }

    @Test fun relatedNounsUseExistingVectorsWithoutAWordHit() {
        val semantic = com.uroboros.memory.nav.SemanticFeatures(
            com.uroboros.memory.nav.TestVerbs.vectors, dictionary)
        val rows = listOf(guess("Где клинок?"))
        assertEquals("1100-", MirrorLevels.measure(rows, "Где шпага?", 10, dictionary, semantic))
        assertEquals("0100-", MirrorLevels.measure(rows, "Где шпага?", 10, dictionary, null))
        assertEquals('-', measure("Спасибо!", "Спасибо!")[2])
    }

    @Test fun repeatedContextIsNotANewWord() {
        assertEquals("11-01", measure("Где рубанок?", "Где рубанок?", "Рубанок"))
        assertEquals('-', measure("Где рубанок?", "Спасибо.")[0])
    }

    @Test fun onlyMostRecentUntouchedGroupMayVote() {
        val early = guess("Где рубанок?")
        val recent = guess("Где корзина?", 2)
        val reply = early.text
        fun sample(vararg rows: MirrorVariant) = MirrorLevels.measure(rows.toList(), reply, 3, dictionary, null)
        assertEquals(sample(recent), sample(early, recent, recent))
        assertEquals("0100-", sample(early, recent))
        assertNull(sample(early, recent.copy(repliesSeen = 1)))
        assertNull(sample(recent.copy(fulfilledAt = 3)))
        assertNull(sample(recent.copy(nightAt = 5)))
        assertNull(sample())
        assertNull(MirrorLevels.measure(listOf(early), "…", 3, dictionary, null))
    }

    @Test fun boundedCountersDoNotStoreTheReplyOrCountUnknownAsFailure() {
        val sample = measure("Где рубанок?", "Спасибо.")
        val state = MirrorLevels.add("broken", sample)
        assertEquals(sample, state)
        assertTrue(MirrorLevels.report(state).contains("Близкая тема — нет данных"))
        assertTrue(MirrorLevels.report(state).contains("Тип реплики — 0 из 1"))
        var history = state
        repeat(MirrorLevels.LIMIT) { history = MirrorLevels.add(history, "11110") }
        assertEquals("11110".repeat(MirrorLevels.LIMIT), history)
        assertTrue(MirrorLevels.report(history).contains("128 из 128"))
    }
}
