package com.uroboros.llm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Замки на два механизма [ConversationJournal]: пометку «прошлый ответ без
 * опоры» и отрезание последнего хода. Общее у них то, ради чего тесты и
 * написаны, — обе ошибки молчаливы.
 *
 * ПОМЕТКА. Отвечает на вопрос, была ли под прошлым ответом хоть одна
 * запись памяти, и в ленту она уходит навсегда. Ошибка молчалива в обе
 * стороны: пропущенная пометка оставляет выдумку выглядеть
 * подтверждённой, а лишняя — вешает подозрение на честный ответ. Ни то,
 * ни другое на экране не видно.
 *
 * Главная проверка — [пометки нет после хода с записями]. Механизм,
 * который лепит пометку в каждый запрос, во всех остальных случаях
 * выглядел бы правильным.
 *
 * Условие пометки — ПУСТОЙ список записей прошлого хода, а не отсутствие
 * новых: запись, засчитанная на первом ходе, на шестом подана снова и
 * опорой быть не перестаёт.
 *
 * ОТРЕЗАНИЕ. Убирает последний ход и снимает отметки записей, легших на
 * нём впервые. Главная проверка здесь —
 * [отметка записи с прошлых ходов после отрезания остаётся]: механизм,
 * снимающий отметки со всех записей подряд, во всех остальных проверках
 * выглядел бы правильным, а стоил бы повторного засчитывания старых
 * записей — подогрева и приборов — на каждом ходе.
 */
class ConversationJournalTest {
    @Test fun pageDoesNotClearBeforeVerifiedArchive() = kotlinx.coroutines.runBlocking {
        val j = ConversationJournal()
        j.appendTurn("Без сети.", "Понял.", "Без сети.", listOf("запись"))
        j.notePromptTokens(8000)
        val before = j.history()
        val carry = ConversationJournal.Carry(1L, listOf("Без сети."), 0)
        var calls = 0
        assertFalse(j.turnPage(emptyList(), carry) { error("пустая") })
        assertFalse(j.turnPage(listOf(before.single().copy(at = 2L)), carry) { error("чужая") })
        assertFalse(j.turnPage(before, carry) { calls++; false })
        assertEquals(1, calls)
        assertEquals(before, j.history())
        assertEquals(8000, j.lastPromptTokens)
        assertNull(j.carry)
        val web = j.beginWebTurn("вопрос", "ищу")!!
        assertFalse(j.turnPage(before, carry) { error("поиск ещё идёт") })
        j.dropLastWeb(web)
    }

    @Test fun pageKeepsScreenOnlyResultsAndNeverArchivesTwice() = kotlinx.coroutines.runBlocking {
        val j = ConversationJournal()
        j.appendTurn("Без сети.", "Понял.", "Без сети.", listOf("запись"))
        j.notePromptTokens(8000)
        j.showTask("abc", "Сделай", "Начал")
        j.showDocumentReply("Текст", "Готово", "text.txt")
        val before = j.history()
        var clears = 0
        j.onCleared = { clears++ }
        val carry = ConversationJournal.Carry(1L, listOf("Без сети."), 0)
        assertTrue(j.turnPage(before, carry) {
            assertEquals(before, it)
            assertEquals(before, j.history())
            j.showTask("abc", "Сделай", "Проверяю", updateOnly = true)
            true
        })
        assertEquals(0, clears)
        assertTrue(j.isEmpty)
        assertEquals(0, j.lastPromptTokens)
        assertEquals(carry, j.carry)
        assertEquals(listOf("запись"), j.unseenRecords(listOf("запись")))
        assertEquals(listOf(0, 0), j.screenTurns.value.map { it.afterTurn })
        assertEquals("Проверяю", (j.screenTurns.value.first() as ConversationJournal.Web).answer)
        j.showTask("abc", "Сделай", "Готово", updateOnly = true, finished = true)
        assertEquals("Готово", (j.screenTurns.value.first() as ConversationJournal.Web).answer)
        assertFalse(j.turnPage(before, carry) { error("повтор") })
        val indices = mutableListOf<Int>()
        j.onTurnAppended = { index, _ -> indices.add(index) }
        j.appendTurn("Дальше", "Да", "Дальше", emptyList())
        assertEquals(listOf(0), indices)
        j.clear()
        assertNull(j.carry)
        assertTrue(j.screenTurns.value.isEmpty())
        assertEquals(1, clears)
    }


    private val note = ConversationJournal.ANSWER_WITHOUT_SUPPORT

    @Test
    fun `на первом ходе пометки нет`() {
        val journal = ConversationJournal()

        val content = journal.composeUserContent("Сколько звёзд на небе?")

        assertEquals("Сколько звёзд на небе?", content)
    }

    @Test
    fun `строка прочности — меткой системы, за предложением спросить, перед сверкой и вопросом`() {
        val journal = ConversationJournal()
        val content = journal.composeUserContent(
            "Ты сам говорил, что тебя зовут Гоша.",
            disputeNotice = "СВЕРКА",
            curiosityAsk = "спроси о сне",
            prochnost = "Прочность: в моей ленте и записях этого нет — вспомнить нечего.",
        )
        assertEquals(
            listOf(
                ConversationJournal.toAgent("спроси о сне"),
                ConversationJournal.toAgent("Прочность: в моей ленте и записях этого нет — вспомнить нечего."),
                "СВЕРКА",
                "Ты сам говорил, что тебя зовут Гоша.",
            ),
            content.split("\n\n"),
        )
    }

    @Test
    fun `переспрос на просьбу вспомнить — меткой системы, за прочностью, перед сверкой и вопросом`() {
        val content = ConversationJournal().composeUserContent(
            "Помнишь что-нибудь?",
            disputeNotice = "СВЕРКА",
            prochnost = "ПРОЧНОСТЬ",
            recallAsk = "переспроси",
        )
        assertEquals(
            listOf(
                ConversationJournal.toAgent("ПРОЧНОСТЬ"),
                ConversationJournal.toAgent("переспроси"),
                "СВЕРКА",
                "Помнишь что-нибудь?",
            ),
            content.split("\n\n"),
        )
        assertEquals("без переспроса реплика прежняя", "Вопрос?", ConversationJournal().composeUserContent("Вопрос?", recallAsk = null))
    }

    @Test
    fun `заявки прошлого ответа без опоры — меткой системы, первыми, до строки между каналами`() {
        val content = ConversationJournal().composeUserContent(
            "Что ещё снилось?",
            crossChannel = "МЕЖДУ КАНАЛАМИ",
            prochnost = "ПРОЧНОСТЬ",
            selfClaims = "В прошлом ответе я рассказал сон, которого нет в моих снах: нет «лыжа».",
        )
        assertEquals(
            listOf(
                ConversationJournal.toAgent("В прошлом ответе я рассказал сон, которого нет в моих снах: нет «лыжа»."),
                ConversationJournal.toAgent("МЕЖДУ КАНАЛАМИ"),
                ConversationJournal.toAgent("ПРОЧНОСТЬ"),
                "Что ещё снилось?",
            ),
            content.split("\n\n"),
        )
        assertEquals("без заявок реплика прежняя", "Вопрос?", ConversationJournal().composeUserContent("Вопрос?", selfClaims = null))
        assertEquals("Вопрос?", ConversationJournal().composeUserContent("Вопрос?", selfClaims = " "))
    }

    @Test
    fun `вложение — материалом перед вопросом, без вложения реплика прежняя`() {
        val content = ConversationJournal().composeUserContent(
            "Что в файле?",
            document = "[Вложение: текст документа]",
        )
        assertEquals("[Вложение: текст документа]\n\nЧто в файле?", content)
        assertEquals("Вопрос?", ConversationJournal().composeUserContent("Вопрос?", document = null))
        assertEquals("Вопрос?", ConversationJournal().composeUserContent("Вопрос?", document = " "))
    }

    @Test
    fun `без строки прочности реплика прежняя`() {
        assertEquals("Вопрос?", ConversationJournal().composeUserContent("Вопрос?", prochnost = null))
        assertEquals("Вопрос?", ConversationJournal().composeUserContent("Вопрос?", prochnost = "  "))
    }

    @Test
    fun `пометка появляется после хода без записей`() {
        val journal = ConversationJournal()
        journal.appendTurn(
            userContent = "Сколько звёзд на небе?",
            agentContent = "Около ста миллиардов.",
            question = "Сколько звёзд на небе?",
            records = emptyList(),
        )

        val content = journal.composeUserContent("Где обедал воробей?")

        assertEquals(note + "\n\n" + "Где обедал воробей?", content)
    }

    @Test
    fun `пометки нет после хода с записями`() {
        val journal = ConversationJournal()
        journal.appendTurn(
            userContent = "Пользователь сказал: «Правило есть.»\n\nКакое правило?",
            agentContent = "Вот такое.",
            question = "Какое правило?",
            records = listOf("Пользователь сказал: «Правило есть.»"),
        )

        val content = journal.composeUserContent("Где обедал воробей?")

        assertEquals("Где обедал воробей?", content)
    }

    @Test
    fun `записи в реплику не идут, пометка в ней на месте`() {
        val journal = ConversationJournal()
        journal.appendTurn(
            userContent = "Сколько звёзд на небе?",
            agentContent = "Около ста миллиардов.",
            question = "Сколько звёзд на небе?",
            records = emptyList(),
        )

        val content = journal.composeUserContent("Какое правило?")

        assertEquals(note + "\n\n" + "Какое правило?", content)
        assertFalse(content.contains("Правило есть"))
    }

    @Test
    fun `пометка ставится один раз, а не по разу на каждый прошлый ход`() {
        val journal = ConversationJournal()
        repeat(3) { i ->
            journal.appendTurn(
                userContent = "вопрос $i",
                agentContent = "ответ $i",
                question = "вопрос $i",
                records = emptyList(),
            )
        }

        val content = journal.composeUserContent("четвёртый вопрос")

        assertEquals(1, content.split(note).size - 1)
    }

    @Test
    fun `после опорного хода пометка снимается, хотя раньше в ленте она была`() {
        val journal = ConversationJournal()
        journal.appendTurn(
            userContent = "без опоры",
            agentContent = "выдумка",
            question = "без опоры",
            records = emptyList(),
        )
        journal.appendTurn(
            userContent = "с опорой",
            agentContent = "ответ по записи",
            question = "с опорой",
            records = listOf("Пользователь сказал: «Правило есть.»"),
        )

        val content = journal.composeUserContent("третий вопрос")

        assertFalse(content.contains(note))
    }

    /**
     * Пометка — утверждение о положении дел, а не указание модели. Разница
     * не стилистическая: указание модель взвешивает против цели ответить, и
     * такому в проверках места нет. Тест держит границу, чтобы формулировку
     * не переписали в повелительное наклонение при правке текста.
     */
    @Test
    fun `текст пометки не содержит указаний`() {
        val forbidden = listOf("не полагайся", "не доверяй", "учти", "помни", "обязан")

        for (word in forbidden) {
            assertFalse(
                "Пометка стала указанием: «$word»",
                note.lowercase().contains(word),
            )
        }
        assertTrue(note.endsWith("."))
    }

    // --- Отрезание последнего хода ---

    /** Проверка на молчание: пустой ленте отрезать нечего. */
    @Test
    fun `на пустой ленте отрезать нечего`() {
        val journal = ConversationJournal()

        assertEquals(null, journal.dropLastTurn())
        assertEquals(0, journal.turnCount)
    }

    @Test
    fun `отрезание убирает ровно один ход, предыдущий цел`() {
        val journal = ConversationJournal()
        journal.appendTurn("первый", "ответ 1", "первый", emptyList())
        journal.appendTurn("второй", "ответ 2", "второй", emptyList())

        val dropped = journal.dropLastTurn()

        assertEquals("ответ 2", dropped?.agentContent)
        assertEquals(1, journal.turnCount)
        assertEquals("ответ 1", journal.history().last().agentContent)
    }

    /**
     * Запись, чей единственный след стёрт, обязана снова считаться
     * неуложенной. Иначе [ConversationJournal.unseenRecords] отбрасывала бы
     * её и дальше, и в ленту она не попала бы больше никогда — при том, что
     * в базе она есть и отбор её находит.
     */
    @Test
    fun `запись, легшая на отрезанном ходе, снова считается новой`() {
        val journal = ConversationJournal()
        val record = "Пользователь сказал: «Правило есть.»"
        journal.appendTurn("вопрос", "ответ", "вопрос", listOf(record))

        assertEquals(emptyList<String>(), journal.unseenRecords(listOf(record)))

        journal.dropLastTurn()

        assertEquals(listOf(record), journal.unseenRecords(listOf(record)))
    }

    /**
     * Главная проверка отрезания. Механизм, снимающий отметки со всех
     * записей подряд, прошёл бы все остальные тесты этого раздела — и
     * укладывал бы старые записи в ленту повторно, по 200 токенов за раз.
     */
    @Test
    fun `отметка записи с прошлых ходов после отрезания остаётся`() {
        val journal = ConversationJournal()
        val old = "Пользователь сказал: «Старая запись.»"
        val fresh = "Пользователь сказал: «Свежая запись.»"
        journal.appendTurn("первый", "ответ 1", "первый", listOf(old))
        journal.appendTurn("второй", "ответ 2", "второй", listOf(fresh))

        journal.dropLastTurn()

        assertEquals(listOf(fresh), journal.unseenRecords(listOf(old, fresh)))
    }

    /**
     * Счётчик описывает запрос, в который отрезанный ход входил, поэтому
     * после отрезания он завышает. Пересчитать его нечем: настоящее число
     * приходит от движка. Ноль означает «не измерено».
     */
    @Test
    fun `после отрезания размер запроса считается неизмеренным`() {
        val journal = ConversationJournal()
        journal.appendTurn("вопрос", "ответ", "вопрос", emptyList())
        journal.notePromptTokens(500)

        journal.dropLastTurn()

        assertEquals(0, journal.lastPromptTokens)
    }

    /**
     * Пометка считается по ленте, а не по прошлому состоянию: отрезали
     * опорный ход — последним снова стал безопорный, и пометка обязана
     * вернуться.
     */
    @Test
    fun `после отрезания опорного хода пометка возвращается`() {
        val journal = ConversationJournal()
        journal.appendTurn("без опоры", "выдумка", "без опоры", emptyList())
        journal.appendTurn(
            "с опорой",
            "ответ по записи",
            "с опорой",
            listOf("Пользователь сказал: «Правило есть.»"),
        )

        journal.dropLastTurn()
        val content = journal.composeUserContent("следующий вопрос")

        assertEquals(note + "\n\n" + "следующий вопрос", content)
    }

    @Test
    fun `предложение спросить стоит под меткой, вопрос — последним`() {
        val journal = ConversationJournal()

        val content = journal.composeUserContent(
            "Какое правило?",
            curiosityAsk = "Меня занимает, как связано.",
        )

        assertEquals(
            "[Мне от системы: Меня занимает, как связано.]" + "\n\n" + "Какое правило?",
            content,
        )
        assertEquals(
            "без предложения блока нет",
            "Какое правило?",
            journal.composeUserContent("Какое правило?", curiosityAsk = null),
        )
    }

    /**
     * Ход, начатый агентом («пишет первым»): вопрос пустой, реплика — служебная
     * строка. Лента обязана принять такой ход и при закрытии, и при подъёме с
     * диска, и отдать модели его реплику как есть. Хранилище на диске (Room)
     * обычным тестом не достать — здесь закреплена память.
     */
    @Test
    fun `ход с пустым вопросом ложится в ленту и поднимается`() {
        val journal = ConversationJournal()
        var appended: ConversationJournal.Turn? = null
        journal.onTurnAppended = { _, turn -> appended = turn }

        journal.appendTurn("Пользователь молчит больше часа.", "Как тебе тот сон?", question = "", records = emptyList())

        assertEquals("", appended?.question)
        assertEquals("Пользователь молчит больше часа.", journal.messagesFor("Сон был странный.")[0].second)

        val raised = ConversationJournal()
        assertTrue(raised.restore(journal.history()))
        assertEquals("", raised.history().single().question)
        assertEquals("Как тебе тот сон?", raised.messagesFor("x")[1].second)
    }

    // СТРОКА О СЕБЕ — системным сообщением перед репликой своего хода и
    // никогда первым (см. ConversationJournal.messagesFor). Главная проверка —
    // Первый ход ленты: системное сообщение первым оставило бы модель без
    // стены, и ответы при этом не падают, а молча теряют всё, что в стене.
    // Поэтому на своём ходе строка — голосом агента (ему первым можно), а на
    // следующих строки первого хода в запросе нет вовсе.

    @Test
    fun `на пустой ленте строка о себе уходит голосом агента, ложится в ход и дальше в запросе не стоит`() {
        val journal = ConversationJournal()
        val note = "Я очнулся в 15:42."

        val messages = journal.messagesFor("Привет", note)
        assertEquals(
            listOf(ConversationJournal.ROLE_ASSISTANT to note, ConversationJournal.ROLE_USER to "Привет"),
            messages,
        )

        journal.appendTurn("Привет", "Привет!", "Привет", emptyList(), selfNote = note)
        assertEquals(note, journal.history().single().selfNote)
        val next = journal.messagesFor("дальше")
        assertEquals(
            listOf(
                ConversationJournal.ROLE_USER to "Привет",
                ConversationJournal.ROLE_ASSISTANT to "Привет!",
                ConversationJournal.ROLE_USER to "дальше",
            ),
            next,
        )
    }

    // [stableMessageCount]: граница снимка ленты (gguf_lib.cpp, «СНИМОК ЛЕНТЫ»).

    @Test
    fun `прошлые ходы — начало запроса, которое следующий ход повторяет целиком`() {
        val journal = ConversationJournal()
        journal.appendTurn("Привет", "Привет!", "Привет", emptyList())
        val note = "Я очнулся в 15:42."
        val recall = "Твои слова в прошлом разговоре: «рубанок»."

        val now = journal.messagesFor("Как дела?", note, currentRecall = recall)
        val stable = journal.stableMessageCount()
        assertEquals(2, stable)

        journal.appendTurn("Как дела?", "Хорошо.", "Как дела?", emptyList(), selfNote = note, recall = recall)
        val next = journal.messagesFor("А ещё?")
        assertEquals(now.take(stable), next.take(stable))
        // Дальше границы — нет: вспоминание прошлого хода из ленты ушло.
        assertFalse(next.drop(stable).any { it.second == recall })
    }

    @Test
    fun `прошлых ходов нет — граница ноль, с выкинутым ходом — короче`() {
        val journal = ConversationJournal()
        assertEquals(0, journal.stableMessageCount())
        journal.appendTurn("Привет", "Привет!", "Привет", emptyList())
        journal.appendTurn("Как дела?", "Хорошо.", "Как дела?", emptyList())
        assertEquals(4, journal.stableMessageCount())
        assertEquals(2, journal.stableMessageCount(without = setOf(0)))
        assertEquals(journal.messagesFor("x", without = setOf(0)).size - 1, journal.stableMessageCount(without = setOf(0)))
    }

    @Test
    fun `строка о себе на своём ходе — голосом агента, на следующих — системной перед репликой своего хода`() {
        val journal = ConversationJournal()
        journal.appendTurn("Привет", "Привет!", "Привет", emptyList())

        val note = "Перед этим у меня был перерыв в жизни: я очнулся в 15:42."
        val sent = journal.messagesFor("Как дела?", note)
        assertEquals(
            listOf(
                ConversationJournal.ROLE_USER to "Привет",
                ConversationJournal.ROLE_ASSISTANT to "Привет!",
                ConversationJournal.ROLE_ASSISTANT to note,
                ConversationJournal.ROLE_USER to "Как дела?",
            ),
            sent,
        )
        assertFalse(sent.any { it.first == ConversationJournal.ROLE_SYSTEM })

        journal.appendTurn("Как дела?", "Хорошо.", "Как дела?", emptyList(), selfNote = note)
        assertEquals(note, journal.history().last().selfNote)
        // Прошлые ходы до хода со строкой — те же; сам ход теперь со строкой
        // системной, и строка в запросе одна.
        val next = journal.messagesFor("А ещё?")
        assertEquals(sent.take(2), next.take(2))
        assertEquals(
            listOf(
                ConversationJournal.ROLE_SYSTEM to note,
                ConversationJournal.ROLE_USER to "Как дела?",
                ConversationJournal.ROLE_ASSISTANT to "Хорошо.",
                ConversationJournal.ROLE_USER to "А ещё?",
            ),
            next.drop(2),
        )
        assertEquals(1, next.count { it.second == note })
    }

    @Test
    fun `на пустой ленте строки о себе и о ночи — одним сообщением агента первыми`() {
        val sent = ConversationJournal().messagesFor("Как дела?", "Я очнулся в 15:42.", "Этой ночью мне снилось: радуга.")
        assertEquals(
            listOf(
                ConversationJournal.ROLE_ASSISTANT to "Я очнулся в 15:42.\nЭтой ночью мне снилось: радуга.",
                ConversationJournal.ROLE_USER to "Как дела?",
            ),
            sent,
        )
    }

    /** Проверка на молчание: без строк на пустой ленте первой стоит реплика. */
    @Test
    fun `на пустой ленте без строк — одна реплика`() {
        assertEquals(listOf(ConversationJournal.ROLE_USER to "Как дела?"), ConversationJournal().messagesFor("Как дела?"))
    }

    @Test
    fun `сохранённая у первого хода строка о себе первой не встаёт`() {
        val raised = ConversationJournal()
        assertTrue(
            raised.restore(
                listOf(ConversationJournal.Turn("Привет", "Привет!", "Привет", selfNote = "Я очнулся в 05:01.")),
            ),
        )
        val messages = raised.messagesFor("дальше")
        assertEquals(ConversationJournal.ROLE_USER, messages.first().first)
        assertFalse(messages.any { it.first == ConversationJournal.ROLE_SYSTEM })
    }

    @Test
    fun `в системную роль не попадает ни реплика, ни записи`() {
        val journal = ConversationJournal()
        journal.appendTurn("Твои слова вчера: «Отдыхаю».\n\nПривет", "Привет!", "Привет", listOf("Твои слова вчера: «Отдыхаю»."))
        val fresh = "Твои слова сегодня: «Я был у стоматолога»."
        val content = journal.composeUserContent("Что нового?")

        journal.appendTurn(content, "Нового мало.", "Что нового?", listOf(fresh), selfNote = "Я очнулся в 15:42.")

        val system = journal.messagesFor(journal.composeUserContent("А ещё?"), "Я бодр.", null, journal.recallOf(listOf(fresh)))
            .filter { it.first == ConversationJournal.ROLE_SYSTEM }
            .map { it.second }
        assertEquals(listOf("Я очнулся в 15:42."), system)
    }
}

class ConversationJournalDreamNoteTest {

    @Test
    fun `описание ночи на первом ходе — голосом агента, хранится у хода и дальше системным первым не встаёт`() {
        val journal = ConversationJournal()
        val dream = "Этой ночью мне снилось: радуга."
        val first = journal.messagesFor("привет", currentDreamNote = dream)
        assertEquals(listOf(ConversationJournal.ROLE_ASSISTANT to dream, ConversationJournal.ROLE_USER to "привет"), first)
        journal.appendTurn("привет", "здравствуй", "привет", emptyList(), dreamNote = dream)
        assertEquals(dream, journal.history()[0].dreamNote)
        val next = journal.messagesFor("дальше")
        assertEquals(ConversationJournal.ROLE_USER, next.first().first)
        assertFalse(next.any { it.second == dream })
    }

    @Test
    fun `описание ночи — за строкой о себе, на своём ходе в том же сообщении агента, на следующих системным`() {
        val journal = ConversationJournal()
        journal.appendTurn("привет", "здравствуй", "привет", emptyList())
        val messages = journal.messagesFor("что снилось?", "Я бодр.", "Этой ночью мне снилось: радуга.")
        assertEquals(
            listOf(
                ConversationJournal.ROLE_ASSISTANT to "Я бодр.\nЭтой ночью мне снилось: радуга.",
                ConversationJournal.ROLE_USER to "что снилось?",
            ),
            messages.takeLast(2),
        )
        journal.appendTurn(
            "что снилось?", "радуга", "что снилось?", emptyList(),
            selfNote = "Я бодр.", dreamNote = "Этой ночью мне снилось: радуга.", at = 5L,
        )
        assertEquals("Этой ночью мне снилось: радуга.", journal.history()[1].dreamNote)
        assertEquals(5L, journal.history()[1].at)
        assertEquals(
            listOf(
                ConversationJournal.ROLE_SYSTEM to "Я бодр.",
                ConversationJournal.ROLE_SYSTEM to "Этой ночью мне снилось: радуга.",
                ConversationJournal.ROLE_USER to "что снилось?",
            ),
            journal.messagesFor("а ещё?").drop(2).take(3),
        )
    }

    @Test
    fun `только описание ночи — сообщение агента из одной строки`() {
        val journal = ConversationJournal()
        journal.appendTurn("привет", "здравствуй", "привет", emptyList())
        assertEquals(
            ConversationJournal.ROLE_ASSISTANT to "Этой ночью мне снилось: радуга.",
            journal.messagesFor("что снилось?", currentDreamNote = "Этой ночью мне снилось: радуга.").dropLast(1).last(),
        )
    }
}

class ConversationJournalRecallTest {

    // ЗАПИСИ ГОЛОСОМ АГЕНТА — сообщением агента перед репликой, только своего
    // хода (см. ConversationJournal.messagesFor). Главная проверка —
    // [записи прошлого хода модели не подаются]: подача, оставшаяся в ленте,
    // застывает со старым провенансом и становится образцом речи агента, а
    // во всех остальных проверках механизм выглядел бы правильным.

    private val rec1 = "Твои слова вчера: «Правило есть.»."
    private val rec2 = "Я говорил на днях: «Мне снилось море.»."

    @Test
    fun `нет записей — нет вспоминания`() {
        assertEquals(null, ConversationJournal().recallOf(emptyList()))
    }

    @Test
    fun `вспоминание — записи строками, в том же порядке`() {
        assertEquals(rec1 + "\n" + rec2, ConversationJournal().recallOf(listOf(rec1, rec2)))
    }

    @Test
    fun `вспоминание стоит сообщением агента за строкой о себе и перед репликой`() {
        val journal = ConversationJournal()
        journal.appendTurn("Привет", "Привет!", "Привет", emptyList())

        val sent = journal.messagesFor("Какое правило?", "Я очнулся в 15:42.", null, rec1)

        assertEquals(
            listOf(
                ConversationJournal.ROLE_USER to "Привет",
                ConversationJournal.ROLE_ASSISTANT to "Привет!",
                ConversationJournal.ROLE_ASSISTANT to "Я очнулся в 15:42.",
                ConversationJournal.ROLE_ASSISTANT to rec1,
                ConversationJournal.ROLE_USER to "Какое правило?",
            ),
            sent,
        )
    }

    /** Стену движок ставит, когда первое сообщение не системное; сообщение агента первым быть может. */
    @Test
    fun `на пустой ленте вспоминание уходит первым`() {
        val sent = ConversationJournal().messagesFor("Какое правило?", currentRecall = rec1)

        assertEquals(
            listOf(ConversationJournal.ROLE_ASSISTANT to rec1, ConversationJournal.ROLE_USER to "Какое правило?"),
            sent,
        )
    }

    /** Проверка на молчание: вспоминание хранится в ходе, но модели на следующих ходах не уходит — и после подъёма тоже. */
    @Test
    fun `записи прошлого хода модели не подаются`() {
        val journal = ConversationJournal()
        journal.appendTurn("Какое правило?", "Такое.", "Какое правило?", listOf(rec1), recall = rec1)

        assertEquals(rec1, journal.history().single().recall)
        val expected = listOf(
            ConversationJournal.ROLE_USER to "Какое правило?",
            ConversationJournal.ROLE_ASSISTANT to "Такое.",
            ConversationJournal.ROLE_USER to "дальше",
        )
        assertEquals(expected, journal.messagesFor("дальше"))
        val raised = ConversationJournal()
        assertTrue(raised.restore(journal.history()))
        assertEquals(expected, raised.messagesFor("дальше"))
    }

    /** Запись, нужная снова, подаётся снова, а засчитывается один раз за разговор. */
    @Test
    fun `поданная раньше запись подаётся снова, но засчитана один раз`() {
        val journal = ConversationJournal()
        journal.appendTurn("Какое правило?", "Такое.", "Какое правило?", listOf(rec1), recall = rec1)

        assertEquals(emptyList<String>(), journal.unseenRecords(listOf(rec1)))
        val sent = journal.messagesFor("А ещё раз?", currentRecall = journal.recallOf(listOf(rec1)))
        assertEquals(
            listOf(ConversationJournal.ROLE_ASSISTANT to rec1, ConversationJournal.ROLE_USER to "А ещё раз?"),
            sent.takeLast(2),
        )
        assertEquals(1, sent.count { it.second == rec1 })
        journal.appendTurn("А ещё раз?", "Такое же.", "А ещё раз?", listOf(rec1), recall = rec1)
        assertEquals(0, journal.history()[1].records.single().firstSeenTurn)
    }

    /** Проверка на молчание: старый ход с записями внутри реплики лишнего сообщения не получает. */
    @Test
    fun `старый ход без вспоминания уходит как был`() {
        val journal = ConversationJournal()
        journal.appendTurn(rec1 + "\n\nКакое правило?", "Такое.", "Какое правило?", listOf(rec1))

        assertEquals(
            listOf(
                ConversationJournal.ROLE_USER to rec1 + "\n\nКакое правило?",
                ConversationJournal.ROLE_ASSISTANT to "Такое.",
                ConversationJournal.ROLE_USER to "дальше",
            ),
            journal.messagesFor("дальше"),
        )
    }

    @Test
    fun `пустое вспоминание в ход не ложится и не уходит`() {
        val journal = ConversationJournal()
        journal.appendTurn("Привет", "Привет!", "Привет", emptyList(), recall = "  ")

        assertEquals(null, journal.history().single().recall)
        assertEquals(2 + 1, journal.messagesFor("дальше", currentRecall = "").size)
    }
}

/**
 * Скрытый ход (ConversationJournal.Hidden). Ошибка здесь молчалива: скрытый
 * вопрос или заглушка, попавшие в запрос, выглядят как обычный разговор, а
 * заглушка становится образцом для копирования.
 */
class ConversationJournalHiddenTest {

    @Test fun timeoutAndRejectedAnswerStaySeparateAcrossRedraws() {
        val journal = journalWithTwoTurns()
        val before = journal.messagesFor("Следующий ход")
        journal.hideEmpty("Почти готово.", GenerationEnd.WATCHDOG_TIMEOUT, "Лимит времени")
        val timed = checkNotNull(journal.lastHiddenOnScreen())
        val notice = ReplyLanguage.screenNotice(timed.question, timed.emptyEnd)
        assertTrue(notice.contains("Время"))
        assertFalse(notice.contains("по-другому"))
        assertFalse(notice.contains("нагрев"))
        journal.hideTurn("Расскажи ещё.", "порча", listOf(ConversationJournal.Rejected("первый", "скрытый текст")))
        val rejected = checkNotNull(journal.lastHiddenOnScreen())
        assertNull(rejected.emptyEnd)
        assertEquals("Не удалось выбрать подходящий ответ.", ReplyLanguage.screenNotice(rejected.question, rejected.emptyEnd))
        assertEquals(notice, ReplyLanguage.screenNotice(timed.question, timed.emptyEnd))
        assertEquals(before, journal.messagesFor("Следующий ход"))
        journal.dropLastHidden()
        assertEquals(timed, journal.lastHiddenOnScreen())
        journal.appendTurn("Дальше", "Да", "Дальше", emptyList())
        assertNull(journal.lastHiddenOnScreen())
    }

    @Test fun emptyResponseUsesItsOwnReasonAndLanguage() {
        val journal = ConversationJournal()
        fun show(end: GenerationEnd, question: String = "Привет"): String {
            journal.hideEmpty(question, end, "закрытая диагностика")
            val row = checkNotNull(journal.lastHiddenOnScreen())
            return ReplyLanguage.screenNotice(row.question, row.emptyEnd)
        }
        assertTrue(show(GenerationEnd.WATCHDOG_TIMEOUT, "How are you?").contains("time limit"))
        assertTrue(show(GenerationEnd.WATCHDOG_CRITICAL).contains("Защита"))
        assertEquals("Ответ отменён.", show(GenerationEnd.CANCELLED))
        assertTrue(show(GenerationEnd.ENGINE_ERROR).contains("ошибка"))
        assertEquals("Модель не выдала текста.", show(GenerationEnd.COMPLETED))
        assertEquals("Модель не выдала текста.", show(GenerationEnd.UNEXPLAINED))
        journal.hideTurn("", "скрытая инициатива", emptyList())
        assertNull(journal.lastHiddenOnScreen())
        assertTrue(journal.history().isEmpty())
    }

    private fun journalWithTwoTurns() = ConversationJournal().apply {
        appendTurn("Привет", "Привет, рад тебя слышать.", "Привет", listOf("запись А"))
        appendTurn("Как дела?", "Хорошо.", "Как дела?", emptyList())
    }

    @Test
    fun `скрытый ход не уходит модели и не лежит в ленте`() {
        val journal = journalWithTwoTurns()
        journal.hideTurn("Скрытый вопрос", "повтор", listOf(ConversationJournal.Rejected("первый", "Копия")))

        val sent = journal.messagesFor("Новый вопрос").joinToString("\n") { it.second }

        assertFalse(sent.contains("Скрытый вопрос"))
        assertFalse(sent.contains(ConversationJournal.STUB))
        assertFalse(sent.contains("Копия"))
        assertEquals(2, journal.history().size)
        assertEquals(2, journal.hidden().single().afterTurn)
    }

    @Test
    fun `записи скрытого хода не помечаются уложенными`() {
        val journal = journalWithTwoTurns()
        journal.hideTurn("Скрытый вопрос", "повтор", emptyList())

        assertEquals(listOf("запись Б"), journal.unseenRecords(listOf("запись Б")))
    }

    @Test
    fun `отрезание хода уносит скрытые ходы после него и только их`() {
        val journal = journalWithTwoTurns()
        journal.dropLastTurn()
        journal.hideTurn("после первого", "повтор", emptyList())
        journal.appendTurn("Как дела?", "Хорошо.", "Как дела?", emptyList())
        journal.hideTurn("после второго", "повтор", emptyList())
        journal.appendTurn("Ещё", "Ответ.", "Ещё", emptyList())

        journal.dropLastTurn()
        assertEquals(listOf("после первого", "после второго"), journal.hidden().map { it.question })

        journal.dropLastTurn()
        assertEquals(listOf("после первого"), journal.hidden().map { it.question })
    }

    @Test
    fun `последний скрытый убирается, только если стоит последним`() {
        val journal = journalWithTwoTurns()
        journal.hideTurn("Скрытый вопрос", "повтор", emptyList())
        journal.appendTurn("Ещё", "Ответ.", "Ещё", emptyList())

        assertEquals(null, journal.dropLastHidden())
        journal.dropLastTurn()
        assertEquals("Скрытый вопрос", journal.dropLastHidden()?.question)
        assertEquals(2, journal.history().size)
    }

    @Test
    fun `закрытие разговора убирает и скрытые ходы`() {
        val journal = journalWithTwoTurns()
        journal.hideTurn("Скрытый вопрос", "повтор", emptyList())

        journal.clear()

        assertTrue(journal.hidden().isEmpty())
    }

    @Test
    fun `веб ответ появляется на экране и не входит в запрос модели`() {
        val journal = journalWithTwoTurns()
        val before = journal.messagesFor("Как дела?")
        val question = "Поищи новости"
        val title = "Пересказ новости"
        val link = "https://nplus1.ru/news/2026/11/22/news"
        val pending = requireNotNull(journal.beginWebTurn(question, "Ищу в интернете…", "новости"))
        assertEquals(pending, journal.pendingWeb)
        assertEquals(null, journal.beginWebTurn("Другой поиск", "Ищу"))
        assertEquals(null, journal.recentWebQuery)

        journal.finishWebTurn(pending, "$title\n$link", listOf(link))
        val visible = journal.screenTurns.value.single() as ConversationJournal.Web
        assertEquals(2, visible.afterTurn)
        assertEquals(question, visible.question)
        assertEquals("$title\n$link", visible.answer)
        assertEquals(listOf(link), visible.sourceUrls)
        assertEquals(null, journal.pendingWeb)
        assertEquals("новости", journal.recentWebQuery)
        assertEquals(before, journal.messagesFor("Как дела?"))
        assertEquals(2, journal.history().size)

        journal.dropLastWeb(visible)
        assertEquals(null, journal.recentWebQuery)
        assertTrue(journal.screenTurns.value.isEmpty())
        assertEquals(2, journal.history().size)
    }

    @Test fun forgeProjectAndTaskStatusStayOutOfConversationHistory() {
        val journal = journalWithTwoTurns()
        val history = journal.history()
        val next = "Как дела?"
        val before = journal.messagesFor(next)
        journal.showDocumentReply("Сделай приложение для учёта расходов", "Черновик проекта", null)
        journal.showTask("apk:1", "Собрать APK · Расходы", "Собираю APK")
        journal.showTask("apk:1", "Собрать APK · Расходы", "APK готов", updateOnly = true)
        val rows = journal.screenTurns.value
        assertEquals(2, rows.size)
        assertEquals("Черновик проекта", (rows.first() as ConversationJournal.DocumentReply).answer)
        val progress = rows.last() as ConversationJournal.Web
        assertEquals("APK готов", progress.answer)
        assertEquals(null, journal.pendingWeb)
        journal.dropLastWeb(progress)
        journal.showTask("apk:1", "Собрать APK · Расходы", "Поздний ответ", updateOnly = true)
        assertEquals(1, journal.screenTurns.value.size)
        assertEquals(history, journal.history())
        assertEquals(before, journal.messagesFor(next))
    }

    private val oldHome = "Пока пользователь этого не видел, со мной было: вчера сторож оборвал работу. " +
        "Расскажи пользователю об этом одной-двумя фразами, от себя."

    @Test fun restoringConversationOnlyRestoresDialogue() {
        val journal = ConversationJournal()
        val question = "Собираю проект"
        assertTrue(journal.restore(listOf(ConversationJournal.Turn(question, "Понял", question))))
        assertTrue(journal.screenTurns.value.isEmpty())
        val next = "Продолжай"
        assertEquals(listOf(question, "Понял", next), journal.messagesFor(next).map { it.second })
        assertEquals(1, journal.turnCount)
    }

    @Test fun legacyHomeInitiativeAndItsFragmentAreNotReplayed() {
        val journal = ConversationJournal()
        val prompt = "Пользователь молчит больше часа. $oldHome"
        val other = "Пользователь молчит больше часа. Предложи проверить обещание."
        val turns = listOf(
            ConversationJournal.Turn(prompt, "За две минуты я нагрелся и заряд", ""),
            ConversationJournal.Turn(other, "Актуально?", ""),
            ConversationJournal.Turn(prompt, "Вижу цитату", prompt)
        )
        assertTrue(journal.restore(turns))
        assertEquals(4, journal.stableMessageCount())
        assertEquals(listOf(other, "Актуально?", prompt, "Вижу цитату", "Ещё"),
            journal.messagesFor("Ещё").map { it.second })
        assertEquals(turns, journal.history())
    }

    @Test fun legacyHomeBlockIsRemovedWithoutChangingTheQuestionOrDocument() {
        val journal = ConversationJournal()
        val quote = ConversationJournal.toAgent(oldHome)
        val question = "Объясни\n\n$quote"
        val attachment = "Вложение\n\n$quote"
        val content = journal.composeUserContent(question, curiosityAsk = oldHome, crossChannel = "вчера", document = attachment)
        val clean = journal.composeUserContent(question, crossChannel = "вчера", document = attachment)
        assertTrue(journal.restore(listOf(ConversationJournal.Turn(content, "Ответ", question))))
        assertEquals(listOf(clean, "Ответ", "Ещё"), journal.messagesFor("Ещё").map { it.second })
        assertEquals(content, journal.history().single().userContent)
    }
    @Test fun echoUsesDialogueIndicesEvenWithOldReportsInTheMiddle() {
        val prompt = "Пользователь молчит больше часа. $oldHome"
        val report = ConversationJournal.Turn(prompt, "Сторож прервал работу телефона.", "")
        val copy = "Лодка подошла к дальнему берегу."
        val turns = listOf(
            report,
            ConversationJournal.Turn("Что видно?", copy, "Что видно?"),
            ConversationJournal.Turn("Сколько?", "Пятнадцать.", "Сколько?"),
            report,
            ConversationJournal.Turn("Где?", "Во дворе.", "Где?"),
            report,
        )
        val journal = ConversationJournal()
        assertTrue(journal.restore(turns))
        assertNull(EchoIntercept.decide(report.agentContent, "И ещё?", turns))
        val retry = requireNotNull(EchoIntercept.decide(copy, "И ещё?", turns))
        assertEquals(setOf(1), retry.without)
        assertEquals(listOf("Сколько?", "Пятнадцать.", "Где?", "Во дворе.", "И ещё?"),
            journal.messagesFor("И ещё?", without = retry.without).map { it.second })
        val repeated = ConversationJournal.Turn("И ещё?", copy, "И ещё?")
        assertEquals(copy, EchoCheck.ofLast(turns + repeated + report)?.selfRepeat)
        assertNull(EchoCheck.ofLast(listOf(report)))
        assertNull(EchoIntercept.decide(copy, "Позже?", turns + repeated.copy(agentContent = "Позже.")))
        assertEquals(turns, journal.history())
    }

    @Test fun echoKeepsAQuotationAndAnAgentInitiative() {
        val prompt = "Пользователь молчит больше часа. $oldHome"
        val quoted = ConversationJournal.Turn(prompt, "Разберу твой пример.", prompt)
        val initiative = ConversationJournal.Turn("Спроси про поездку.", "Какие города тебе понравились?", "")
        val history = listOf(quoted, initiative)
        for ((index, turn) in history.withIndex())
            assertEquals(setOf(index), EchoIntercept.decide(turn.agentContent, "Опять?", history)?.without)
    }

    @Test fun oldNoticeAloneLeavesNoUnsupportedAnswerNote() {
        val journal = ConversationJournal()
        val prompt = "Пользователь молчит больше часа. $oldHome"
        assertTrue(journal.restore(listOf(ConversationJournal.Turn(prompt, "И заряд", ""))))
        val content = journal.composeUserContent("Привет")
        assertEquals("Привет", content)
        assertEquals(0, journal.stableMessageCount())
        assertEquals(listOf(content), journal.messagesFor(content).map { it.second })
    }

    @Test fun resultLinkLeavesSourcesHistoryAndOriginalTextIntact() {
        val journal = journalWithTwoTurns()
        val before = journal.messagesFor("Продолжим?")
        val url = "https://github.com/example/demo/blob/abcdef/Main.kt#L75"
        val lead = "Просмотрел 4 из 1154 файлов. Ответ модели недоступен — модель не загружена."
        val full = "GitHub · example/demo\n\n$lead\n" + "75 | class Main\n".repeat(12) + "[1] $url"
        val pending = requireNotNull(journal.beginWebTurn("Изучи проект", "Читаю"))
        journal.finishWebTurn(pending, full, listOf(url), lead = lead)
        val row = journal.screenTurns.value.last() as ConversationJournal.Web
        val shown = ResultExpansion()
        assertEquals(lead, row.preview)
        assertFalse(shown.isOpen(row))
        assertTrue(shown.toggle(row, journal.screenTurns.value))
        assertTrue(shown.isOpen(row))
        assertEquals(full, row.answer)
        assertEquals(url, resultSource("[1] $url", row.sourceUrls))
        assertEquals(url, resultSource("Источник: $url", row.sourceUrls))
        assertEquals(url, resultSource(url, row.sourceUrls))
        assertEquals(null, resultSource("[1] https://extra.invalid/", row.sourceUrls))
        assertEquals(null, resultSource("75 | $url", row.sourceUrls))
        assertTrue(shown.toggle(row, journal.screenTurns.value))
        assertFalse(shown.isOpen(row))
        assertEquals(before, journal.messagesFor("Продолжим?"))
        assertEquals(full, row.answer)
    }

    @Test fun onlyLongFinishedResultsFoldAndReplacementsStartClosed() {
        val journal = ConversationJournal()
        val shown = ResultExpansion()
        val plan = "Подтвердить план?\n" + "• пункт\n".repeat(6)
        journal.showTask("1", "Заказ", plan)
        fun last() = journal.screenTurns.value.last()
        assertEquals(null, last().preview)
        assertFalse(shown.toggle(last(), journal.screenTurns.value))
        journal.showTask("1", "Заказ", plan + "Подтвердить?", finished = true)
        assertEquals(null, last().preview)
        journal.showTask("1", "Заказ", "Готово", finished = true)
        assertEquals(null, last().preview)
        journal.showTask("1", "Заказ", "Проверил. " + "текст".repeat(50), finished = true)
        val old = last()
        assertEquals("Проверил.", old.preview)
        assertTrue(shown.toggle(old, journal.screenTurns.value))
        journal.showTask("1", "Заказ", "Собрал.\n1\n2\n3\n4", finished = true)
        assertEquals("Собрал.", last().preview)
        assertFalse(shown.isOpen(last()))
        assertFalse(shown.toggle(old, journal.screenTurns.value))
        shown.retain(journal.screenTurns.value)
        assertFalse(shown.isOpen(old))
        journal.showDocumentReply("Заказ", plan, null)
        assertEquals(null, last().preview)
        val pending = requireNotNull(journal.beginWebTurn("Индекс", "Проверяю"))
        journal.finishWebTurn(pending, plan, emptyList(), 123L, lead = "Проверил.")
        assertEquals(null, last().preview)
        assertEquals(123L, journal.refreshOfferedAt)
    }

    @Test fun identicalReportsExpandIndependentlyAndCannotComeBackAfterClear() {
        val journal = ConversationJournal()
        val shown = ResultExpansion()
        repeat(2) { journal.showDocumentReply("Граф", "а".repeat(201), null, lead = "Проверил граф.") }
        val (first, second) = journal.screenTurns.value
        assertEquals(first, second)
        assertTrue(shown.toggle(first, journal.screenTurns.value))
        assertTrue(shown.isOpen(first))
        assertFalse(shown.isOpen(second))
        journal.clear()
        assertFalse(shown.toggle(first, journal.screenTurns.value))
        assertTrue(journal.screenTurns.value.isEmpty())
    }

    @Test
    fun indexOfferIsBoundToTheLastCompletedScreenTurn() {
        val journal = journalWithTwoTurns()
        val before = journal.messagesFor("Продолжим?")
        val status = requireNotNull(journal.beginWebTurn("Индекс устарел?", "Проверяю"))
        assertEquals(null, journal.refreshOfferedAt)
        journal.finishWebTurn(status, "Могу обновить", emptyList(), 123L)
        assertEquals(123L, journal.refreshOfferedAt)
        assertEquals(null, journal.recentWebQuery)
        assertEquals(before, journal.messagesFor("Продолжим?"))
        val next = requireNotNull(journal.beginWebTurn("Другой вопрос", "Поиск", "тема"))
        assertEquals(null, journal.refreshOfferedAt)
        journal.finishWebTurn(next, "Могу обновить", emptyList())
        assertEquals(null, journal.refreshOfferedAt)
        assertEquals("тема", journal.recentWebQuery)
    }
}

class ReplyBudgetTest {
    @Test fun telegramRetriesShareTheFirstPassClock() {
        var now = 90_000L
        val turn = ReplyBudget.TelegramTurn(300_000L) { now }
        now += 177_100
        assertFalse(turn.expired())
        now += 122_899
        assertFalse(turn.expired())
        now++
        assertEquals(300_000L, turn.elapsedMs)
        assertTrue(turn.expired())
        assertTrue(turn.exhausted)
        assertFalse(ReplyBudget.TelegramTurn(300_000L) { now }.expired())
    }

    private fun sample(prompt: Int? = 7000, count: Int? = 101, start: Long? = 1000, elapsed: Long = 11000,
                       limit: Int = ReplyBudget.SCREEN, end: GenerationEnd = GenerationEnd.COMPLETED,
                       retry: Boolean = false) =
        ReplyBudget.sample(limit, prompt, count, start, elapsed, 300000L, end, retry)

    @Test fun channelAndContextCapsStayIndependent() {
        assertEquals(512, sample().reserve)
        assertEquals(300, sample(limit = ReplyBudget.TELEGRAM).reserve)
        assertEquals(291, sample(prompt = 7900).reserve)
        assertEquals(0, sample(prompt = 8191, count = 1).available)
        assertTrue(sample(count = 512).ceiling)
        assertFalse(sample(count = 513).ceiling)
    }

    @Test fun slowPrefillLeavesLessTimeForTheSameOutput() {
        assertEquals(101, sample(start = 290000, elapsed = 300000).reserve)
        assertEquals(0, sample(start = 300000, elapsed = 300100).reserve)
        assertEquals(201, sample(start = 280000, elapsed = 290000).reserve)
        assertEquals(1, sample(start = 299999, elapsed = Long.MAX_VALUE).reserve)
    }

    @Test fun unknownAndAbnormalRunsDoNotTrainSpeed() {
        for (invalid in listOf(sample(prompt = null), sample(prompt = 0), sample(prompt = 8192),
            sample(prompt = 8190, count = 4), sample(count = null), sample(count = 513), sample(count = 1),
            sample(start = null), sample(start = 0, elapsed = 0), sample(elapsed = -1),
            sample(end = GenerationEnd.WATCHDOG_TIMEOUT), sample(end = GenerationEnd.ENGINE_ERROR),
            sample(retry = true))) assertEquals(null, invalid.reserve)
    }

    @Test fun boundedCountersResetAtModelBoundary() {
        val meter = ReplyBudget.Meter(ReplyBudget.SCREEN)
        meter.record("one", sample(count = 512))
        repeat(30) { meter.record("one", sample()) }
        val full = meter.record("one", sample(end = GenerationEnd.WATCHDOG_TIMEOUT))
        assertTrue(full.contains("Ходов 32"))
        assertTrue(full.contains("у предела 1"))
        assertTrue(full.contains("сторож 1"))
        val next = meter.record("one", sample(retry = true))
        assertTrue(next.contains("у предела 0"))
        assertTrue(next.contains("без расчёта 2"))
        for (fingerprint in listOf("two", null, null)) {
            val report = meter.record(fingerprint, sample())
            assertTrue(report.contains("Ходов 1 "))
            assertFalse(report.contains("two"))
        }
    }

    @Test fun measurementDoesNotChangeTheLiveJournal() {
        val journal = ConversationJournal()
        journal.notePromptTokens(7000)
        val meter = ReplyBudget.Meter(ReplyBudget.SCREEN)
        meter.record("one", sample(start = 290000, elapsed = 300000))
        assertEquals(480, journal.roomLeft(ReplyBudget.CONTEXT, ReplyBudget.SCREEN))
        assertEquals(1020, journal.maxContentChars(ReplyBudget.CONTEXT, ReplyBudget.SCREEN))
        assertEquals(7000, journal.lastPromptTokens)
    }
    @Test fun projectedCapacityAndActualLimitAreIndependent() {
        fun telegram(prompt: Int) = sample(prompt = prompt, count = 300, limit = 300)
        assertEquals(512, telegram(7679).projected)
        assertEquals(511, telegram(7680).projected)
        assertEquals(300, telegram(7679).reserve)
        assertEquals(300, telegram(7680).reserve)
        assertEquals(300, sample(count = 300, limit = 300, elapsed = 300000).projected)
        assertEquals(0, sample(count = 300, limit = 300, start = 300000, elapsed = 300001).projected)
        assertNull(sample(count = 301, limit = 300).projected)
    }

    @Test fun projectionCountsOnlyMeasurableHitsAtTheLimit() {
        val meter = ReplyBudget.Meter(300)
        fun record(row: ReplyBudget.Sample) = meter.record("one", row)
        val full = sample(count = 300, limit = 300)
        assertTrue(record(sample(limit = 300)).contains("нет замеров"))
        assertTrue(record(full).contains("1 из 1"))
        record(sample(count = 300, limit = 300, end = GenerationEnd.WATCHDOG_TIMEOUT))
        record(sample(count = 300, limit = 300, retry = true))
        record(sample(count = 300, limit = 300, start = null))
        val report = record(sample(prompt = 7680, count = 300, limit = 300))
        assertTrue(report.contains("у предела 5"))
        assertTrue(report.contains("1 из 2"))
        assertTrue(report.contains("без расчёта 3"))
        repeat(32) { record(sample(limit = 300)) }
        assertTrue(record(full).contains("1 из 1"))
        assertTrue(meter.record("two", sample(limit = 300)).contains("нет замеров"))
    }

}
