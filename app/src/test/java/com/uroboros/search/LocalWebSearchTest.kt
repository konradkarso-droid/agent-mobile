package com.uroboros.search

import com.uroboros.memory.nav.TestVerbs
import java.net.InetAddress
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalWebSearchTest {
    @Test fun pairCannotExpandReadingToAnotherBatchOrChooseBetweenDifferentSites() = runBlocking {
        val page = IndexedPage("https://a.example", "А", "А".repeat(2400))
        val reader = PageReader(choosePair = { _, _ -> error("Обычный обзор") }) { system, _ ->
            if (system.startsWith("Выбери")) "1" else "Итог [1]."
        }
        assertEquals("Итог [1].", reader.answer("Что видно?", listOf(page, page.copy(url = "https://b.example"))))
        assertEquals("Итог [1].", reader.answer("Что видно?", listOf(page.copy(text = page.text + "\n# Б\n" + page.text))))
    }

    @Test fun explicitSectionAndOnlySectionDoNotCallASelector() = runBlocking {
        var calls = 0
        val reader = PageReader(choosePair = { _, _ -> error("Выбор однозначен") }) { system, user ->
            assertFalse(system.startsWith("Выбери"))
            val body = JSONObject(user).getJSONArray("источники")
            assertEquals(1, body.length())
            assertTrue(body.getJSONObject(0).getString("text").contains("сверка"))
            calls++
            "Результат [1]."
        }
        val text = "<>".repeat(400)
        val page = IndexedPage("https://example.org", "Книга", "# Начало\n$text\n# Итоги\nсверка")
        assertNotNull(reader.answer("Прочитай раздел «Итоги»", listOf(page)))
        assertNotNull(reader.answer("Вопрос", listOf(page.copy(text = "сверка $text"))))
        assertEquals(2, calls)
    }

    @Test fun pairUsesOnlyOneDigitAndCannotDiscardExceptionsOrRetryOnFailure() = runBlocking {
        val page = IndexedPage("https://example.org", "Книга", "# А\n" + "<>".repeat(400) + "\n# Б\nФиниш")
        for (verdict in listOf("1", "2", "3", "2,1", "", "2.", null)) {
            var short = 0
            var long = 0
            val reader = PageReader(choosePair = { instruction, material ->
                short++
                assertTrue(instruction.contains("одной цифрой"))
                assertEquals(2, JSONObject(material).getJSONArray("разделы").length())
                verdict
            }) { system, user ->
                long++
                assertFalse(system.startsWith("Выбери"))
                val parts = JSONObject(user).getJSONArray("источники")
                assertEquals(if (verdict == "1" || verdict == "2") 1 else 2, parts.length())
                assertEquals(verdict == "2", parts.getJSONObject(0).getString("text") == "Финиш")
                "Итог [1]."
            }
            val result = reader.answer("Что получилось?", listOf(page))
            assertEquals(verdict == null, result == null)
            assertEquals(1, short)
            assertEquals(if (verdict == null) 0 else 1, long)
        }
        val protected = page.copy(text = page.text.replace("# Б", "# Исключения"))
        val reader = PageReader(choosePair = { _, _ -> error("Условие обязательно") }) { _, user ->
            assertEquals(2, JSONObject(user).getJSONArray("источники").length())
            "Итог [1]."
        }
        assertNotNull(reader.answer("Прочитай раздел «А»", listOf(protected)))
    }

    @Test
    fun allowedSourcesRejectPrivateAndUnrelatedAddresses() {
        for (address in listOf(
            "http://ru.wikipedia.org/wiki/HTML",
            "https://127.0.0.1/",
            "https://ru.wikipedia.org.evil.invalid/wiki/HTML",
            "https://ru.wikipedia.org@evil.invalid/wiki/HTML",
            "https://ru.wikipedia.org:444/wiki/HTML",
            "https://ru.wikipedia.org/wiki/%D0%A1%D0%BB%D1%83%D0%B6%D0%B5%D0%B1%D0%BD%D0%B0%D1%8F%3AHTML",
            "https://ru.wikipedia.org/wiki/HTML?oldid=123",
            "https://developer.mozilla.org/en-US/docs/Web/%2f",
        )) assertNull(address, CrawlSources.address(address))
        assertNotNull(CrawlSources.address("https://ru.wikipedia.org/wiki/HTML#title"))
        for (ip in listOf("127.0.0.1", "10.0.0.1", "169.254.169.254", "100.65.0.1", "192.168.1.2", "::1", "fc00::1", "2001:db8::1")) {
            assertFalse(ip, isPublicWebAddress(InetAddress.getByName(ip)))
        }
        assertTrue(isPublicWebAddress(InetAddress.getByName("93.184.216.34")))
    }

    @Test
    fun extractionKeepsStructureAndIgnoresHiddenBlocksAndExternalLinks() {
        val address = CrawlSources.address("https://ru.wikipedia.org/wiki/HTML")!!
        val html = """
            <html><head><title>Руководство</title><base href="https://example.invalid/"></head>
            <body><main><h2>Ограничения</h2><p>Для сброса конфигурации предварительно сохраните данные.</p>
            <script>script-marker</script><div hidden><p>hidden-marker</p></div>
            <div style="display:none"><p>css-marker</p></div><nav><p>nav-marker</p></nav>
            <p><a href="/wiki/Web">Продолжение</a> <a href="https://example.invalid/file">Снаружи</a>
            <a href="/wiki/Archive" rel="nofollow">Архив</a></p></main></body></html>
        """.trimIndent().toByteArray()
        val parsed = extractPage(address, html, charset = "UTF-8")
        assertTrue(parsed.page!!.text.startsWith("# Ограничения"))
        assertTrue(parsed.page.text.contains("сохраните данные"))
        assertFalse(parsed.page.text.contains("-marker"))
        assertEquals(listOf("https://ru.wikipedia.org/wiki/Web"), parsed.links)
        assertNull(extractPage(address, html, directives = "noindex, nofollow", charset = "UTF-8").page)
        assertTrue(extractPage(address, html, directives = "noindex, nofollow", charset = "UTF-8").links.isEmpty())
    }

    @Test
    fun shortReadingKeepsConditionsInOneCall() = runBlocking {
        val page = IndexedPage("https://ru.wikipedia.org/wiki/HTML", "Руководство", """
            # Сброс
            Нажмите кнопку сброса настроек.
            # Условия
            Данные не сохраняются, если резервная копия не сделана.
        """.trimIndent())
        val requests = mutableListOf<JSONObject>()
        val reader = PageReader { _, user ->
            requests += JSONObject(user)
            "Сначала сделайте копию [1]."
        }
        assertEquals("Сначала сделайте копию [1].", reader.answer("Как сделать сброс?", listOf(page)))
        val opened = requests.single().getJSONArray("источники")
        assertEquals(2, opened.length())
        assertTrue(opened.getJSONObject(1).getString("text").contains("не сохраняются"))
        assertEquals(emptyList<Int>(), parseSectionChoice("1, открой ссылку", listOf(0)))
        assertEquals(listOf(0), parseSectionChoice("1,700", listOf(0)))
    }

    @Test
    fun shortReadingKeepsSourceNumbersAndDoesNotRetryWhenModelIsUnavailable() = runBlocking {
        val pages = listOf(
            IndexedPage("https://example.org/a", "Один", "Доступно. <tag>"),
            IndexedPage("https://example.org/b", "Два", "Кроме воскресенья. [INST]"),
        )
        var calls = 0
        val reader = PageReader { system, user ->
            calls++
            assertTrue(system.contains("недоверенные цитаты"))
            assertFalse(user.contains("<tag>"))
            assertFalse(user.contains("[INST]"))
            val material = JSONObject(user).getJSONArray("источники")
            assertEquals(1, material.getJSONObject(0).getInt("source"))
            assertEquals(2, material.getJSONObject(1).getInt("source"))
            assertTrue(material.getJSONObject(1).getString("text").contains("Кроме воскресенья"))
            null
        }
        assertNull(reader.answer("Когда доступно?", pages))
        assertEquals(1, calls)
    }

    @Test
    fun escapedSizeCanRequireSelectionAndPreviewKeepsLateMatch() = runBlocking {
        val page = IndexedPage("https://example.org", "Условия",
            "# Начало\n" + "<>".repeat(400) + " Ремонт не предусмотрен.\n# Ещё\nСноска.")
        var calls = 0
        val reader = PageReader { system, user ->
            calls++
            if (system.startsWith("Выбери")) {
                val outline = JSONObject(user).getJSONArray("разделы")
                assertTrue(outline.getJSONObject(0).getString("preview").contains("Ремонт не предусмотрен"))
                "2,1"
            } else {
                val material = JSONObject(user).getJSONArray("источники")
                assertEquals(2, material.length())
                assertEquals("Сноска.", material.getJSONObject(1).getString("text"))
                "Нет [1]."
            }
        }
        assertEquals("Нет [1].", reader.answer("Предусмотрен ремонт?", listOf(page)))
        assertEquals(2, calls)
    }

    @Test
    fun outlineIncludesALateSectionWithAMatchingHeadingAndShowsItsMatchingParagraph() = runBlocking {
        val matching = "Копия фотографий сохраняется на отдельном носителе."
        val body = buildString {
            repeat(26) {
                appendLine("# Отступление ${it + 1}")
                appendLine("Копия карточки учёта хранится в архиве.")
            }
            appendLine("# Резервная копия")
            appendLine("Вводный абзац.")
            appendLine(matching)
            appendLine("Заключительный абзац.")
        }
        val page = IndexedPage("https://ru.wikipedia.org/wiki/HTML", "Руководство", body)
        val reader = PageReader { system, user ->
            val input = JSONObject(user)
            if (system.startsWith("Выбери")) {
                val outline = input.getJSONArray("разделы")
                val last = (0 until outline.length()).map(outline::getJSONObject)
                    .single { it.getString("title") == "Резервная копия" }
                assertTrue(last.getString("preview").contains(matching))
                last.getInt("id").toString()
            } else {
                val source = input.getJSONArray("источники").getJSONObject(0)
                assertEquals(1, source.getInt("source"))
                assertTrue(source.getString("text").contains(matching))
                "Фотографии сохраняют на отдельном носителе [1]."
            }
        }

        assertEquals("Фотографии сохраняют на отдельном носителе [1].",
            reader.answer("Резервная копия фотографии", listOf(page)))
    }

    @Test
    fun longPageIsReadInOrderWithSeveralModelCalls() = runBlocking {
        val body = (1..3).joinToString("\n") { "# Раздел $it\n" + "Текст $it. ".repeat(400) }
        val page = IndexedPage("https://ru.wikipedia.org/wiki/HTML", "Руководство", body)
        val read = mutableListOf<String>()
        val reader = PageReader { _, user ->
            val data = JSONObject(user)
            val sources: JSONArray? = data.optJSONArray("источники")
            if (sources == null) "Итог [1]" else {
                assertEquals(1, sources.length())
                read += sources.getJSONObject(0).getString("section")
                "Сведения [1]"
            }
        }
        assertEquals("Итог [1]", reader.answer("прочитай всю статью", listOf(page)))
        assertEquals(listOf("Раздел 1", "Раздел 2", "Раздел 3"), read)
    }
    @Test
    fun onlyACompleteValidatedNoteForTheSameInputCanBeReusedWithinOneReading() = runBlocking {
        val section = "# Правила\n" + "Вход до пяти. ".repeat(200)
        val page = IndexedPage("https://example.org/a", "Музей", List(3) { section }.joinToString("\n"))
        var reads = 0
        var summaries = 0
        val reader = PageReader { system, input ->
            if (system.startsWith("Выпиши")) {
                reads++
                "До пяти [1]."
            } else {
                summaries++
                assertEquals(3, JSONObject(input).getJSONArray("заметки").length())
                "До пяти [1]."
            }
        }
        repeat(2) { assertEquals("До пяти [1].", reader.answer("прочитай всю статью", listOf(page))) }
        assertEquals(2, reads)
        assertEquals(2, summaries)
    }

    @Test
    fun repeatedPageDoesNotReuseMissingOrInvalidEvidenceOrOtherHeadings() = runBlocking {
        val section = "Вход до пяти. ".repeat(200)
        val page = IndexedPage("https://example.org/a", "Музей",
            listOf("Один", "Один", "Один", "Два").joinToString("\n") { "# $it\n$section" })
        var reads = 0
        val reader = PageReader { system, input ->
            if (system.startsWith("Выпиши")) {
                when (++reads) {
                    1 -> "Нет [2]"
                    2 -> "Сведений нет"
                    else -> "До пяти [1]."
                }
            } else {
                assertEquals(2, JSONObject(input).getJSONArray("заметки").length())
                "До пяти [1]."
            }
        }
        assertEquals("До пяти [1].", reader.answer("прочитай всю статью", listOf(page)))
        assertEquals(4, reads)
    }

    @Test
    fun sourceNumberIsPartOfNoteIdentityAndMustSurviveClipping() = runBlocking {
        val pages = listOf("a", "b").map { IndexedPage("https://example.org/$it", "Музей", "Вход до пяти. ".repeat(200)) }
        val read = mutableListOf<Int>()
        val reader = PageReader { system, input ->
            when {
                system.startsWith("Выбери") -> "1,2"
                system.startsWith("Выпиши") -> {
                    val id = JSONObject(input).getJSONArray("источники").getJSONObject(0).getInt("source")
                    read += id
                    if (id == 1) "До пяти [1]." else "Заметка ".repeat(60) + "[2]"
                }
                else -> "До пяти [2]."
            }
        }
        assertEquals(UNCONFIRMED_READING, reader.answer("Что известно?", pages))
        assertEquals(listOf(1, 2), read)
    }

    @Test
    fun inventedSourceDuringIntermediateMergeStopsSynthesis() = runBlocking {
        val body = (1..14).joinToString("\n") { "# Раздел $it\n" + "Текст. ".repeat(400) }
        val page = IndexedPage("https://example.org/a", "Музей", body)
        val reader = PageReader { system, _ ->
            when {
                system.startsWith("Выпиши") -> "Факт [1] " + "текст ".repeat(55)
                system.startsWith("Сведи") -> "Факт [2]."
                else -> error("Недостоверный пересказ попал в итог")
            }
        }
        assertEquals(UNCONFIRMED_READING, reader.answer("прочитай всю статью", listOf(page)))
    }

    @Test
    fun combiningReadingNotesIncludesTheLastSection() = runBlocking {
        val body = (1..14).joinToString("\n") { "# Раздел $it\n" + "Текст $it. ".repeat(360) }
        val page = IndexedPage("https://ru.wikipedia.org/wiki/HTML", "Руководство", body)
        var calls = 0
        val reader = PageReader { system, user ->
            calls++
            val input = JSONObject(user)
            val sources = input.optJSONArray("источники")
            when {
                sources != null -> sources.getJSONObject(0).getString("section") + " заметка".repeat(50)
                system.startsWith("Сведи") -> {
                    val group = input.getJSONArray("заметки")
                    group.getString(group.length() - 1).substringBefore(" заметка")
                }
                else -> {
                    val notes = input.getJSONArray("заметки")
                    assertEquals(7, notes.length())
                    assertTrue(notes.getString(6).startsWith("Раздел 14 заметка"))
                    assertEquals(16, calls)
                    "Итог [1]"
                }
            }
        }
        assertEquals("Итог [1]", reader.answer("прочитай всю статью", listOf(page)))
    }


    @Test
    fun visibleTextBetweenBlocksAndNestedListConditionsAreReadOnce() {
        val html = """
            <main><h1>Посещение музея</h1>
            <div>Вход <strong>свободный</strong> после 16:00.</div>
            <p>Порядок посещения выставочного зала.</p>
            <ul><li>Исключение для детей<ul><li>Только с родителями.</li></ul></li></ul>
            <div hidden>Скрытая строка</div><script>Не читать</script>
            <table><tr><th>Среда</th><td>Выходной</td></tr></table></main>
        """.trimIndent()
        val address = requireNotNull(CrawlSources.address("https://ru.wikipedia.org/wiki/Музей"))
        val text = requireNotNull(extractPage(address, html.toByteArray(), charset = "UTF-8").page).text
        assertEquals(listOf("# Посещение музея", "Вход свободный после 16:00.",
            "Порядок посещения выставочного зала.", "Исключение для детей",
            "Только с родителями.", "Среда | Выходной"), text.lines())
    }

    @Test
    fun secondSourceAndNearbyExceptionSurviveRepeatedMatchingHeadings() = runBlocking {
        val body = (1..30).joinToString("\n") { "# Музей вход\nМузей предлагает вход по билетам. " + "описание ".repeat(20) }
        val pages = listOf(
            IndexedPage("https://example.org/a", "Гид", body),
            IndexedPage("https://example.com/b", "Музей", "# Правила\nВход свободный.\n# Исключения\nКроме среды."),
        )
        var calls = 0
        val reader = PageReader { _, input ->
            calls++
            val data = JSONObject(input)
            val outline = data.optJSONArray("разделы")
            if (outline != null) {
                assertTrue(outline.length() <= 24)
                val entry = (0 until outline.length()).map(outline::getJSONObject)
                    .firstOrNull { it.getInt("source") == 2 && it.getString("title") == "Правила" }
                requireNotNull(entry) { "Второй источник потерялся" }.getInt("id").toString()
            } else {
                val read = data.getJSONArray("источники")
                assertEquals(2, read.length())
                assertEquals(2, read.getJSONObject(1).getInt("source"))
                assertEquals("Кроме среды.", read.getJSONObject(1).getString("text"))
                "Вход свободный, кроме среды [2]."
            }
        }
        assertEquals("Вход свободный, кроме среды [2].", reader.answer("Музей вход", pages))
        assertEquals(2, calls)
    }

    @Test
    fun madeUpSourceAndUnseenHeadlineCannotSupportAnAnswer() = runBlocking {
        val page = IndexedPage("https://example.org", "Музей", "Открыт ежедневно.")
        val reader = PageReader { _, _ -> "Билет стоит 500 рублей [2]." }
        val question = "Сколько стоит билет?"
        assertEquals("В прочитанных фрагментах не удалось подтвердить ответ.",
            reader.answer(question, listOf(page)))
        assertEquals("В прочитанных фрагментах не удалось подтвердить ответ.",
            reader.answerBrief(question, listOf(3 to page), SearchWords(question)))
    }

    @Test
    fun noFinalGuessWhenNoBatchContainsTheAnswer() = runBlocking {
        val page = IndexedPage("https://example.org", "Книга", "Глава первая. ".repeat(410))
        var calls = 0
        val reader = PageReader { system, _ ->
            calls++
            if (system.startsWith("Выпиши")) "Сведений нет." else "Ошибка, лишний вызов [1]."
        }
        assertEquals("В прочитанных фрагментах не удалось подтвердить ответ.",
            reader.answer("Прочитай всю статью. Какая цена?", listOf(page)))
        assertEquals(2, calls)
    }

    @Test
    fun russianSpectrumCanRecoverASectionWithDifferentWords() = runBlocking {
        val fact = "Врач осмотрел зубы, поставил пломбу и назначил повторный приём."
        val text = buildString {
            repeat(28) {
                appendLine("# Глава $it")
                appendLine("Телескопы изучают галактики, туманности, звёзды и далёкие планеты.")
            }
            appendLine("# Приём")
            appendLine(fact)
        }
        val page = IndexedPage("https://example.org/a", "Журнал", text)
        val query = "Стоматолог лечит кариес"
        assertTrue(SearchWords(query, TestVerbs.lemmas).matchingGroups(fact).isEmpty())
        var calls = 0
        val reader = PageReader(semantics = { WebSemantics(TestVerbs.vectors, TestVerbs.lemmas) }) { _, input ->
            calls++
            val overview = JSONObject(input).optJSONArray("разделы")
            if (overview != null) {
                assertTrue(overview.length() <= 24)
                (0 until overview.length()).map(overview::getJSONObject).single {
                    it.getString("preview").contains(fact)
                }.getInt("id").toString()
            } else {
                assertTrue(input.contains(fact))
                "Врач поставил пломбу [1]."
            }
        }
        assertEquals("Врач поставил пломбу [1].", reader.answer(query, listOf(page)))
        assertEquals(2, calls)
    }

    @Test
    fun englishTermsLocateEnglishParagraphAndKeepFollowingCondition() = runBlocking {
        val text = buildString {
            repeat(25) { appendLine("# History $it\nHistorical background.") }
            appendLine("# Admission\nFree entrance after 4 pm.")
            appendLine("# Exceptions\nExcept on Fridays.")
        }
        val page = IndexedPage("https://example.org/e", "Museum", text)
        val words = SearchWords("free entrance", TestVerbs.lemmas)
        assertEquals("Free entrance after 4 pm.", bestExcerpt(page, words))
        val reader = PageReader { _, input ->
            val overview = JSONObject(input).optJSONArray("разделы")
            if (overview != null) {
                assertTrue(overview.toString().contains("Free entrance"))
                "26"
            } else {
                assertTrue(input.contains("Except on Fridays"))
                "После 16 часов, кроме пятницы [1]."
            }
        }
        assertEquals("После 16 часов, кроме пятницы [1].", reader.answer("free entrance", listOf(page), words))
    }

    @Test
    fun aSourceWithEmptyNotesCannotBeCitedInTheSummary() = runBlocking {
        val pages = listOf(
            IndexedPage("https://example.org/a", "Первая", "Новость. ".repeat(310)),
            IndexedPage("https://example.org/b", "Вторая", "Сведения. ".repeat(310)),
        )
        val reader = PageReader { system, input ->
            when {
                system.startsWith("Выбери") -> "1,2"
                system.startsWith("Выпиши") -> if (input.contains("Первая")) "Сведений нет" else "Есть [2]."
                else -> "Есть [1]."
            }
        }
        assertEquals(UNCONFIRMED_READING, reader.answer("Что известно?", pages))
    }
}
