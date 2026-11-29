package com.uroboros.memory

import com.uroboros.memory.nav.Coordinates
import com.uroboros.memory.nav.TestVerbs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.ZoneId

class RecallLinesTest {
    private val now = 1_800_000_000_000L
    private val utc = ZoneId.of("UTC")
    private val record = Sticker(id = 7, content = "По профессии я химик.", createdAt = now - 40L * 24 * 60 * 60 * 1000)

    @Test
    fun `строка — та же, что давала подпись записи напрямую`() {
        val line = RecallLines.of(record, Coordinates.Address.UNDEFINED, null, now, recordEpisode = 0, currentEpisode = 1, zone = utc)!!
        assertEquals(ProvenanceLabels.recordForModel(record, now, utc, 0, 1), line.text)
        assertFalse(line.retold)
        assertEquals(ProvenanceLabels.recordParts(record), line.parts)
    }

    @Test
    fun `запись из прошлого разговора так и подписана, из нынешнего — нет`() {
        val past = RecallLines.of(record, Coordinates.Address.UNDEFINED, null, now, 0, 1, utc)!!.text
        val same = RecallLines.of(record, Coordinates.Address.UNDEFINED, null, now, 1, 1, utc)!!.text
        assertTrue(past, past.contains(ProvenanceLabels.PAST_EPISODE))
        assertFalse(same, same.contains(ProvenanceLabels.PAST_EPISODE))
    }

    /** Таблица глаголов — как на телефоне (см. nav.TestVerbs). */
    @Before
    fun verbs() = TestVerbs.install()

    // Снятая зеркалом запись не возвращается исходным текстом (КДок объекта —
    // «ЗЕРКАЛО СНЯЛО ЗАПИСЬ — СТРОКИ НЕТ»), а чужие слова из канала подписаны
    // словами собеседника, не «Твоими словами» (ProvenanceLabels.FOREIGN_FOR_MODEL).

    private val ownerKey = "tg:user:1"
    private val otherKey = "tg:user:2"

    private fun said(id: Long, text: String, speaker: String, at: Long = now - 1000) =
        Sticker(id = id, content = text, createdAt = at, source = SourceKind.USER_STATED.name, speaker = speaker)

    @Test
    fun `запись, снятая зеркалом, не возвращается исходным текстом`() {
        val foreign = said(8, "Я не работаю по субботам.", otherKey)
        assertNull(RecallLines.of(foreign, Coordinates.Address.OWNER, null, now, 0, 1, utc, ownerKey))
    }

    @Test
    fun `чужие слова из канала подписаны словами собеседника, не владельца`() {
        val foreignWorld = said(9, "Пракс: Магазин открывается в восемь.", otherKey)
        val line = RecallLines.of(foreignWorld, Coordinates.Address.UNDEFINED, null, now, 0, 1, utc, ownerKey)
        assertNotNull(line)
        assertTrue(line!!.text, line.text.startsWith("${ProvenanceLabels.FOREIGN_FOR_MODEL} (Пракс)"))
        assertFalse(line.text, line.text.contains("Твои слова"))
    }

    @Test
    fun `слова отмеченного владельца из канала подписаны как его`() {
        val mine = said(10, "Я работаю по субботам.", ownerKey)
        val line = RecallLines.of(mine, Coordinates.Address.OWNER, null, now, 0, 1, utc, ownerKey)
        assertNotNull(line)
        assertTrue(line!!.text, line.text.startsWith("Твои слова"))
    }
}
