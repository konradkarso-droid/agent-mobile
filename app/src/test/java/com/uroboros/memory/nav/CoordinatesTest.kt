package com.uroboros.memory.nav

import com.uroboros.memory.SourceKind
import com.uroboros.memory.Sticker
import com.uroboros.memory.nav.Coordinates.Address
import com.uroboros.memory.nav.Coordinates.TimeSource
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoordinatesTest {

    /** Таблица глаголов — как на телефоне (см. TestVerbs). */
    @Before
    fun verbs() = TestVerbs.install()

    private val owner = SourceKind.USER_STATED.name
    private val agent = SourceKind.AGENT_INFERRED.name
    private val ocr = SourceKind.OCR_EXTRACTED.name

    @Test fun groupNavigationKeepsAuthorReplyAndSubjectSeparate() {
        val ivan = "tg:user:21"
        val sameName = "tg:user:22"
        val record = Sticker(content = "Александр говорил, что ты передал чертёж Марине.",
            speaker = ivan, place = Place.GROUP.name, chat = "tg:chat:-1/3", addressRing = "ABOUT_AGENT",
            replyTo = sameName, messageId = 7L, createdAt = 123L)
        assertNull(Coordinates.speakerOf(record.copy(speaker = null), ivan))
        val source = Clouds.fromRecord(record, ivan)
        assertEquals(PersonKey.OWNER, source.speaker)
        assertEquals(setOf(PersonKey(sameName)), source.about)
        assertEquals(setOf(PersonKey.OWNER), Coordinates.aboutRecord(record, sameName).persons)
        assertEquals(PersonKey(ivan), Coordinates.speakerOf(record, sameName))
        assertNull(MirrorFilter.shown(record, Coordinates.Address.AGENT, ownerKey = ivan))
        val uncertain = record.copy(addressRing = "TO_AGENT")
        assertTrue(Coordinates.aboutRecord(uncertain, ivan).unclear)
        val confirmed = uncertain.copy(confirmationMessageId = 9)
        assertEquals(setOf(PersonKey.AGENT), Clouds.fromRecord(confirmed, ivan).about)
        assertEquals(sameName, confirmed.replyTo)
        assertEquals(setOf(PersonKey.AGENT), Clouds.fromRecord(uncertain.copy(replyTo = PersonKey.AGENT.id), ivan).about)
        assertEquals(setOf(PersonKey.AGENT), Clouds.fromRecord(uncertain.copy(place = "DIRECT", replyTo = null), null).about)
        for (ring in listOf("DOUBTFUL", "GENERAL", "ABOUT_AGENT", "TO_AGENT", null)) {
            val old = record.copy(replyTo = null, messageId = null, addressRing = ring)
            assertTrue(Coordinates.aboutRecord(old, ivan).unclear)
            assertTrue(Clouds.fromRecord(old, ivan).about.isEmpty())
        }
    }

    // --- Кто сказал, кому, о ком ---

    @Test
    fun `кто сказал — по source`() {
        assertEquals(PersonKey.OWNER, Coordinates.speakerOf(owner))
        assertEquals(PersonKey.AGENT, Coordinates.speakerOf(agent))
        assertNull(Coordinates.speakerOf(ocr))
    }

    @Test
    fun `на экране владелец говорит агенту, агент владельцу`() {
        assertEquals(PersonKey.AGENT, Coordinates.addresseeOf(PersonKey.OWNER))
        assertEquals(PersonKey.OWNER, Coordinates.addresseeOf(PersonKey.AGENT))
    }

    @Test
    fun `смешанная запись владельца — о владельце и об агенте`() {
        val about = Coordinates.aboutRecord(Sticker(content = "Работаю над твоей памятью", source = owner), null)
        assertEquals(setOf(PersonKey.OWNER, PersonKey.AGENT), about.persons)
        assertEquals("владелец → владелец+агент", Coordinates.mark(PersonKey.OWNER, about))
    }

    @Test
    fun `запись владельца со вторым лицом — только об агенте`() {
        val about = Coordinates.aboutRecord(Sticker(content = "Будет тебе новый опыт, не волнуйся", source = owner), null)
        assertEquals(setOf(PersonKey.AGENT), about.persons)
    }

    @Test
    fun `вывод агента с я — об агенте`() {
        val about = Coordinates.aboutRecord(Sticker(content = "Я думаю, что радуга красивая", source = agent), null)
        assertEquals(setOf(PersonKey.AGENT), about.persons)
    }

    @Test
    fun `распознанное с картинки — не ясно, даже с я`() {
        val about = Coordinates.aboutRecord(Sticker(content = "Я люблю чай", source = ocr), null)
        assertTrue(about.unclear)
        assertTrue(about.persons.isEmpty())
    }

    @Test
    fun `безличная запись — о мире`() {
        val about = Coordinates.aboutRecord(Sticker(content = "Вода кипит при ста градусах", source = owner), null)
        assertTrue(about.aboutWorld)
        assertEquals("владелец → о мире", Coordinates.mark(PersonKey.OWNER, about))
    }

    // --- Время хода ---

    @Test
    fun `записанное время хода — как есть`() {
        val t = Coordinates.turnTime(100L, "вопрос", 500L) { 50L }
        assertEquals(Coordinates.TurnTime(100L, TimeSource.RECORDED), t)
    }

    @Test
    fun `старый ход — по записи памяти с тем же текстом`() {
        val t = Coordinates.turnTime(null, "Люблю чай", 500L) { if (it == "Люблю чай") 70L else null }
        assertEquals(Coordinates.TurnTime(70L, TimeSource.FROM_MEMORY), t)
    }

    @Test
    fun `старый ход без записи — не позже закрытия`() {
        val t = Coordinates.turnTime(null, "Люблю чай", 500L) { null }
        assertEquals(Coordinates.TurnTime(500L, TimeSource.NOT_LATER_THAN_CLOSE), t)
    }

    @Test
    fun `ход агента первым в открытой ленте — время неизвестно`() {
        val t = Coordinates.turnTime(null, "", null) { 1L }
        assertEquals(Coordinates.TurnTime(null, TimeSource.UNKNOWN), t)
    }

    // --- Адрес вопроса ---

    @Test
    fun `вопрос со вторым лицом — к агенту`() {
        assertEquals(Address.AGENT, Coordinates.questionAddress("Что нового у тебя за этот день?"))
    }

    @Test
    fun `вопрос с первым лицом — о владельце`() {
        assertEquals(Address.OWNER, Coordinates.questionAddress("Как меня зовут?"))
    }

    @Test
    fun `оба лица — оба`() {
        assertEquals(Address.BOTH, Coordinates.questionAddress("Что мы с тобой обсуждали?"))
        assertEquals(Address.BOTH, Coordinates.questionAddress("Ты помнишь, что я говорил?"))
    }

    // --- Оборот темы: «обо мне», «о тебе», «о нас» ---
    //
    // Глагол на -ешь в таком вопросе — рамка (кого спрашивают), а не тема.
    // Прежде «Что знаешь обо мне?» читался «оба», и на него приходили слова
    // владельца об агенте, занимая места фактов о владельце.

    @Test
    fun `обо мне — владелец, даже с глаголом второго лица`() {
        assertEquals(Address.OWNER, Coordinates.questionAddress("Что знаешь обо мне?"))
        assertEquals(Address.OWNER, Coordinates.questionAddress("Что ты помнишь про меня?"))
        assertEquals(Address.OWNER, Coordinates.questionAddress("Что думаешь о моей работе?"))
    }

    @Test
    fun `о тебе — агент, даже с первым лицом`() {
        assertEquals(Address.AGENT, Coordinates.questionAddress("Что я говорил о тебе?"))
        assertEquals(Address.AGENT, Coordinates.questionAddress("Расскажи про тебя"))
    }

    @Test
    fun `о нас или оба оборота — оба`() {
        assertEquals(Address.BOTH, Coordinates.questionAddress("Что знаешь о нас?"))
        assertEquals(Address.BOTH, Coordinates.questionAddress("Что помнишь обо мне и о тебе?"))
        assertEquals(Address.BOTH, Coordinates.questionAddress("Что знаешь о наших планах?"))
    }

    @Test
    fun `без оборота темы правило прежнее`() {
        assertEquals(Address.AGENT, Coordinates.questionAddress("Что нового у тебя?"))
        assertEquals(Address.OWNER, Coordinates.questionAddress("Как меня зовут?"))
        assertEquals(Address.AGENT, Coordinates.questionAddress("Что знаешь о себе?"))
        assertEquals(Address.AGENT, Coordinates.questionAddress("А про чай?"))
    }

    // --- Адрес последнего хода ленты — для прибора ---

    @Test
    fun `адрес последнего хода считается с его прошлыми вопросами`() {
        val history = listOf("Как меня зовут?" to 0L, "А про чай?" to 30_000L)
        assertEquals(Address.OWNER, Coordinates.lastRibbonAddress(history, 60_000L))
    }

    @Test
    fun `ход агента первым в конце ленты пропускается`() {
        val history = listOf("Что знаешь обо мне?" to 0L, "" to 30_000L)
        assertEquals(Address.OWNER, Coordinates.lastRibbonAddress(history, 60_000L))
    }

    @Test
    fun `нет хода с вопросом — адреса нет`() {
        assertNull(Coordinates.lastRibbonAddress(emptyList(), 0L))
        assertNull(Coordinates.lastRibbonAddress(listOf("" to 0L), 0L))
    }

    @Test
    fun `просьба без лица — адрес не определён`() {
        assertEquals(Address.UNDEFINED, Coordinates.questionAddress("Назови цвета радуги"))
    }

    @Test
    fun `вопрос без лица на экране — к агенту`() {
        assertEquals(Address.AGENT, Coordinates.questionAddress("Что снилось?"))
    }

    @Test
    fun `продолжение наследует адрес прошлого вопроса эпизода`() {
        assertEquals(Address.OWNER, Coordinates.questionAddress("А про чай?", previous = Address.OWNER))
    }

    @Test
    fun `прошлый вопрос без адреса не наследуется`() {
        assertEquals(Address.AGENT, Coordinates.questionAddress("А про чай?", previous = Address.UNDEFINED))
    }

    @Test
    fun `в группе вопрос без лица — не определён`() {
        assertEquals(Address.UNDEFINED, Coordinates.questionAddress("Что снилось?", place = Place.GROUP))
    }

    @Test
    fun `объявленная цена — безличный вопрос о мире получает адрес агент`() {
        // Прошлый вопрос о мире тоже получил «агент» по тому же правилу.
        val first = Coordinates.questionAddress("Сколько цветов у радуги?")
        assertEquals(Address.AGENT, first)
        assertEquals(Address.AGENT, Coordinates.questionAddress("А у спектра?", previous = first))
    }

    // --- Стыковочный узел ---

    @Test
    fun `ключи владельца и агента различны и не имена`() {
        assertFalse(PersonKey.OWNER == PersonKey.AGENT)
        assertEquals(Place.SCREEN, Place.values().first())
    }
}

class AddressInRibbonTest {

    /** Таблица глаголов — как на телефоне (см. TestVerbs). */
    @Before
    fun verbs() = TestVerbs.install()

    private val hour = Episodes.EPISODE_SILENCE_MS

    @Test
    fun `продолжение наследует адрес в том же эпизоде`() {
        val history = listOf("Как меня зовут?" to 0L)
        assertEquals(Address.OWNER, Coordinates.addressInRibbon(history, "А про чай?", 60_000L))
    }

    @Test
    fun `после часа тишины продолжение не наследует`() {
        val history = listOf("Как меня зовут?" to 0L)
        assertEquals(Address.AGENT, Coordinates.addressInRibbon(history, "А про чай?", hour + 1))
    }

    @Test
    fun `ход агента первым пропускается`() {
        val history = listOf("Как меня зовут?" to 0L, "" to 30_000L)
        assertEquals(Address.OWNER, Coordinates.addressInRibbon(history, "А про чай?", 60_000L))
    }

    @Test
    fun `пустая лента — правило без лица`() {
        assertEquals(Address.AGENT, Coordinates.addressInRibbon(emptyList(), "Что снилось?", 0L))
    }

    // Порог тишины — параметр (gate.ChatFeed.CONVERSATION_SILENCE_MS): разговор
    // чата живёт дольше часового эпизода, и наследование адреса живёт с ним,
    // а не обрывается раньше самого разговора.

    @Test
    fun `с порогом разговора чата пауза в пару часов адрес не обрывает`() {
        val history = listOf("Как меня зовут?" to 0L)
        val threeHours = 3 * hour
        assertEquals(
            Address.OWNER,
            Coordinates.addressInRibbon(history, "А про чай?", threeHours - 1, silenceMs = threeHours),
        )
    }

    @Test
    fun `пауза дольше порога разговора адрес обрывает и с ним`() {
        val history = listOf("Как меня зовут?" to 0L)
        assertEquals(
            Address.AGENT,
            Coordinates.addressInRibbon(history, "А про чай?", 3 * hour + 1, silenceMs = 3 * hour),
        )
    }
}
