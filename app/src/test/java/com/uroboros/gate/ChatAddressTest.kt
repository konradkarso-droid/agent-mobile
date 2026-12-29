package com.uroboros.gate

import com.uroboros.llm.ChatLine
import com.uroboros.memory.nav.AddressSorter
import com.uroboros.memory.nav.AddressSorter.Answer.ANSWER
import com.uroboros.memory.nav.AddressSorter.Answer.ASK
import com.uroboros.memory.nav.AddressSorter.Answer.SILENT
import com.uroboros.memory.nav.AddressSorter.Message
import com.uroboros.memory.nav.AddressSorter.Ring
import com.uroboros.memory.nav.PersonKey
import com.uroboros.memory.nav.Place
import com.uroboros.memory.nav.SemanticFeatures
import com.uroboros.memory.nav.TestVerbs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ChatAddressTest {
    private val bot = PersonKey("tg:user:21")
    private val author = PersonKey("tg:user:22")
    private val other = PersonKey("tg:user:23")
    private val peer = PersonKey("tg:user:24")
    private val self = AddressSorter.Self(bot, setOf("test_bot"), listOf("Астра", "Астрочка"))
    private val call = Message(Place.GROUP, author, "Астра, как дела?", other)
    private val reply = Message(Place.GROUP, author, "Не, это я Астре Садовой ответил...", bot)

    private fun line(id: Long, sender: PersonKey, recipient: PersonKey, text: String, ring: Ring?, why: String?) =
        ChatLine(id, "chat", 3L, id * 10, sender.id, "тест", "", false, sender == bot, text,
            ring?.name, why, recipient.id, id * 1000, Place.GROUP.name)

    private val original = line(1, author, other, call.text, Ring.DOUBTFUL, null)
    private val ask = line(2, bot, author, ChatReply.ASK_TEXT, null, ChatAddress.askReason(10))
    private val prior = listOf(ask, original)

    private suspend fun route(m: Message, rows: List<ChatLine>, id: Long? = 20, at: Long = 4000,
                              chat: String = "chat", thread: Long? = 3L): AddressSorter.Route {
        val w = TgWords.Words(m, PersonKey(chat), thread, 40, "", "", false, at, null)
        return ChatAddress.refine(w, self, id, AddressSorter.sort(m, self)) { rows }
    }

    private suspend fun corrected(): List<ChatLine> {
        val correction = route(reply, prior)
        assertEquals(Ring.GENERAL, correction.ring)
        return listOf(line(3, author, bot, reply.text, correction.ring, correction.reason)) + prior
    }

    @Test fun onlyRepeatedConflictInTheSameConversationGoesQuiet() = runBlocking {
        assertEquals(Ring.DOUBTFUL, route(call, emptyList()).ring)
        val rows = corrected()
        val repeated = route(call.copy(text = "Астра, привет!"), rows)
        assertEquals(AddressSorter.Answer.SILENT, AddressSorter.answer(repeated.ring))
        assertEquals(AddressSorter.Memory.NONE, AddressSorter.memory(repeated.ring))
        assertFalse(AddressSorter.judged(repeated.ring))
        for (different in listOf(call.copy(sender = peer), call.copy(replyTo = peer),
            call.copy(text = "Астрочка, привет!"), call.copy(text = "Астра, привет! Астрочка, ты здесь?")))
            assertEquals(Ring.DOUBTFUL, route(different, rows).ring)
        assertEquals(Ring.DOUBTFUL, route(call, rows, thread = null).ring)
        assertEquals(Ring.DOUBTFUL, route(call, rows, chat = "other").ring)
        assertEquals(Ring.DOUBTFUL, route(call, rows, at = 90_000_000L).ring)
        assertEquals(Ring.DOUBTFUL, route(call, rows.dropLast(1)).ring)
        assertEquals(Ring.DOUBTFUL, route(call, rows - ask).ring)
        val newer = List(ChatAddress.WINDOW) { original.copy(id = it + 50L, messageId = it + 80L) }
        assertEquals(Ring.DOUBTFUL, route(call, newer + rows).ring)
        for (direct in listOf(call.copy(replyTo = bot), call.copy(replyTo = null),
            call.copy(place = Place.DIRECT), call.copy(mentions = listOf("test_bot")),
            call.copy(textMentions = listOf(bot)), call.copy(commands = listOf("/start@test_bot"))))
            assertEquals(Ring.TO_AGENT, route(direct, rows).ring)
    }

    @Test fun verifyQuestionAndSenderBeforeInterpretingADenial() = runBlocking {
        assertEquals(Ring.GENERAL, route(reply.copy(text = "Нет, не тебе."), prior).ring)
        assertEquals(Ring.GENERAL, route(reply.copy(text = "Нет"), prior, at = 1999).ring)
        for (message in listOf("Да", "Нет?", "Нет, я уже ответил.", "Нет, я тебе писал", "Нет, я Вам ответил", "Нет, не тебе. А ты что думаешь?",
            "«Нет, не тебе»", "Нет, я не ответил", "Астра, это тебе!"))
            assertEquals(message, Ring.TO_AGENT, route(reply.copy(text = message), prior).ring)
        assertEquals(Ring.TO_AGENT, route(reply, prior, id = 21).ring)
        assertEquals(Ring.TO_AGENT, route(reply, prior, at = 1_000_000L).ring)
        assertEquals(Ring.TO_AGENT, route(reply.copy(sender = peer), prior).ring)
        assertEquals(Ring.TO_AGENT, route(reply, listOf(ask.copy(reason = null), original)).ring)
        assertEquals(Ring.TO_AGENT, route(reply, listOf(ask.copy(sender = peer.id), original)).ring)
        assertEquals(Ring.TO_AGENT, route(reply.copy(textMentions = listOf(bot)), prior).ring)
    }

    @Test fun correctionsCanBeInformalButMustStillBeUnambiguous() = runBlocking {
        for (text in listOf("Нет)", "Не тебе ))", "Нет, я Ирине отвечал.", "Не, это я Павлу отвечала!")) {
            val denial = reply.copy(text = text)
            assertEquals(text, Ring.GENERAL, route(denial, prior).ring)
            assertEquals(text, Ring.TO_AGENT, route(denial, prior, id = 21).ring)
        }
        for (text in listOf("Нет?)", "Нет, я Вам отвечала.", "Нет, я Ирине отвечал. А ты согласен?"))
            assertEquals(text, Ring.TO_AGENT, route(reply.copy(text = text), prior).ring)
    }

    private val alex = self.copy(names = listOf("Александр", "Саша"))
    private val human = line(1, other, author, "Сборка остановилась из-за ошибки.", Ring.GENERAL, null)
        .copy(name = "Александр Садовой")
    private val mine = line(2, bot, author, "Я проверил температуру.", null, null).copy(isBot = true)

    private suspend fun decide(
        text: String, rows: List<ChatLine>, target: PersonKey? = null, replyId: Long? = null,
        recipientName: String? = null, at: Long = 4000, conversation: Boolean = true,
        sender: PersonKey = author, botSender: Boolean = false,
    ): AddressSorter.Route {
        val message = Message(Place.GROUP, sender, text, target)
        val w = TgWords.Words(message, PersonKey("chat"), 3L, 40, "", "", botSender, at, null, recipientName)
        return ChatAddress.resolve(w, alex, replyId, conversation) { rows.take(it) }
    }

    @Test fun telegramSuppliesTheOtherAlexEvenBeforeTheChatHasHistory() = runBlocking {
        val me = GateBotApi.Me(21, "test_bot")
        suspend fun fromTelegram(reply: String, entities: String = "[]", text: String = "Александр, ты здесь?"): Ring {
            val update = """[{"update_id":42,"message":{"message_id":19,"date":6,
                "chat":{"id":-5,"type":"supergroup"},"from":{"id":22,"is_bot":false},
                "text":"$text","entities":$entities,"reply_to_message":$reply}}]"""
            val msg = GateBotApi.updates(TgJson.parse(update)).single().message!!
            val w = (TgWords.of(msg, me) as TgWords.Read.Of).words
            return ChatAddress.resolve(w, alex, msg.replyToMessageId, true) { emptyList() }.ring
        }
        val peer = """{"message_id":9,"from":{"id":23,"first_name":"Александр","is_bot":false}}"""
        assertEquals(Ring.GENERAL, fromTelegram(peer))
        assertEquals(Ring.TO_AGENT, fromTelegram(peer.replace("23", "21")))
        assertEquals(Ring.TO_AGENT, fromTelegram(peer, """[{"type":"mention","offset":0,"length":9}]""",
            "@test_bot Александр, ты здесь?"))
        assertEquals(Ring.GENERAL, fromTelegram("null",
            """[{"type":"text_mention","offset":0,"length":9,"user":{"id":23}}]"""))
        assertEquals(Ring.TO_AGENT, fromTelegram("null",
            """[{"type":"text_mention","offset":0,"length":9,"user":{"id":21}}]"""))
        assertEquals(Ring.DOUBTFUL, fromTelegram(peer.replace("Александр", "Александра")))
        assertEquals(Ring.DOUBTFUL, fromTelegram(peer.replace("false", "true")))
        assertEquals(Ring.DOUBTFUL, fromTelegram(peer.replace("9,", """9,"sender_chat":{"id":-6},""")))
        assertEquals(Ring.TO_AGENT, fromTelegram(peer.replace("9,", """9,"forum_topic_created":{},""")))
    }

    @Test fun namesakeNeedsTheExactMessageOrAConfirmedCorrection() = runBlocking {
        val text = "Александр, а ты как считаешь?"
        val resolved = decide(text, listOf(human), other, 10)
        assertEquals(Ring.GENERAL, resolved.ring)
        assertEquals(AddressSorter.Memory.NONE, AddressSorter.memory(resolved.ring))
        assertFalse(AddressSorter.judged(resolved.ring))
        assertFalse(AddressSorter.modelReads(resolved.ring))
        for (row in listOf(human.copy(messageId = 11), human.copy(sender = peer.id),
            human.copy(thread = null), human.copy(chat = "elsewhere"), human.copy(isBot = true)))
            assertEquals(Ring.DOUBTFUL, decide(text, listOf(row), other, 10).ring)
        assertEquals(Ring.DOUBTFUL, decide(text, listOf(human), other, 10, "Пётр").ring)
        assertEquals(Ring.DOUBTFUL, decide(text, listOf(human), other, null, "Александр").ring)
        assertEquals(Ring.DOUBTFUL, decide("Александр, привет! Саша, а ты?", listOf(human), other, 10).ring)
        assertEquals(Ring.TO_AGENT, decide(text, listOf(human), bot, 10).ring)
        assertEquals(Ring.TO_AGENT, decide(text, emptyList()).ring)
    }

    @Test fun declaredShortNameDoesNotOverrideAnExplicitReplyToANamesake() = runBlocking {
        val selfWithForms = alex.copy(names = listOf("Александр", "Саш", "Саша"))
        suspend fun test(text: String, to: PersonKey?, name: String?, mention: Boolean = false): Ring {
            val m = Message(Place.GROUP, author, text, to, if (mention) listOf("test_bot") else emptyList())
            val w = TgWords.Words(m, PersonKey("chat"), 3L, 40, "", "", false, 4000, null, name)
            return ChatAddress.resolve(w, selfWithForms, to?.let { 10L }, true) { listOf(human) }.ring
        }
        for (text in listOf("Саш, привет!", "Саша, что дальше?", "Да, Саш.", "Я тут, Саш.")) {
            assertEquals(text, Ring.GENERAL, test(text, other, "Александр"))
            assertEquals(text, Ring.GENERAL, test(text, other, null))
            assertEquals(text, Ring.DOUBTFUL, test(text, peer, "Иван"))
            assertEquals(text, Ring.TO_AGENT, test(text, other, "Александр", mention = true))
            assertEquals(text, Ring.TO_AGENT, test(text, bot, "Александр"))
            assertEquals(text, Ring.TO_AGENT, test(text, null, null))
        }
        assertEquals(Ring.DOUBTFUL, test("Саша, ты тут? Саш, ответь!", other, "Александр"))
    }

    @Test fun closedExchangeAndShortFollowUpHaveOppositeOutcomes() = runBlocking {
        for (s in listOf("Спасибо, понятно.", "Понял!", "Спасибо тебе!", "Ок.")) {
            val r = decide(s, listOf(mine))
            assertEquals(s, AddressSorter.Answer.SILENT, AddressSorter.answer(r.ring))
        }
        for (s in listOf("А почему?", "Как именно?", "А что дальше?", "А сколько это займёт?", "Why?"))
            assertEquals(s, Ring.TO_AGENT, decide(s, listOf(mine)).ring)
        for (text in listOf("А как это исправить?", "А можно подробнее?", "А почему так?", "В смысле?")) {
            assertEquals(text, Ring.TO_AGENT, decide(text, listOf(mine)).ring)
            assertEquals(text, Ring.GENERAL, decide(text, listOf(mine), other, 10).ring)
            assertEquals(text, Ring.GENERAL, decide(text, listOf(human, mine)).ring)
        }
        assertEquals(Ring.TO_AGENT, decide("Да", listOf(mine.copy(text = "Стало понятнее?"))).ring)
        assertEquals(Ring.DOUBTFUL, decide("Другое дело.", listOf(mine)).ring)
        assertEquals(Ring.GENERAL, decide("Нет, не тебе.", listOf(ask)).ring)
        assertEquals(Ring.TO_AGENT, decide("Да, тебе.", listOf(ask)).ring)
        assertEquals(Ring.GENERAL, decide("А почему?", listOf(ask)).ring)
    }

    @Test fun aNewParticipantDoesNotInheritTheFloor() = runBlocking {
        for (last in listOf(mine.copy(replyTo = peer.id), mine.copy(chat = "other"),
            mine.copy(thread = null), mine.copy(at = 8000), mine.copy(at = 0)))
            assertEquals(Ring.GENERAL, decide("А почему?", listOf(last)).ring)
        assertEquals(Ring.GENERAL, decide("А почему?", listOf(mine), at = 1_000_000).ring)
        assertEquals(Ring.GENERAL, decide("А почему?", listOf(mine), sender = peer).ring)
        assertEquals(Ring.GENERAL, decide("А почему?", listOf(mine), other, 10).ring)
        assertEquals(Ring.DOUBTFUL, decide("А почему?", listOf(mine), conversation = false).ring)
        assertEquals(Ring.DOUBTFUL, decide("А почему?", listOf(mine), botSender = true).ring)
        assertEquals(Ring.DOUBTFUL, decide("А ты откуда знаешь?", listOf(mine), sender = peer).ring)
    }

    @Test fun twoExplanationsCompeteForTheSameQuestion() = runBlocking {
        val reply = mine.copy(text = "Сборка занимает минуту.")
        val aside = human.copy(id = 3, at = 3000, replyTo = null, text = "Встреча в пятницу.")
        val question = "А почему сборка остановилась?"
        assertEquals(Ring.TO_AGENT, decide(question, listOf(aside, reply)).ring)
        assertEquals(Ring.GENERAL, decide("А почему?", listOf(aside, reply)).ring)
        assertEquals(Ring.GENERAL, decide(question, listOf(aside.copy(text = "Сборка сорвалась."), reply)).ring)
        assertEquals(Ring.GENERAL, decide(question, listOf(aside.copy(replyTo = author.id), reply)).ring)
        assertEquals(Ring.GENERAL, decide(question, listOf(aside.copy(sender = author.id), reply)).ring)
        for (text in listOf("Александр, почему сборка остановилась?", "Александр, спасибо!", "Спасибо, Александр!"))
            assertEquals(Ring.GENERAL, decide(text, listOf(human)).ring)
        assertEquals(Ring.TO_AGENT, decide("Александр, почему сборка остановилась?", listOf(human.copy(replyTo = null))).ring)
    }

    @Test fun useThePhoneDictionaryAndVectorsOnlyWithinTheExchange() = runBlocking {
        val dictionary = TestVerbs.lemmas
        val meaning = SemanticFeatures(TestVerbs.vectors, dictionary)
        val message = Message(Place.GROUP, author, "А сколько стоит клинок?")
        val w = TgWords.Words(message, PersonKey("chat"), 3L, 40, "", "", false, 4000, null)
        suspend fun check(text: String, vectors: Boolean) = ChatAddress.resolve(
            w, alex, null, true, dictionary, meaning.takeIf { vectors }
        ) { listOf(mine.copy(text = text)) }.ring
        assertEquals(Ring.TO_AGENT, check("У клинка есть рукоять.", false))
        assertEquals(Ring.DOUBTFUL, check("Это меч.", false))
        assertEquals(Ring.TO_AGENT, check("Это меч.", true))
        assertEquals(Ring.DOUBTFUL, check("Завтра выходной.", true))
    }

    @Test fun politenessDoesNotHideAQuestion() = runBlocking {
        assertEquals(Ring.DOUBTFUL, decide("Спасибо большое?", listOf(mine)).ring)
        assertEquals(Ring.TO_AGENT, decide("Спасибо! А ты сам что думаешь?", listOf(mine)).ring)
    }

    /** Одна и та же фраза при смене адресата и при перехвате темы.
     * Заранее размеченные сцены, без выгрузки личной переписки. */
    @Test fun conversationScenarios() = runBlocking {
        val meaning = SemanticFeatures(TestVerbs.vectors, TestVerbs.lemmas)
        val answer = mine.copy(text = "Сборка остановилась из-за перегрева.")
        val aside = human.copy(id = 3, at = 3000, replyTo = null, text = "Завтра выходной.")
        val rival = aside.copy(text = "Сборка началась в полдень.")
        var count = 0
        suspend fun expect(
            expected: AddressSorter.Answer, rows: List<ChatLine>, phrases: List<String>,
            to: PersonKey? = null, name: String? = null,
        ) {
            for (text in phrases) {
                val m = Message(Place.GROUP, author, text, to)
                val w = TgWords.Words(m, PersonKey("chat"), 3L, 40, "", "", false, 6000, null, name)
                val r = ChatAddress.resolve(w, alex, to?.let { 30L }, true, TestVerbs.lemmas, meaning) { rows.take(it) }
                assertEquals("$text · ${r.reason}", expected, AddressSorter.answer(r.ring))
                count++
            }
        }

        val calls = listOf("Александр, а ты придёшь?", "Спасибо, Александр!", "Александр, как дела?",
            "Александр, уточни про сборку", "Привет, Александр!", "Александр, что дальше?",
            "Александр, спасибо за разбор.", "Как считаешь, Александр?", "Слушай Александр, есть идея?",
            "Александр! Можно подробнее?")
        expect(SILENT, emptyList(), calls, other, "Александр")
        expect(ANSWER, listOf(human), calls, bot, "Александр")
        expect(ASK, emptyList(), calls, peer, "Марина")
        expect(SILENT, listOf(answer), listOf("Понял.", "Спасибо большое!", "Спасибо, понятно.", "Ок",
            "Ясно.", "Спасибо тебе!", "Всё, спасибо!", "Поняла, благодарю.", "👍", "Спасибо, всё ясно.",
            "Спасибо!", "Спс.", "Огромное спасибо!", "Ясно, спасибо!", "Ладно, понял.", "Ну, понятно."))
        expect(ANSWER, listOf(answer), listOf("А почему?", "Как именно?", "А что дальше?", "А сколько это займёт?",
            "А почему так?", "Что со сборкой?", "А что с перегревом?", "И что теперь?", "Это надолго?", "В смысле?",
            "Почему именно?", "Как так?", "А как это исправить?", "А это надолго?", "Сколько времени займёт сборка?",
            "И откуда?", "Как устранить перегрев?", "А можно подробнее?"))
        val questions = listOf("А сборка закончилась?", "Тогда сколько времени займёт сборка?",
            "А почему остановилась сборка?", "А отчего сорвалась сборка?", "Тогда как перезапустить сборку?",
            "А что будет с этой сборкой?")
        expect(ANSWER, listOf(aside, answer), questions + "А как быть с перегревом?")
        expect(SILENT, listOf(rival, answer), questions)
        expect(SILENT, listOf(answer), listOf("Пётр, ты с нами?", "Маша, как сборка?", "Всем привет!",
            "Ребята, кто будет на встрече?", "Кто-нибудь знает про сборку?", "Спасибо, ребята.", "Игорь, что скажешь?",
            "Коллеги, есть идеи?", "Ребята, всем привет!", "Кто из вас следит за сборкой?", "Таня, как там со сборкой?"))
        expect(SILENT, listOf(human), listOf("Александр, как сборка?", "Александр, спасибо!", "Спасибо, Александр!"))
        expect(ASK, listOf(answer), listOf("Есть ещё версия.", "У меня вопрос.", "Не уверен.", "А как же поездка?",
            "Ещё одна мысль.", "А как дела на работе?", "Завтра встреча?", "Тут что-то непонятно."))
        assertEquals(99, count)
    }
}
