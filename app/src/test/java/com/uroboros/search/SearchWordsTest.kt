package com.uroboros.search

import com.uroboros.memory.nav.LemmaDictionary
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchWordsTest {
    private val dictionary = LemmaDictionary.read(sequenceOf(
        "LEM1",
        "T 1", "NOUN",
        "E 3", "|я|0", "|и|0", "|ям|0",
        "P 1", "я|0 1 2",
        "S 1", "0фотографи 0",
    ))

    @Test
    fun russianFormsReportOneMissingWordAndDoNotMultiplyItsWeight() {
        val query = SearchWords("Копия фотографии фотография", dictionary)
        assertEquals(listOf("копия", "фотографии", "фотография", "фотографи*"), query.terms)

        val oneForm = query.scoreIndexMatch(matchInfo(0 to 0, 3 to 0, 0 to 0, 0 to 0))
        val twoForms = query.scoreIndexMatch(matchInfo(0 to 0, 3 to 0, 3 to 0, 3 to 0))
        assertEquals(listOf("копия"), twoForms.missingWords)
        assertEquals(oneForm, twoForms)

        val wordsAcrossTitleAndBody = query.scoreIndexMatch(matchInfo(0 to 1, 0 to 0, 0 to 0, 1 to 0))
        assertTrue(wordsAcrossTitleAndBody.missingWords.isEmpty())
        assertEquals(listOf("фотографии"),
            query.scoreIndexMatch(matchInfo(0 to 1, 0 to 0, 0 to 0, 0 to 0)).missingWords)
    }

    @Test
    fun russianQuestionWordsPreserveTechnicalTargetsForTheSitemap() {
        val query = SearchWords("Можно ли использовать CSS Subgrid?")
        assertEquals(listOf("css", "subgrid"), sitemapTerms(query.terms))
        val full = SearchWords("Что такое CSS Subgrid?")
        assertEquals(listOf("subgrid"), full.scoreIndexMatch(matchInfo(1 to 0, 0 to 0)).missingWords)
        assertTrue(full.scoreIndexMatch(matchInfo(1 to 0, 0 to 1)).missingWords.isEmpty())
    }

    @Test
    fun excerptCountsRussianFormsOnceAndMatchesWholeTechnicalTerms() {
        val query = SearchWords("CSS фотографии", dictionary)
        val unrelated = "В CSSOM нет разницы между метками «фотография» и «фотографии»."
        val matching = "Для фотографий подходит сетка CSS."
        val page = IndexedPage("https://developer.mozilla.org/en-US/docs/Web/CSS", "Сетка", "$unrelated\n$matching")

        assertEquals(1, query.matchingGroups(unrelated).size)
        assertEquals(2, query.matchingGroups(matching).size)
        assertEquals(matching, bestExcerpt(page, query))
    }

    @Test
    fun excerptShowsLateEvidenceWithinTheVisibleLimit() {
        val words = SearchWords("CSS фотографии", dictionary)
        val evidence = "Для фотографий CSS не нужен."
        val line = "CSS ".repeat(120) + "📸".repeat(220) + " " + evidence + " 📸".repeat(220)
        val page = IndexedPage("https://example.org", "Галерея", line)
        val hit = checkNotNull(SearchHit.from(page.title, page.url, bestExcerpt(page, words)))
        assertTrue(hit.description.contains(evidence))
        assertTrue(hit.description.length <= 260)
        assertEquals(hit.description, hit.description.toByteArray().decodeToString())
        assertTrue(bestExcerpt(page, words, 500).contains(evidence))
    }

    @Test
    fun distantMatchesInOneParagraphDoNotOutrankACompleteQuote() {
        val words = SearchWords("сброс данные")
        val evidence = "Сброс не удалит данные."
        val page = IndexedPage("https://example.org", "Справка",
            "Сброс " + "системы ".repeat(80) + "данные\n" + evidence)
        assertEquals(evidence, bestExcerpt(page, words))
        assertEquals("Пример", words.excerpt("Пример без совпадений", 6))
    }

    @Test
    fun visibleQuoteKeepsTheWholeFactAtEveryTestPosition() {
        val words = SearchWords("Сброс удаляет данные?")
        val fact = "Сброс не удаляет данные."
        val filler = "Справочная информация. "
        for (position in 0..100) {
            val text = filler.repeat(position) + fact + " " + filler.repeat(100 - position)
            val page = IndexedPage("https://example.org/a", "Инструкция", text)
            val hit = checkNotNull(SearchHit.from(page.title, page.url, bestExcerpt(page, words)))
            assertTrue("Позиция $position", hit.description.contains(fact))
        }
    }

    @Test
    fun shortNounsUseVerifiedFormsWithoutBroadPrefixesOrAmbiguousReadings() {
        val nouns = LemmaDictionary.read(sequenceOf(
            "LEM1", "T 2", "NOUN", "VERB",
            "E 4", "|ь|0", "|и|0", "|ью|0", "|и|1",
            "P 2", "ь|0 1 2", "ить|3",
            "S 3", "0сет 0", "0сол 0", "0сол 1",
        ))
        val query = SearchWords("сеть", nouns)
        assertEquals(listOf("сеть", "сети", "сетью"), query.terms)
        assertTrue(query.missingGroups("без сети").isEmpty())
        assertTrue(SearchWords("сети", nouns).missingGroups("сеть").isEmpty())
        assertEquals(listOf("сеть"), query.missingGroups("сетка сетевой"))
        assertEquals(listOf("соль"), SearchWords("соль", nouns).missingGroups("соли"))
        assertEquals(listOf("сеть"), SearchWords("сеть").terms)
        assertTrue(query.scoreIndexMatch(matchInfo(0 to 0, 0 to 1, 0 to 0)).missingWords.isEmpty())
    }

    private fun matchInfo(vararg hits: Pair<Int, Int>): ByteArray {
        val data = ByteBuffer.allocate((2 + hits.size * 2 * 3) * Int.SIZE_BYTES).order(ByteOrder.nativeOrder())
        data.putInt(hits.size).putInt(2)
        for ((title, body) in hits) {
            data.putInt(title).putInt(20).putInt(4)
            data.putInt(body).putInt(25).putInt(5)
        }
        return data.array()
    }
}
