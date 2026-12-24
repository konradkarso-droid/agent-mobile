package com.uroboros.memory.nav

import com.uroboros.memory.SentenceKind
import com.uroboros.memory.SourceKind
import com.uroboros.memory.Sticker
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File

class DialogueVerbsTest {
    private val saved = Triple(PersonForm.verbs, PersonForm.words, PersonForm.lemmas)
    private val rows = listOf(".", "..").map { File(it, "docs/slovar/dialogue_verbs.txt") }
        .first { it.isFile }.readLines().map { it.split(' ') }

    @Before fun load() = TestVerbs.install()

    @After fun reset() {
        PersonForm.verbs = saved.first
        PersonForm.words = saved.second
        PersonForm.lemmas = saved.third
    }

    @Test fun `все формы однозначны и без повелительного наклонения`() {
        val tags = listOf("INFN", "1per", "2per", "3per", "1per", "3per", "past", "past", "past", "past")
        assertTrue(rows.size >= 32)
        assertEquals(rows.size * tags.size, rows.flatten().distinct().size)
        for (row in rows) {
            assertEquals(tags.size, row.size)
            for ((i, word) in row.withIndex()) {
                val entry = TestVerbs.lemmas.analyze(word).single()
                assertEquals(word, row.first(), entry.lemma)
                assertTrue(word, tags[i] in entry.tags)
                if (i > 0) {
                    assertEquals(word, "VERB", entry.partOfSpeech)
                    assertTrue(word, (if (i in listOf(4, 5, 9)) "plur" else "sing") in entry.tags)
                    if (i < 6) assertTrue(word, "pres" in entry.tags)
                }
                assertFalse(word, PersonForm.firstWordIsRequest(word))
            }
        }
        assertTrue(PersonForm.firstWordIsRequest("Проверь сборку"))
        assertTrue(PersonForm.firstWordIsRequest("Проверьте сборку"))
        assertEquals(setOf("пушить"), TestVerbs.lemmas.lemmas("пушу"))
        assertEquals(setOf("баня", "банить"), TestVerbs.lemmas.lemmas("баню"))
    }

    @Test fun `при пересказе меняются и местоимение и глагол`() {
        val table = TestVerbs.table
        assertEquals(0, table.skippedLines)
        for ((_, a, b) in rows) {
            assertEquals(b, table.pairOf(a))
            assertEquals(a, table.pairOf(b))
            assertEquals("ты $b.", Retelling.retell("Я $a.", table).text)
            assertEquals("я $a.", Retelling.retell("Ты $b.", table).text)
        }
        assertTrue(table.isAmbiguous("лечу"))
    }

    @Test fun `зеркало различает владельца и агента без я и ты`() {
        fun record(word: String) = Sticker(id = 1, content = "$word.", source = SourceKind.USER_STATED.name)
        for ((_, first, second) in rows) {
            assertEquals(first, setOf(PersonForm.Person.FIRST), PersonForm.ofSentence(first))
            assertEquals(second, setOf(PersonForm.Person.SECOND), PersonForm.ofSentence(second))
            assertEquals(first, SentenceKind.Kind.STATEMENT, SentenceKind.of("$first.").kind)
            assertFalse(first, MirrorFilter.keeps(record(first), Coordinates.Address.AGENT))
            assertTrue(first, MirrorFilter.keeps(record(first), Coordinates.Address.OWNER))
            assertTrue(second, MirrorFilter.keeps(record(second), Coordinates.Address.AGENT))
            assertFalse(second, MirrorFilter.keeps(record(second), Coordinates.Address.OWNER))
        }
    }
}
