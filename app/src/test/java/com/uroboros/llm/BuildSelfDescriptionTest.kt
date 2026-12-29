package com.uroboros.llm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Строки сборки «о себе».
 *
 * ГЛАВНОЕ ЗДЕСЬ: строка о памяти стоит всегда и первой — без неё модель на
 * ходе без записей говорит о себе «памяти нет»; строка о запрете иероглифов —
 * только при включённом запрете, иначе это ложь о себе.
 *
 * ЧЕГО ФАЙЛ НЕ ДОКАЗЫВАЕТ: что модель этим строкам верит. Это видно только
 * по ответам на устройстве.
 */
class BuildSelfDescriptionTest {
    @Test fun forgeFactsRespectChannelAndCurrentAccess() {
        val fact = BuildSelfDescription.FORGE_LINE
        assertTrue("по графу сборки" in fact && "предложить правку теста" in fact)
        assertTrue(fact in BuildSelfDescription.lines(0))
        assertTrue(fact in BuildSelfDescription.lines(1, telegram = true))
        val group = BuildSelfDescription.ForgePlace.GROUP
        val question = "А что умеет Кузница с проектом на Python?"
        fun hint(place: BuildSelfDescription.ForgePlace, links: Boolean = false) =
            BuildSelfDescription.forgeHint(question, place, links)!!
        assertTrue("не разрешено" in hint(group))
        assertTrue("до четырёх" in hint(group, true))
        assertTrue("не разрешено" in hint(group))
        assertTrue("только в группе" in hint(BuildSelfDescription.ForgePlace.OWNER, true))
        assertTrue("недоступен разбор" in hint(BuildSelfDescription.ForgePlace.DIRECT, true))
        assertTrue("подписи" in hint(BuildSelfDescription.ForgePlace.APP))
        assertTrue("пока недоступен" in hint(group, true))
        assertNull(BuildSelfDescription.forgeHint("С добрым утром", group))
    }


    @Test fun forgeFactsBelongToThisBuildAndNeverReplaceThePassport() {
        val fact = BuildSelfDescription.FORGE_LINE
        val passport = BuildSelfDescription.PassportWall(listOf("Меня зовут Тест."), hasName = true)
        val wall = BuildSelfDescription.compose(BibleSoftWall.TEXT, BuildSelfDescription.lines(0),
            learned = listOf("Опыты"), passport = passport)
        assertTrue("по примерам" in fact && "исправить копию" in fact)
        assertEquals(1, wall.lines().count { it == fact })
        assertTrue(wall.indexOf(passport.lines.single()) < wall.indexOf(fact))
        assertTrue(wall.indexOf(fact) < wall.indexOf("Опыты"))
        assertFalse(BuildSelfDescription.NAME_LATER_LINE in wall)
        assertFalse("Исследованиях" in wall)
    }

    @Test fun forgeScopeTravelsOnlyWithTheRelevantQuestion() {
        val app = BuildSelfDescription.ForgePlace.APP
        val group = BuildSelfDescription.ForgePlace.GROUP
        for (question in listOf("Что ты умеешь в Кузнице?", "What can Forge do?")) {
            val text = BuildSelfDescription.forgeHint(question, app)!!
            assertTrue("контроле" in text && "без запуска файла" in text && "подтверждения" in text)
            assertFalse("Исследованиях" in BuildSelfDescription.forgeHint(question, group)!!)
            assertFalse("Исследованиях" in BuildSelfDescription.forgeHint(question, BuildSelfDescription.ForgePlace.OWNER)!!)
        }
        assertTrue("без запуска" in BuildSelfDescription.forgeHint("Кто занимается компиляцией?", app)!!)
        assertNull(BuildSelfDescription.forgeHint("Что с кодексом законов?", app))
        assertNull(BuildSelfDescription.forgeHint("I forgot the date", app))
    }

    @Test fun telegramInitiativeDependsOnScope() {
        val telegram = BuildSelfDescription.CANNOT_LINE_TELEGRAM
        assertTrue("С разрешения" in telegram && "владельцу" in telegram && "теме группы" in telegram)
        assertTrue("В других личках только отвечаю" in telegram)
        assertFalse(telegram in BuildSelfDescription.lines(0))
    }

    @Test
    fun searchAndDeferredActionsAreDescribedInBothChannels() {
        for (telegram in listOf(false, true)) {
            val lines = BuildSelfDescription.lines(1, telegram)
            assertTrue(BuildSelfDescription.WEB_SEARCH_LINE in lines)
            assertTrue(BuildSelfDescription.DEFERRED_ACTIONS_LINE in lines)
            assertTrue(BuildSelfDescription.WEB_SEARCH_LINE.contains("обновить индекс"))
            assertFalse(lines.any { "Brave Search" in it })
        }
    }

    @Test
    fun `память первой при любом состоянии запрета`() {
        for (state in listOf(-1, 0, 1, 2, 3)) {
            assertEquals(BuildSelfDescription.MEMORY_LINE, BuildSelfDescription.lines(state).first())
        }
    }

    @Test
    fun `запрет иероглифов — только когда включён`() {
        assertTrue(BuildSelfDescription.SCRIPT_BAN_LINE in BuildSelfDescription.lines(1))
        for (state in listOf(-1, 0, 2, 3)) {
            assertFalse(BuildSelfDescription.SCRIPT_BAN_LINE in BuildSelfDescription.lines(state))
        }
    }

    /**
     * Строка о метке называет ту же метку, что ставит сборка реплики: разойдись
     * они — стена объясняла бы метку, которой в реплике нет.
     */
    @Test
    fun `стена объясняет ту метку, что стоит в реплике`() {
        val marked = ConversationJournal.toAgent("x")
        val head = marked.substringBefore("x")
        for (state in listOf(0, 1)) {
            assertTrue(BuildSelfDescription.SYSTEM_NOTE_LINE in BuildSelfDescription.lines(state))
        }
        assertTrue(BuildSelfDescription.SYSTEM_NOTE_LINE, BuildSelfDescription.SYSTEM_NOTE_LINE.contains(head))
    }

    @Test
    fun `о снах стена не обещает разговора`() {
        assertFalse(BuildSelfDescription.DREAMS_LINE.contains("в разговоре"))
    }

    /**
     * Строка о слухе едет только с ботом: приём звука — механизм телеграма
     * (gate.link.GateLink). Без ключа бота строка была бы ложью о себе.
     * Умение названо словами вопроса («слова голосовых я читаю»), не
     * пассивом — разговорная модель пассив в способность не переводит (урок
     * VOICE_LINE, GOLOS_UMEU_2026-12-16.md). Граница про ASR обязана
     * стоять в самой строке: без неё модель обещала бы понять слова и на
     * музыке. Граница кавычек — тоже в самой строке (живое наблюдение
     * 2026-12-15, 22:58: причину молчания движка агент процитировал как
     * слова собеседника): сказанное — только в кавычках, остальное в
     * строке — приборы.
     */
    @Test
    fun `слух едет с телеграмом и называет слова записи`() {
        assertTrue(BuildSelfDescription.HEARING_LINE in BuildSelfDescription.lines(1, telegram = true))
        assertFalse(BuildSelfDescription.HEARING_LINE in BuildSelfDescription.lines(1, telegram = false))
        assertTrue(BuildSelfDescription.HEARING_LINE.contains("Слова голосовых"))
        assertFalse(BuildSelfDescription.HEARING_LINE.contains("не слышу"))
        assertTrue(BuildSelfDescription.HEARING_LINE.contains("когда слышу в них речь"))
        // только кавычки несут речь — граница против «ты и в голосовом
        // говорил», инцидент 2026-12-15
        assertTrue(BuildSelfDescription.HEARING_LINE.contains("в кавычках"))
        assertTrue(BuildSelfDescription.HEARING_LINE.contains("не слова собеседника"))
    }

    @Test
    fun `движок слов назван по имени - услышать не прочитать, whisper из ggml`() {
        // Агент пересказал отказ слов как «нет модели для декодирования» —
        // строка называет движок по имени и файл его весов (SLOVA_MODEL_NAMED).
        assertTrue(BuildSelfDescription.HEARING_LINE.contains("услышать речь и прочитать слова — не одно и то же"))
        assertTrue(BuildSelfDescription.HEARING_LINE.contains("whisper"))
        assertTrue(BuildSelfDescription.HEARING_LINE.contains("ggml-*.bin"))
        assertTrue(BuildSelfDescription.HEARING_LINE.contains("который кладёт владелец"))
        assertFalse(BuildSelfDescription.HEARING_LINE.contains("декод"))
    }

    @Test
    fun `голосовой ответ Telegram называет условие Opus и сохраняет текст`() {
        assertTrue(BuildSelfDescription.TG_VOICE_LINE in BuildSelfDescription.lines(1, telegram = true))
        assertFalse(BuildSelfDescription.TG_VOICE_LINE in BuildSelfDescription.lines(1, telegram = false))
        assertTrue(BuildSelfDescription.TG_VOICE_LINE.contains("На голосовое сообщение отвечаю голосом"))
        assertTrue(BuildSelfDescription.TG_VOICE_LINE.contains("устройство умеет Opus"))
        assertTrue(BuildSelfDescription.TG_VOICE_LINE.contains("владелец включил голосовые ответы"))
        assertTrue(BuildSelfDescription.TG_VOICE_LINE.contains("текст отправляю всегда"))
        val both = BuildSelfDescription.lines(1, telegram = true, voice = true)
        assertTrue(BuildSelfDescription.VOICE_LINE in both)
        assertTrue(BuildSelfDescription.TG_VOICE_LINE in both)
    }

    @Test
    fun `стена — текст человека, за ним строки сборки`() {
        assertEquals("стена\nа\nб", BuildSelfDescription.compose("стена", listOf("а", "б")))
        assertEquals("стена", BuildSelfDescription.compose("стена", emptyList()))
    }

    @Test
    fun `порядок частей — человек, сборка, нажитое`() {
        assertEquals(
            "стена\nа\nб\nнажито",
            BuildSelfDescription.compose("стена", listOf("а", "б"), listOf("нажито")),
        )
    }

    @Test
    fun `пустые части не дают пустых строк`() {
        assertEquals("стена", BuildSelfDescription.compose("стена", emptyList(), emptyList()))
        assertEquals("стена\nб", BuildSelfDescription.compose("стена", emptyList(), listOf("", "б")))
        assertFalse(BuildSelfDescription.compose("стена", listOf("а"), listOf("б")).contains("\n\n"))
    }

    @Test
    fun `разница строк — добавлено`() {
        val d = BuildSelfDescription.diff("стена\nа", "стена\nа\nпроба")
        assertEquals(listOf("проба"), d.added)
        assertEquals(emptyList<String>(), d.removed)
        assertEquals(
            "Стена сменилась на лету перед ходом 3: добавлено «проба»",
            BuildSelfDescription.changeLine(3, "стена\nа", "стена\nа\nпроба"),
        )
    }

    @Test
    fun `разница строк — убрано`() {
        val d = BuildSelfDescription.diff("стена\nа\nпроба", "стена\nа")
        assertEquals(emptyList<String>(), d.added)
        assertEquals(listOf("проба"), d.removed)
        assertEquals(
            "Стена сменилась на лету перед ходом 4: убрано «проба»",
            BuildSelfDescription.changeLine(4, "стена\nа\nпроба", "стена\nа"),
        )
    }

    @Test
    fun `разница строк — ничего`() {
        val d = BuildSelfDescription.diff("стена\nа", "стена\nа")
        assertTrue(d.added.isEmpty() && d.removed.isEmpty())
        assertEquals(
            "Стена сменилась на лету перед ходом 1: строки те же, сменился порядок",
            BuildSelfDescription.changeLine(1, "стена\nа\nб", "стена\nб\nа"),
        )
    }

    @Test
    fun `та же стена ничего не ожидает`() {
        assertNull(BuildSelfDescription.pendingAfter("стена", "стена"))
    }

    @Test
    fun `другая стена ожидает`() {
        assertEquals("стена\nпроба", BuildSelfDescription.pendingAfter("стена", "стена\nпроба"))
    }

    @Test
    fun `без стоящей стены ждать нечего — загрузка соберёт сама`() {
        assertNull(BuildSelfDescription.pendingAfter(null, "стена"))
    }

    @Test
    fun `без ключа бота — строк о телеграме нет, запрет прежний`() {
        val lines = BuildSelfDescription.lines(1)
        assertTrue(BuildSelfDescription.CANNOT_LINE in lines)
        assertFalse(BuildSelfDescription.TELEGRAM_LINE in lines)
        assertFalse(BuildSelfDescription.TELEGRAM_MEMORY_LINE in lines)
        assertFalse(BuildSelfDescription.CANNOT_LINE_TELEGRAM in lines)
    }

    @Test
    fun `с ключом бота — строки о телеграме вместо прежнего запрета`() {
        val lines = BuildSelfDescription.lines(1, telegram = true)
        assertTrue(BuildSelfDescription.TELEGRAM_LINE in lines)
        assertTrue(BuildSelfDescription.TELEGRAM_MEMORY_LINE in lines)
        assertTrue(BuildSelfDescription.CANNOT_LINE_TELEGRAM in lines)
        assertFalse(BuildSelfDescription.CANNOT_LINE in lines)
        // Запрет «писать другим людям» с ботом стал бы ложью о себе.
        assertFalse(lines.any { "писать другим людям" in it })
    }

    /**
     * Строка о голосе едет только с работающим голосом: без него — ложь о
     * себе, «отвечаю вслух», когда агент молчит. Умение названо словами
     * вопроса («умею отвечать голосом»): пассивное «звучат вслух» модель
     * на живом ответе о себе за умение не узнавала. Граница «в приложении»
     * обязана стоять в той же строке: телеграма читает текст, и обещание
     * звучать там было бы чужой правдой.
     */
    @Test
    fun `голос — умение названо, и только при живом голосе`() {
        assertFalse(BuildSelfDescription.VOICE_LINE in BuildSelfDescription.lines(1, voice = false))
        assertTrue(BuildSelfDescription.VOICE_LINE in BuildSelfDescription.lines(1, voice = true))
        // Умение — словами вопроса, граница — в той же строке.
        assertTrue(BuildSelfDescription.VOICE_LINE.contains("умею отвечать голосом"))
        assertTrue(BuildSelfDescription.VOICE_LINE.contains("приложении"))
        // Молчание обоих эшелонов — строка не встанет: голос не готов.
        assertFalse(BuildSelfDescription.VOICE_LINE in BuildSelfDescription.lines(1, telegram = true, voice = false))
    }

    @Test
    fun `право промолчать — в стене всегда, с той меткой, что узнаёт код`() {
        for (telegram in listOf(false, true)) {
            val line = BuildSelfDescription.lines(1, telegram).single { it == BuildSelfDescription.SILENCE_LINE }
            val example = line.substringAfter("«").substringBefore("»")
            assertEquals("причина", Silence.reasonOf(example))
        }
    }

    @Test
    fun `в строке о праве промолчать нет слов о строках — их модель брала в обычные ответы`() {
        assertFalse("строк" in BuildSelfDescription.SILENCE_LINE.lowercase())
        assertTrue("весь мой ответ" in BuildSelfDescription.SILENCE_LINE)
    }

    @Test
    fun `строка «имя появится позже» — буква в букву из стены человека`() {
        assertTrue(BibleSoftWall.TEXT.lines().any { it.trim() == BuildSelfDescription.NAME_LATER_LINE })
    }

    /**
     * Восьмой принцип стены и строка сборки называют одну форму ответа на
     * просьбу о действии — разойтись они не должны, иначе стена говорила бы
     * две разные формы одним голосом.
     */
    @Test
    fun `форма шагов — одна в принципе стены и в строке сборки`() {
        assertTrue("Выполню это так" in BibleSoftWall.TEXT)
        assertTrue("Выполню это так" in BuildSelfDescription.ACTION_LINE)
        for (telegram in listOf(false, true)) {
            assertTrue(BuildSelfDescription.ACTION_LINE in BuildSelfDescription.lines(1, telegram))
        }
    }

    @Test
    fun `имя в паспорте — строки «имя появится позже» нет, паспорт сразу за стеной человека`() {
        val passport = BuildSelfDescription.PassportWall(listOf("Меня зовут Александр. Это имя я выбрал себе сам."), hasName = true)
        val wall = BuildSelfDescription.compose(BibleSoftWall.TEXT, listOf("строка сборки"), listOf("нажитое"), passport = passport)
        assertFalse(wall.contains(BuildSelfDescription.NAME_LATER_LINE))
        val lines = wall.lines()
        assertTrue(lines.indexOf("Меня зовут Александр. Это имя я выбрал себе сам.") < lines.indexOf("строка сборки"))
        assertTrue(lines.indexOf("строка сборки") < lines.indexOf("нажитое"))
    }

    @Test
    fun `без имени в паспорте — стена человека цела`() {
        val passport = BuildSelfDescription.PassportWall(listOf("Иван — мой создатель и хост."), hasName = false)
        val wall = BuildSelfDescription.compose(BibleSoftWall.TEXT, emptyList(), passport = passport)
        assertTrue(wall.contains(BuildSelfDescription.NAME_LATER_LINE))
        assertTrue(wall.contains("Иван — мой создатель и хост."))
        assertEquals(BuildSelfDescription.compose(BibleSoftWall.TEXT, emptyList()), BuildSelfDescription.compose(BibleSoftWall.TEXT, emptyList(), passport = BuildSelfDescription.PassportWall()))
    }

    @Test fun pythonInChatsDoesNotGrantAccess() {
        for (place in BuildSelfDescription.ForgePlace.values()) {
            val answer = BuildSelfDescription.chatForgeHint("А файл .py можно?", place)!!
            if (place == BuildSelfDescription.ForgePlace.DIRECT) {
                assertTrue("недоступен разбор" in answer && ".py" !in answer)
            } else assertTrue(".py" in answer && "без запуска" in answer)
        }
        assertTrue("Python" in BuildSelfDescription.appForgeHint("Как работает песочница?")!!)
    }

    @Test fun sandboxHelpOnlyDescribesAManualCheckInTheApp() {
        val question = "Как работает песочница?"
        val hint = BuildSelfDescription.appForgeHint(question)!!
        assertTrue("До 12 входов" in hint && "Без компиляции" in hint)
        assertTrue("Функция" in hint && "Запуск из чата недоступен" in hint)
        assertNull(BuildSelfDescription.appForgeHint("Погода на завтра"))
        assertFalse("До 12 входов" in BuildSelfDescription.forgeHint(question, BuildSelfDescription.ForgePlace.GROUP)!!)
    }
}
