package com.uroboros.search

import com.uroboros.llm.ReplyLanguage
import com.uroboros.memory.nav.LemmaDictionary
import com.uroboros.memory.nav.SemanticFeatures
import com.uroboros.memory.nav.TestVerbs
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EnglishSearchTest {
    companion object {
        private fun asset(name: String) = listOf("src/main/assets", "app/src/main/assets")
            .map { File(it, name) }.first { it.isFile }
        private val forms by lazy { asset("english_forms.txt").useLines { LemmaDictionary.readEnglish(it) } }
        private val features by lazy { SemanticFeatures(TestVerbs.vectors, TestVerbs.lemmas) }
        private val links by lazy { asset("english_links.txt").useLines { EnglishLinks(forms, it) { features } } }
    }

    private fun words(query: String) = SearchWords(query, TestVerbs.lemmas, links)

    @Test fun oneFormatTwoAlphabets() {
        assertEquals(setOf("child"), forms.lemmas("CHILDREN"))
        assertTrue("written" in forms.englishForms("write"))
        assertEquals(setOf("go"), forms.lemmas("went"))
        assertTrue(forms.lemmas("saw").containsAll(listOf("saw", "see")))
        assertTrue(forms.lemmas("читала").isEmpty())
        assertTrue(forms.lemmas("chіldren").isEmpty()) // кириллическая і
        assertTrue(forms.lemmas("arglexyzzy").isEmpty())
        assertTrue(TestVerbs.lemmas.lemmas("child").isEmpty())
    }

    @Test fun ordinaryQuestionsFindEnglishPassagesWithoutAddingToCrawl() {
        val museum = words("Когда закрывается музей по пятницам?")
        assertEquals(3, museum.matchingGroups("The museum closes late on Fridays.").size)
        assertFalse("friday" in museum.crawlTerms)
        assertEquals(2, words("Бесплатная доставка").matchingGroups("Shipping is free for members.").size)
        assertEquals(2, words("Ключ от маяка").matchingGroups("The lighthouse keys are blue.").size)
        assertEquals(2, words("Велосипед в поезде").matchingGroups("Bicycles on this train").size)
        assertTrue(words("Цена входа в музей").missingGroups("The museum opens at 10").contains("цена"))
        assertTrue(words("Детям").matchingGroups("Children").isNotEmpty())
    }

    @Test fun oneVotePerGroupAndNoInventedTranslation() {
        assertEquals(1, words("library libraries").matchingGroups("library libraries библиотека").size)
        assertTrue("see" !in words("saw").terms)
        assertTrue("берег" !in words("bank").terms && "банк" !in words("bank").terms)
        assertTrue("берег" in words("river banks").terms)
        assertTrue("банк" in words("bank loan").terms)
        assertTrue("банк" !in words("bank loan river").terms)
        assertTrue("bank" !in words("берег").terms)
        assertTrue("bank" in words("берег реки").terms)
        assertTrue("bank" in words("кредит банка").terms)
        assertTrue("bank" !in words("банка варенья").terms)
        assertTrue("музей" in links.spectrum("The museums are closing"))
        assertTrue("банк" !in links.spectrum("A river bank"))
        assertEquals("Zxqq", links.spectrum("Zxqq"))
        assertTrue("museum" !in SearchWords("музей", TestVerbs.lemmas).terms)
    }

    @Test fun differentTopicsUseTheSameSpectrumWithoutRulesForWordPairs() {
        assertTrue("берег" in words("ocean bank").terms)
        assertTrue("берег" in links.spectrum("A boat near the bank."))
        assertTrue("журавль" in words("crane bird").terms)
        assertTrue("весна" in words("spring april").terms)
        assertTrue("пружина" in words("spring mechanism").terms)
        assertFalse("весна" in words("spring mechanism april").terms)
        assertTrue("bank" in words("депозит банка").terms)
        assertFalse("bank" in words("крышка банки").terms)
        val plain = asset("english_links.txt").useLines { EnglishLinks(forms, it) { null } }
        assertFalse("банк" in SearchWords("bank loan", null, plain).terms)
        assertTrue("музей" in SearchWords("museum", null, plain).terms)
    }

    @Test fun repositoryKeepsExactIdentifiersAndUsesConcepts() {
        val query = RepositoryWords("температура телефона", TestVerbs.lemmas, links)
        assertTrue(query.score("phoneTemperature") > query.score("priceList"))
        assertTrue(!query.names("temperature"))
    }

    @Test fun pageDoesNotChooseReplyLanguageOrCreateEvidence() = runBlocking {
        val page = IndexedPage("https://example.org", "Hours", "The museum closes at seven.")
        var prompt = ""
        val reader = PageReader { instruction, material ->
            prompt = instruction
            assertTrue(page.text in material)
            "The museum closes at seven [1]."
        }
        val en = "When does the museum close?"
        assertTrue(reader.answer(en, listOf(page))!!.contains("[1]"))
        assertTrue(prompt.startsWith(ReplyLanguage.ENGLISH))
        assertFalse(prompt.contains("Ответь по-русски"))
        reader.answer("Когда закрывается музей?", listOf(page))
        assertFalse(prompt.startsWith(ReplyLanguage.ENGLISH))
        assertEquals(UNCONFIRMED_READING, PageReader { _, _ -> "Answer [2]" }.answer(en, listOf(page)))
    }
}
