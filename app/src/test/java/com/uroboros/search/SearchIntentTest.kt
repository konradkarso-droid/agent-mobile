package com.uroboros.search

import com.uroboros.memory.nav.SemanticFeatures
import com.uroboros.memory.nav.TestVerbs
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchIntentTest {
    private val now = ZonedDateTime.parse("2026-11-26T14:00:00+03:00")

    @Test
    fun conversationalQuestionsReachTheRightRoute() {
        val examples = listOf(
            "Что нового у Android?" to "Android",
            "А какие новости были вчера об Android?" to "Android",
            "Кстати, что там нового про телескопы за неделю?" to "телескопы",
            "Есть ли свежие новости об Андроиде?" to "Андроиде",
            "Расскажи, что произошло сегодня" to "",
            "Покажи, какие новости были вчера о телескопах?" to "телескопах",
            "А какие новости были вчера?" to "",
            "Какие сейчас новости об Android?" to "Android",
            "Об Android какие были новости вчера?" to "Android",
            "За неделю про телескопы были свежие новости?" to "телескопы",
        )
        for ((question, subject) in examples) {
            val query = (SearchCommand.fromOwnerWords(question) as SearchCommand.Find).query
            val route = SearchRoute.parse(query, now)
            assertTrue(question, route.publication.news)
            assertEquals(question, subject, route.publication.subject)
            when {
                "вчера" in question -> assertEquals("вчера", route.publication.window?.label)
                "сегодня" in question -> assertEquals("сегодня", route.publication.window?.label)
                question.contains("за неделю", ignoreCase = true) -> assertEquals("за неделю", route.publication.window?.label)
                else -> assertEquals("последние 24 часа", route.publication.window?.label)
            }
        }
    }

    @Test
    fun naturalQuestionsCanAskForSourcesOrCurrentFacts() {
        assertEquals(SearchCommand.Find("SQLite"), SearchCommand.fromOwnerWords("Где можно почитать про SQLite?"))
        assertEquals(SearchCommand.Find("SQLite"), SearchCommand.fromOwnerWords("Можно ли почитать про SQLite?"))
        assertEquals(SearchCommand.Find("SQLite"), SearchCommand.fromOwnerWords("Про SQLite статьи есть?"))
        assertEquals(SearchCommand.Find("C++"), SearchCommand.fromOwnerWords("Про C++ статьи есть?"))
        assertEquals(SearchCommand.Find("телескопах"), SearchCommand.fromOwnerWords("Есть ли статьи о телескопах?"))
        assertEquals(SearchCommand.Find("Какая сейчас актуальная версия Android"),
            SearchCommand.fromOwnerWords("Какая сейчас актуальная версия Android?"))
        assertEquals(SearchCommand.Find("как работает SQLite"),
            SearchCommand.fromOwnerWords("В интернете бы проверить, как работает SQLite?"))
        assertEquals(SearchCommand.Deferred("как работает SQLite", "через час"),
            SearchCommand.fromOwnerWords("В интернете через час проверь, как работает SQLite?"))
        val command = SearchCommand.fromOwnerWords("А что нового у РБК сегодня?") as SearchCommand.Find
        val route = SearchRoute.parse(command.query, now)
        assertEquals("РБК", route.source?.name)
        assertEquals("сегодня", route.publication.window?.label)
    }

    @Test
    fun ordinarySpeechQuotesAndOfflineRequestsStayOutOfSearch() {
        listOf(
            "Что нового?",
            "А что случилось?",
            "Что нового у тебя сегодня?",
            "Что нового в нашей семье?",
            "Какие новости были в нашем чате?",
            "Как работает SQLite?",
            "Что известно о теореме Пифагора?",
            "Она спросила, что нового у Android?",
            "«Какие новости были вчера?»",
            "А что нового у Android? Только без интернета.",
            "Поищи новости об Android, но не ищи в сети",
            "Какие новости были вчера? https://example.org/news",
            "Свежие новости https://example.org/news",
            "Что нового у Android через час?",
            "А вчера?",
        ).forEach { assertNull(it, SearchCommand.fromOwnerWords(it)) }
        assertTrue(SearchIntent.forbidsSearch("Не открывай https://example.org/news"))
    }

    @Test
    fun followupChangesOnlyTheRequestedPeriod() {
        val command = SearchCommand.fromOwnerWords("А вчера?", "новости о телескопах из N+1 сегодня") as SearchCommand.Find
        val route = SearchRoute.parse(command.query, now)
        assertEquals("телескопах", route.publication.subject)
        assertEquals("N+1", route.source?.name)
        assertEquals("вчера", route.publication.window?.label)
        assertEquals(command, SearchCommand.fromOwnerWords("А какие новости были вчера?", "новости о телескопах из N+1 сегодня"))
        assertNull(SearchCommand.fromOwnerWords("Вчера было холодно", command.query))
    }

    @Test
    fun wideningRequiresARequestAndKeepsTopicPeriodAndSummary() {
        val prior = "новости о телескопах из N+1 за неделю с кратким пересказом"
        for (text in listOf("Поищи шире", "А можешь в других источниках поискать?", "Расширь поиск")) {
            val command = SearchCommand.fromOwnerWords(text, prior) as SearchCommand.Find
            val route = SearchRoute.parse(command.query, now)
            assertNull(route.source)
            assertEquals("телескопах", route.publication.subject)
            assertEquals("за неделю", route.publication.window?.label)
            assertTrue(route.publication.summary)
        }
        assertNull(SearchCommand.fromOwnerWords("Поищи шире"))
        assertNull(SearchCommand.fromOwnerWords("Не ищи шире", prior))
        assertNull(SearchCommand.fromOwnerWords("А если расширить поиск?", prior))
        assertNull(SearchCommand.fromOwnerWords("Он сказал: «Поищи шире»", prior))
        assertNull(SearchCommand.fromOwnerWords("Да", prior))
    }

    @Test
    fun dictionaryRecognizesChangedVerbsAndSourcesWithoutACommandPhrase() {
        val semantics = SemanticFeatures(TestVerbs.vectors, TestVerbs.lemmas)
        for (text in listOf(
            "Можешь глянуть в иных изданиях?",
            "А давай заглянем ещё куда-нибудь",
            "Можешь выйти за рамки этой ленты?",
            "Можешь глянуть про это на других площадках?",
        )) assertTrue(text, SearchIntent.asksToWiden(text, semantics))
        for (text in listOf(
            "В иных изданиях бывают совсем другие новости.",
            "Как глянуть в других изданиях?",
            "Сузь поиск до этой ленты",
            "Посмотри только в N+1",
            "Можешь глянуть в других изданиях про марсоходы?",
            "Можешь поискать в других источниках марсоходы?",
            "Посмотри в других источниках Android.",
            "Посмотри ещё в наших записях.",
            "Можешь глянуть где-нибудь ещё завтра?",
            "Отложи поиск в других изданиях",
        )) assertTrue(text, !SearchIntent.asksToWiden(text, semantics))
    }

    @Test
    fun followupUsesOnlyTheSameBotAndChatAndRecentReply() {
        val start = 1_000_000_000L
        val prior = SearchIntent.RecentReply(1, 2, 42, "новости о космосе", start)
        assertEquals(prior, prior.topicFor(1, 2, 43, null, start + 1))
        assertEquals(prior, prior.topicFor(1, 2, 52, 42, start + 1))
        assertNull(prior.topicFor(1, 2, 45, null, start + 1))
        assertNull(prior.topicFor(1, 2, 43, 40, start + 1))
        assertNull(prior.topicFor(1, 3, 43, null, start + 1))
        assertNull(prior.topicFor(3, 2, 43, null, start + 1))
        assertNull(prior.topicFor(1, 2, 43, null, start + 16L * 60 * 1_000_000_000))
    }

    @Test
    fun indexMaintenanceUnderstandsQuestionsAndRequests() {
        val requests = listOf(
            "Можешь обновить индекс?" to SearchCommand.Refresh,
            "Индекс бы обновить" to SearchCommand.Refresh,
            "Индекс, пожалуйста, освежи" to SearchCommand.Refresh,
            "Кстати, освежи источники ещё раз" to SearchCommand.Refresh,
            "А когда индекс обновлялся?" to SearchCommand.AutoRefresh.Status,
            "Насколько новый у нас индекс?" to SearchCommand.AutoRefresh.Status,
            "Индекс уже обновился?" to SearchCommand.AutoRefresh.Status,
            "Ты сам обновляешь индекс?" to SearchCommand.AutoRefresh.Status,
            "А сколько страниц в индексе?" to SearchCommand.AutoRefresh.Status,
            "Пусть индекс обновляется сам" to SearchCommand.AutoRefresh.Enable,
            "Автообновление индекса можешь включить?" to SearchCommand.AutoRefresh.Enable,
            "Сам индекс обновляй по расписанию" to SearchCommand.AutoRefresh.Enable,
            "Перестань сам обновлять индекс" to SearchCommand.AutoRefresh.Disable,
            "Индекс автоматически больше не обновляй" to SearchCommand.AutoRefresh.Disable,
            "А что мы уже искали?" to SearchCommand.History,
            "Какие запросы были у нас в истории поиска?" to SearchCommand.History,
            "И чем закончился поиск?" to SearchCommand.Last,
            "Какие результаты дал поиск?" to SearchCommand.Last,
        )
        for ((text, expected) in requests) assertEquals(text, expected, SearchCommand.fromOwnerWords(text))
    }

    @Test
    fun reportsAndQuotedWordsDoNotChangeTheRefreshSchedule() {
        listOf(
            "Индекс сам обновляется.",
            "Вчера ты обновлял индекс",
            "Он просил включить автообновление",
            "«Пусть индекс обновляется сам»",
            "Не обновляй индекс",
            "Индекс. Пора освежить кофе.",
            "Индекс пока рано обновлять",
            "Как обновить индекс?",
            "Индекс завтра обнови",
            "Индекс в 10:15 обнови",
            "Можно ли включить автообновление?",
            "Биржевой индекс обновился?",
            "Она спросила, во сколько обновится индекс?",
            "Свежие новости меня утомляют",
        ).forEach { assertNull(it, SearchCommand.fromOwnerWords(it)) }
    }

    @Test
    fun oneOffRequestsNeverGrantStandingConsent() {
        for (text in listOf(
            "Индекс устарел. Давай освежим его.", "Обновишь индекс?", "Саша, сам обнови индекс", "Обновим индекс?",
            "Александр, давай освежим поисковую базу", "Обнови данные поиска",
            "Освежишь наш поисковый индекс?", "Запусти обновление индекса",
            "Пора обновить базу поиска", "А можешь сам обновить индекс?",
        )) assertEquals(text, SearchCommand.Refresh, SearchCommand.fromOwnerWords(text))
        assertEquals(SearchCommand.AutoRefresh.Enable, SearchCommand.fromOwnerWords("Обновляй индекс каждый день"))
    }

    @Test
    fun statusIsLocalAndWordsAboutAnotherIndexCannotStartACrawl() {
        for (text in listOf(
            "Обновление индекса", "Обновление индекса, например", "Давно ты обновлял поисковую базу?", "База поиска устарела?",
            "Когда был последний обход индекса?", "Ты сам обновишь индекс завтра?",
        )) assertEquals(text, SearchCommand.AutoRefresh.Status, SearchCommand.fromOwnerWords(text))
        for (text in listOf(
            "Обнови индекс таблицы", "Обнови индекс цен", "Как ты обновишь индекс?", "Сам обновлю индекс",
            "Я бы хотел узнать, как обновить индекс", "Не надо выходить в сеть, обнови индекс",
            "Включи свет и обнови индекс сам", "Отключи музыку и обновляй индекс автоматически",
            "«Обновишь индекс?»", "Если будет время, обнови индекс", "Запусти обновление приложения и индекса",
            "А если обновить индекс?", "Обнови поисковую базу через час", "Сам обнови индекс проекта",
        )) {
            val result = SearchCommand.fromOwnerWords(text)
            assertTrue("$text -> $result", result == null || result == SearchCommand.AutoRefresh.Status)
        }
    }

    @Test
    fun refreshOfferBindsOnlyShortDirectedFollowUps() {
        for (text in listOf("Тогда освежи", "Да, давай его обновим", "А можешь обновить?", "Обновишь сейчас?")) {
            assertNull(text, SearchCommand.fromOwnerWords(text, "другая тема"))
            assertEquals(text, SearchCommand.Refresh, SearchCommand.fromOwnerWords(text, refreshOffered = true))
        }
        for (text in listOf(
            "Да", "Давай", "Не обновляй", "Освежи кофе", "Обнови приложение", "Обновляй сам",
            "Обновляй автоматически", "Давай обновим завтра", "Он сказал обнови", "Освежи без сети",
            "Ты уже обновил?", "Тогда не надо", "Освежи через час", "Как обновить?",
        )) assertNull(text, SearchCommand.fromOwnerWords(text, refreshOffered = true))
        val prior = SearchIntent.RecentReply(1, 2, 42, null, 100)
        assertEquals(prior, prior.topicFor(1, 2, 43, null, 101))
        assertNull(prior.topicFor(1, 3, 43, null, 101))
        assertNull(prior.topicFor(1, 2, 44, null, 101))
        assertNull(prior.topicFor(1, 2, 43, null, 99))
        assertNull(prior.topicFor(1, 2, 43, null, 100 + 16L * 60 * 1_000_000_000))
    }

    @Test
    fun pronounAloneDoesNotBecomeAWebQuery() {
        val text = "А что об этом пишут сейчас?"
        assertNull(SearchCommand.fromOwnerWords(text))
        val found = SearchCommand.fromOwnerWords(text, "телескопы из N+1 вчера") as SearchCommand.Find
        val route = SearchRoute.parse(found.query, now)
        assertEquals("телескопы", route.publication.subject)
        assertEquals("N+1", route.source?.name)
        assertEquals("сегодня", route.publication.window?.label)
    }
}
