package com.uroboros.memory.dream

import com.uroboros.memory.RiskTrigger
import com.uroboros.memory.Sticker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Выводы из снов ([Conclusion]): разбор ответа, проверка слов, выбор снов на
 * ночь, строки итога и подпись показа; слова раздела ([ConclusionView]).
 * Проверки на молчание стоят рядом со срабатыванием: лишний принятый вывод
 * разрядил бы пружину любопытства без основания.
 *
 * Чего эти тесты НЕ проверяют: что модель на деле даст фразу, что строки дойдут
 * до базы и что шаг стоит в ночи после зеркала. Это проводка (ConclusionStep,
 * AgentService, MainActivity), её проверяет владелец на телефоне.
 */
class ConclusionTest {

    private val cat = "Кошка спит на диване"
    private val rain = "Дождь идёт весь день"

    // ---- Разбор ----

    private fun text(answer: String) = (Conclusion.parse(answer) as Conclusion.Parsed.Text).text
    private fun refused(answer: String) = Conclusion.parse(answer) as Conclusion.Parsed.Refused

    @Test
    fun `берётся первая непустая строка`() {
        assertEquals("кот спит, пока идёт дождь", text("\n  кот спит, пока идёт дождь\nпояснение"))
    }

    @Test
    fun `кавычки по краям снимаются`() {
        assertEquals("кот спит, пока идёт дождь", text("«кот спит, пока идёт дождь»"))
        assertEquals("кот спит", text("\"кот спит\""))
    }

    @Test
    fun `ведущее «Я подумал, что» снимается, с запятой и без, в любом регистре`() {
        assertEquals("кот спит", text("Я подумал, что кот спит."))
        assertEquals("кот спит", text("я подумала что кот спит"))
        assertEquals("кот спит", text("«Я ПОДУМАЛ, ЧТО кот спит»"))
    }

    @Test
    fun `точка в конце снимается`() {
        assertEquals("кот спит", text("кот спит."))
    }

    @Test
    fun `пустой ответ — отказ, первая строка как есть`() {
        val got = refused("  \n ")
        assertEquals("", got.raw)
        assertEquals("модель не дала вывода", got.reason)
        assertEquals("модель не дала вывода", refused("«Я подумал, что.»").reason)
    }

    @Test
    fun `длиннее объявленных слов — отказ`() {
        val long = (1..Conclusion.MAX_WORDS + 1).joinToString(" ") { "кот" }
        val got = refused(long)
        assertEquals(long, got.raw)
        assertEquals("вывод длиннее ${Conclusion.MAX_WORDS} слов", got.reason)
        text((1..Conclusion.MAX_WORDS).joinToString(" ") { "кот" })
    }

    @Test
    fun `длиннее объявленных знаков — отказ`() {
        val long = "а".repeat(Conclusion.MAX_CHARS + 1)
        assertEquals("вывод длиннее ${Conclusion.MAX_CHARS} знаков", refused(long).reason)
    }

    // ---- Проверка ----

    @Test
    fun `вывод из слов записей проходит`() {
        assertNull(Conclusion.check("кошка спит весь день", listOf(cat, rain)))
    }

    @Test
    fun `свои слова в меру проходят — сон и связывает записи без общих слов`() {
        assertNull(Conclusion.check("кошка мокнет под дождём", listOf(cat, rain)))
    }

    @Test
    fun `слова одной записи — отказ, вывод ничего не связывает`() {
        assertEquals(
            "вывод держится за слова одной записи сна",
            Conclusion.check("кошка спит на диване", listOf(cat, rain)),
        )
        assertEquals(
            "своих слов мало, но опора одна — всё равно отказ",
            "вывод держится за слова одной записи сна",
            Conclusion.check("кошка боится грозы", listOf(cat, rain)),
        )
    }

    @Test
    fun `своих основ больше объявленного — отказ, лишние названы`() {
        val own = "боится грозы, грома, молнии"
        val stems = RiskTrigger.significantStems(own)
        assertTrue("заготовка теста: своих основ больше границы — $stems", stems.size > Conclusion.MAX_OWN_STEMS)
        val reason = Conclusion.check("кошка под дождём $own", listOf(cat, rain))!!
        assertTrue(reason, reason.startsWith("своих основ ${stems.size} — больше ${Conclusion.MAX_OWN_STEMS}: "))
        for (stem in stems) assertTrue(reason, reason.contains("«$stem»"))
        assertFalse(reason, reason.contains("«${RiskTrigger.significantStems("кошка").single()}»"))
    }

    @Test
    fun `прежний отказ по старому правилу проходит перепроверку новым`() {
        // Ответ со словом, которого нет в записях, старая проверка («все слова
        // из записей») отбрасывала. Новая пропускает — и перепроверка без
        // модели это находит.
        val old = row(false, "кошка мокнет под дождём", "основ «мокн» нет в записях сна")
        val r = Conclusion.recheck(listOf(old), emptySet(), mapOf(dream.recordIds to listOf(cat, rain)), 99L)
        assertEquals(listOf("кошка мокнет под дождём"), r.passed.map { it.text })
    }

    @Test
    fun `связующие слова не считаются лишними`() {
        assertNull(Conclusion.check("кошка и дождь связаны", listOf(cat, rain)))
        assertNull(Conclusion.check("общее: кошка и дождь вместе", listOf(cat, rain)))
    }

    @Test
    fun `слово подсказки «фразы» не считается лишним`() {
        assertNull(Conclusion.check("обе фразы про кошку и дождь", listOf(cat, rain)))
        assertNull(Conclusion.check("эти фразы связаны: кошка спит, дождь идёт", listOf(cat, rain)))
    }

    @Test
    fun `одни связующие слова — отказ`() {
        assertEquals("в выводе нет слов записей", Conclusion.check("записи связаны вместе", listOf(cat, rain)))
        assertEquals("в выводе нет слов записей", Conclusion.check("и так", listOf(cat, rain)))
    }

    @Test
    fun `запрос — записи в ёлочках, каждая с новой строки, по порядку`() {
        assertEquals("«$cat»\n«$rain»", Conclusion.request(listOf(" $cat ", rain)))
    }

    // ---- Выбор снов ----

    private fun leader(nightAt: Long, ids: String, contribution: Int = 3) = CuriosityPressure.Leader(
        brief = CuriosityPressure.Brief(DreamWeaver.Kind.TIME.name, listOf(cat)),
        contribution = contribution,
        dream = Dream(nightAt = nightAt, recordIds = ids, kind = DreamWeaver.Kind.TIME.name),
        records = listOf(Sticker(id = 1, content = cat), Sticker(id = 2, content = rain)),
    )

    @Test fun unsupportedDreamsDoNotOccupyTheNightOrCountAsAnswers() {
        val bad = leader(1, "1,2").copy(records = listOf(
            Sticker(id = 1, content = cat), Sticker(id = 2, content = "Запись. Связь. Вместе.")))
        val empty = leader(2, "3,4").copy(records = emptyList())
        val usable = leader(3, "5,6")
        assertTrue(Conclusion.pick(listOf(bad, empty), emptySet()) is Conclusion.Pick.Silent)
        val chosen = Conclusion.pick(listOf(bad, empty, usable), emptySet()) as Conclusion.Pick.Dreams
        assertEquals(2, chosen.unsupported)
        assertEquals(listOf(usable), chosen.dreams)
        assertTrue(Conclusion.check(cat, bad.records.map { it.content }) != null)
    }

    @Test
    fun `давление ноль — не делаю, связывать нечего`() {
        assertEquals(
            Conclusion.Pick.Silent("давление любопытства ноль — связывать нечего"),
            Conclusion.pick(emptyList(), emptySet()),
        )
    }

    @Test
    fun `ряд пуст, а давление есть — оно от ответов о спрошенных снах`() {
        assertEquals(
            Conclusion.Pick.Silent("давление только от ответов о спрошенных снах — связывать нечего"),
            Conclusion.pick(emptyList(), emptySet(), pressure = 2),
        )
    }

    @Test
    fun `давление не мешает выбору, когда ряд не пуст`() {
        val ranked = listOf(leader(1, "1,2"))
        val got = Conclusion.pick(ranked, emptySet(), pressure = 7) as Conclusion.Pick.Dreams
        assertEquals(ranked, got.dreams)
    }

    @Test
    fun `не больше объявленного числа снов, начиная с лидера`() {
        val ranked = (1..5).map { leader(it.toLong(), "1,$it") }
        val got = Conclusion.pick(ranked, emptySet()) as Conclusion.Pick.Dreams
        assertEquals(ranked.take(Conclusion.MAX_PER_NIGHT), got.dreams)
    }

    @Test
    fun `пробовавшиеся сны пропускаются`() {
        val ranked = (1..4).map { leader(it.toLong(), "1,$it") }
        val tried = setOf(ConclusionKey(1, "1,1"), ConclusionKey(3, "1,3"))
        val got = Conclusion.pick(ranked, tried) as Conclusion.Pick.Dreams
        assertEquals(listOf(ranked[1], ranked[3]), got.dreams)
    }

    @Test
    fun `те же записи в другую ночь — уже пробовались`() {
        val ranked = listOf(leader(5, "1,2"), leader(5, "1,3"))
        val got = Conclusion.pick(ranked, setOf(ConclusionKey(1, "1,2"))) as Conclusion.Pick.Dreams
        assertEquals(listOf(ranked[1]), got.dreams)
    }

    @Test
    fun `те же записи в другом порядке — другой набор`() {
        val ranked = listOf(leader(5, "2,1"))
        val got = Conclusion.pick(ranked, setOf(ConclusionKey(1, "1,2"))) as Conclusion.Pick.Dreams
        assertEquals(ranked, got.dreams)
    }

    @Test
    fun `все пробовались — своя причина`() {
        val ranked = listOf(leader(1, "1,2"))
        assertEquals(
            Conclusion.Pick.Silent("все сны, дающие давление, уже пробовались"),
            Conclusion.pick(ranked, setOf(ConclusionKey(1, "1,2"))),
        )
    }

    // ---- Строки итога и показ ----

    @Test
    fun `итог молчания`() {
        assertEquals("Выводы: не делаю — модель не загружена", Conclusion.silentOutcome("Модель не загружена"))
    }

    @Test
    fun `итог без отброшенных`() {
        assertEquals("Выводы: сделано 2, отброшено 0", Conclusion.doneOutcome(2, emptyList()))
    }

    @Test
    fun `итог с отброшенными — причины через точку с запятой, длинные обрезаны`() {
        assertEquals(
            "Выводы: сделано 1, отброшено 2 — в выводе нет слов записей; модель не дала вывода",
            Conclusion.doneOutcome(1, listOf("в выводе нет слов записей", "модель не дала вывода")),
        )
        val long = Conclusion.doneOutcome(0, listOf("х".repeat(Conclusion.OUTCOME_CHARS + 50)))
        assertTrue(long, long.endsWith("…"))
        assertEquals("Выводы: сделано 0, отброшено 1 — ".length + Conclusion.OUTCOME_CHARS + 1, long.length)
    }

    @Test
    fun `остановка на условиях модели — в хвосте итога`() {
        assertEquals(
            "Выводы: сделано 1, отброшено 0 — дальше не делаю: зона критическая",
            Conclusion.doneOutcome(1, emptyList(), "зона критическая"),
        )
    }

    @Test
    fun `подпись показа`() {
        assertEquals("Мне подумалось, что кот спит.", Conclusion.shown("кот спит"))
    }

    // ---- Раздел на экране ----

    private val dream = Dream(nightAt = 5, recordIds = "1,2", kind = DreamWeaver.Kind.TIME.name)

    private fun row(accepted: Boolean, text: String, reason: String? = null) = Conclusion(
        nightAt = 1_789_923_154_023L,
        dreamNightAt = dream.nightAt,
        dreamRecordIds = dream.recordIds,
        text = text,
        accepted = accepted,
        reason = reason,
    )

    private val live = listOf(Sticker(id = 1, content = cat), Sticker(id = 2, content = rain))

    @Test
    fun `принятый и отброшенный показаны со сном под ними`() {
        val shown = ConclusionView.render(
            "Выводы: сделано 1, отброшено 1 — в выводе нет слов записей",
            listOf(
                ConclusionView.Item(row(true, "кот спит весь день"), dream, live),
                ConclusionView.Item(row(false, "записи связаны", "в выводе нет слов записей"), dream, live),
            ),
        )
        val lines = shown.lines()
        assertEquals("ВЫВОДЫ", lines[0])
        assertEquals("Последняя ночь: сделано 1, отброшено 1 — в выводе нет слов записей", lines[1])
        assertEquals("Мысли агента о связи записей сна. Пока никуда не подаются — только здесь.", lines[2])
        assertTrue(shown, shown.contains("Мне подумалось, что кот спит весь день.\n    по времени: $cat → $rain"))
        assertTrue(shown, shown.contains("отброшено: «записи связаны» — в выводе нет слов записей\n    по времени:"))
    }

    @Test
    fun `молчащее звено скрывает текст вывода и сон`() {
        val hidden = listOf(live[0], Sticker(id = 2, content = rain, reviewPending = true))
        val shown = ConclusionView.render(null, listOf(ConclusionView.Item(row(true, "кот спит весь день"), dream, hidden)))
        assertTrue(shown, shown.contains(ConclusionView.SILENT))
        assertFalse(shown, shown.contains("кот спит весь день"))
        assertFalse(shown, shown.contains(rain))

        val gone = ConclusionView.render(null, listOf(ConclusionView.Item(row(true, "кот"), dream, listOf(live[0], null))))
        assertTrue("удалённое звено тоже заставляет молчать", gone.contains(ConclusionView.SILENT))
    }

    @Test
    fun `ночей с выводами не было — сказано, где они делаются`() {
        val shown = ConclusionView.render(null, emptyList())
        assertTrue(shown, shown.contains("ночей с выводами не было"))
        // Где делаются выводы, говорит сам текст показа — здесь закреплено
        // только устройство строки, чтобы подсказка жила в одном месте.
        val meter = ConclusionView.meter(null, 0)
        assertTrue(meter, meter.startsWith("Выводы: последняя ночь — ночей с выводами не было — "))
        assertTrue(meter, meter.endsWith(" · всего сделано 0"))
        assertEquals(
            "Выводы: последняя ночь — не делаю — давление любопытства ноль — связывать нечего · всего сделано 3",
            ConclusionView.meter("Выводы: не делаю — давление любопытства ноль — связывать нечего", 3),
        )
    }

    // ---- Отпечаток и перепроверка без модели ----

    @Test
    fun `без отпечатка загрузки отпечатка ответа нет`() {
        assertNull(Conclusion.askPrint(null))
    }

    @Test
    fun `отпечаток ответа — загрузка и вопрос`() {
        val print = Conclusion.askPrint("модель-и-накладка")!!
        assertTrue(print, print.startsWith("модель-и-накладка|"))
        assertTrue(print, print.endsWith(Conclusion.QUESTION_PRINT))
        assertFalse("другая загрузка — другой отпечаток", print == Conclusion.askPrint("другая"))
    }

    private val both = mapOf(dream.recordIds to listOf(cat, rain))

    @Test
    fun `прежний ответ, прошедший нынешнюю проверку, даёт новую строку с пометкой`() {
        val old = row(false, "кошка спит весь день", "старое правило").copy(id = 7, askPrint = "п1")
        val r = Conclusion.recheck(listOf(old), emptySet(), both, nightAt = 99L)
        assertEquals(1, r.checked)
        val passed = r.passed.single()
        assertTrue(passed.accepted)
        assertTrue(passed.rechecked)
        assertNull(passed.reason)
        assertEquals(0L, passed.id)
        assertEquals(99L, passed.nightAt)
        assertEquals(old.dreamNightAt, passed.dreamNightAt)
        assertEquals("отпечаток — того, кто ответил", "п1", passed.askPrint)
    }

    @Test
    fun `не прошедший перепроверку новой строки не даёт, но сосчитан`() {
        val old = row(false, "кошка боится грозы", "основ нет в записях сна")
        val r = Conclusion.recheck(listOf(old), emptySet(), both, nightAt = 99L)
        assertEquals(1, r.checked)
        assertTrue(r.passed.isEmpty())
    }

    @Test
    fun `пустой ответ модели перепроверку не проходит`() {
        val r = Conclusion.recheck(listOf(row(false, "", "модель не дала вывода")), emptySet(), both, 99L)
        assertEquals(1, r.checked)
        assertTrue(r.passed.isEmpty())
    }

    @Test
    fun `набор с принятым выводом и набор с молчащим звеном не перепроверяются`() {
        val old = row(false, "кошка спит весь день", "старое правило")
        val accepted = Conclusion.recheck(listOf(old), setOf(dream.recordIds), both, 99L)
        assertEquals(0, accepted.checked)
        val silent = Conclusion.recheck(listOf(old), emptySet(), emptyMap(), 99L)
        assertEquals(0, silent.checked)
        assertTrue(silent.passed.isEmpty())
    }

    @Test
    fun `на набор записей — один вывод, повтор того же ответа считается один раз`() {
        val a = row(false, "кошка спит весь день", "старое правило")
        val b = row(false, "дождь идёт весь день", "старое правило")
        val r = Conclusion.recheck(listOf(a, a.copy(id = 2), b), emptySet(), both, 99L)
        assertEquals(listOf("кошка спит весь день"), r.passed.map { it.text })
        assertEquals("второй ответ того же набора уже не нужен", 1, r.checked)
    }

    @Test
    fun `итог с перепроверкой — впереди, и при нуле прошедших тоже`() {
        assertEquals(
            "Выводы: перепроверено без модели 15, прошло 0; не делаю — связывать нечего",
            Conclusion.withRecheck(Conclusion.silentOutcome("связывать нечего"), 15, 0),
        )
        val plain = Conclusion.doneOutcome(1, emptyList())
        assertEquals("перепроверять было нечего — итог как есть", plain, Conclusion.withRecheck(plain, 0, 0))
    }

    @Test
    fun `повторные пробы видны в итоге, без них молчат`() {
        assertEquals("Выводы: сделано 1, отброшено 0 (повторных проб 2)", Conclusion.doneOutcome(1, emptyList(), retried = 2))
        assertFalse(Conclusion.doneOutcome(1, emptyList()).contains("повторных"))
    }

    @Test
    fun `перепроверенный вывод помечен на экране`() {
        val again = row(true, "кошка спит весь день").copy(rechecked = true)
        val shown = ConclusionView.render(null, listOf(ConclusionView.Item(again, dream, live)))
        assertTrue(shown, shown.contains("Мне подумалось, что кошка спит весь день. — ${ConclusionView.RECHECKED}"))
        val fresh = ConclusionView.render(null, listOf(ConclusionView.Item(row(true, "кошка спит весь день"), dream, live)))
        assertFalse(fresh, fresh.contains(ConclusionView.RECHECKED))
    }

    // ---- Сравнение слов по словарю начальных форм ----

    private val rainbow = listOf("Мнемоническое правило помогает запомнить порядок.", "Какие у радуги цвета?")

    @Test
    fun `по словарю формы одного слова совпадают — «радугой» и «радуги»`() {
        val thought = "записи связаны с радугой и мнемоническим правилом"
        assertEquals("вывод держится за слова одной записи сна", Conclusion.check(thought, rainbow))
        assertNull(Conclusion.check(thought, rainbow, dictionary))
    }

    @Test
    fun `словарь не делает опорой пересказ одной записи`() {
        assertEquals(
            "вывод держится за слова одной записи сна",
            Conclusion.check("мнемоническое правило помогает запомнить порядок", rainbow, dictionary),
        )
    }

    @Test
    fun `однокоренные разные слова словарь не сводит — этого он не умеет`() {
        val records = listOf("Я состою в клубе исторического фехтования.", "Твою склонность к юмору я ощущаю.")
        assertEquals(
            "вывод держится за слова одной записи сна",
            Conclusion.check("мы оба любим историю и юмор", records, dictionary),
        )
    }

    @Test
    fun `перепроверка берёт словарь — прежний отказ проходит`() {
        val row = Conclusion(
            nightAt = 1, dreamNightAt = 1, dreamRecordIds = "1,2",
            text = "записи связаны с радугой и мнемоническим правилом", accepted = false, reason = "одна запись",
        )
        val without = Conclusion.recheck(listOf(row), emptySet(), mapOf("1,2" to rainbow), nightAt = 9)
        assertTrue(without.passed.isEmpty())
        val with = Conclusion.recheck(listOf(row), emptySet(), mapOf("1,2" to rainbow), nightAt = 9, dictionary = dictionary)
        assertEquals(1, with.passed.size)
    }

    // ---- Граница мозг/строка ----

    /**
     * Мозг не ссылается на тип строки вывода — ни импортом, ни конструктором,
     * ни именем в сигнатуре. Комментарии и строки сняты, как у прибора
     * (tools/audit, канал C): ссылка в KDoc — не ссылка кода. Случайная
     * «починка» границы сломает этот тест заметно; постоянную держит прибор
     * в CI (audit на каждый PR).
     */
    @Test
    fun `мозг не ссылается на тип строки вывода`() {
        for (name in listOf("Conclusion.kt", "ConclusionStep.kt")) {
            val code = brainCode(name)
            assertFalse("в $name код ссылается на ConclusionRow", code.contains("ConclusionRow"))
        }
    }

    private fun brainCode(name: String): String {
        val candidates = listOf(
            "src/main/java/com/uroboros/memory/dream/$name",
            "app/src/main/java/com/uroboros/memory/dream/$name",
        )
        val source = candidates.map { java.io.File(it) }.firstOrNull { it.isFile }
            ?.readText(Charsets.UTF_8)
            ?: error("не найден исходник $name — запуск из app/ или из корня репозитория")
        return withoutCommentsAndStrings(source)
    }

    /** Срезка комментариев и строк, как у прибора (канал C); остаётся только код. */
    private fun withoutCommentsAndStrings(source: String): String = buildString {
        var i = 0
        var inString = false
        while (i < source.length) {
            val c = source[i]
            val next = source.getOrNull(i + 1)
            when {
                inString -> when {
                    c == '\\' && next != null -> { append("  "); i += 2 }
                    c == '"' -> { append(' '); inString = false; i++ }
                    else -> { append(' '); i++ }
                }
                c == '"' -> { inString = true; append(' '); i++ }
                c == '\'' -> {
                    // Литера-символ: 'a', '\n', '«' — пропускается целиком.
                    val length = (if (next == '\\') 4 else 3).coerceAtMost(source.length - i)
                    append(" ".repeat(length)); i += length
                }
                c == '/' && next == '/' -> while (i < source.length && source[i] != '\n') { append(' '); i++ }
                c == '/' && next == '*' -> {
                    append(' '); i += 2
                    while (i < source.length && !(source[i] == '*' && source.getOrNull(i + 1) == '/')) { append(' '); i++ }
                    i += 2
                }
                else -> { append(c); i++ }
            }
        }
    }

    companion object {
        /** Словарь приложения (`app/src/main/assets/lemma_forms.txt`), один на все тесты. */
        private val dictionary: com.uroboros.memory.nav.LemmaDictionary by lazy {
            val file = listOf("src/main/assets/lemma_forms.txt", "app/src/main/assets/lemma_forms.txt")
                .map { java.io.File(it) }.first { it.exists() }
            file.bufferedReader(Charsets.UTF_8).useLines { com.uroboros.memory.nav.LemmaDictionary.read(it) }
        }
    }
}
