package com.uroboros.memory.nav

import com.uroboros.memory.SourceKind
import com.uroboros.memory.Sticker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Кто сказал запись — по ключу из канала (Coordinates.speakerOf с ключом владельца). */
class SpeakerKeyTest {

    private val owner = "tg:user:1"
    private val other = "tg:user:2"
    private val now = 1_000_000_000_000L

    private fun record(id: Long, text: String, speaker: String? = null, at: Long = now) =
        Sticker(id = id, content = text, createdAt = at, source = SourceKind.USER_STATED.name, speaker = speaker)

    @Test
    fun `запись с экрана — по виду записи, как прежде`() {
        assertEquals(PersonKey.OWNER, Coordinates.speakerOf(record(1, "Я химик"), owner))
        assertEquals(PersonKey.OWNER, Coordinates.speakerOf(record(1, "Я химик"), null))
        val agent = Sticker(id = 2, content = "Я подумал", source = SourceKind.AGENT_INFERRED.name)
        assertEquals(PersonKey.AGENT, Coordinates.speakerOf(agent, owner))
    }

    @Test
    fun `ключ владельца из телеграма — владелец`() {
        assertEquals(PersonKey.OWNER, Coordinates.speakerOf(record(1, "Я химик", owner), owner))
    }

    @Test
    fun `другой человек из телеграма — своя персона, не владелец`() {
        assertEquals(PersonKey(other), Coordinates.speakerOf(record(1, "Я химик", other), owner))
    }

    @Test
    fun `владелец не отмечен — его слова из телеграма не числятся владельцем`() {
        assertEquals(PersonKey(owner), Coordinates.speakerOf(record(1, "Я химик", owner), null))
    }

    @Test
    fun `имя другого человека не становится именем владельца`() {
        val records = listOf(
            record(1, "Меня зовут Иван.", at = now),
            record(2, "Меня зовут Пракс.", other, at = now + 1),
        )
        assertEquals("Иван", NameClaim.of(records, ownerKey = owner).found?.name)
        assertEquals("Пракс", NameClaim.of(records, PersonKey(other), ownerKey = owner).found?.name)
    }

    @Test
    fun `портрет владельца без слов другого человека, портрет другого — только его`() {
        val records = listOf(
            record(1, "По профессии я химик."),
            record(2, "Я люблю поезда.", other),
            record(3, "Я состою в клубе фехтования.", owner),
        )
        val mine = Portrait.of(records, ownerKey = owner).passed.map { it.sentence }
        assertTrue(mine.toString(), "По профессии я химик." in mine && "Я состою в клубе фехтования." in mine)
        assertFalse(mine.toString(), "Я люблю поезда." in mine)
        assertEquals(listOf("Я люблю поезда."), Portrait.of(records, PersonKey(other), ownerKey = owner).passed.map { it.sentence })
    }

    @Test
    fun `облако владельца без слов другого человека`() {
        val sources = listOf(
            Clouds.fromRecord(record(1, "Я люблю рубанок"), owner),
            Clouds.fromRecord(record(2, "Я люблю кондуктора", other), owner),
        )
        val stems = Clouds.of(PersonKey.OWNER, sources, now).elements.map { it.form }
        assertTrue(stems.toString(), "рубанок" in stems)
        assertFalse(stems.toString(), "кондуктора" in stems)
        val theirs = Clouds.of(PersonKey(other), sources, now).elements.map { it.form }
        assertTrue(theirs.toString(), "кондуктора" in theirs)
    }

    @Test
    fun `запись без ясного говорящего — ни владелец, ни другой`() {
        val image = Sticker(id = 1, content = "Я на картинке", source = SourceKind.OCR_EXTRACTED.name)
        assertNull(Coordinates.speakerOf(image, owner))
    }

    // Слова владельца из канала, сказанные ДО отметки «это я»: лежат с
    // подписью тогдашнего имени, а числятся его (ключ совпал). Подпись — его
    // собственная, и портрет и имя снимают её, как снимают чужим персонам.

    @Test
    fun `портрет владельца читает его слова из канала без подписи`() {
        val records = listOf(
            record(1, "Конрад: По профессии я химик.", owner),
            record(2, "Я люблю поезда.", other),
        )
        val mine = Portrait.of(records, ownerKey = owner).passed.map { it.sentence }
        assertTrue(mine.toString(), "По профессии я химик." in mine)
        assertFalse(mine.toString(), "Я люблю поезда." in mine)
    }

    @Test
    fun `имя владельца, заявленное в канале до отметки, находится`() {
        val records = listOf(
            record(1, "Меня зовут Пётр.", at = now - 1),
            record(2, "Конрад: Меня зовут Конрад.", owner),
        )
        assertEquals("Конрад", NameClaim.of(records, ownerKey = owner).found?.name)
    }

    // Обратное отображение (speakerQuery) — параметры SQL-предфильтра записей
    // одной персоны (StickerDao.recordsOf): горячий путь читает только их, а не
    // всю базу. Предфильтр обязан отбирать те же записи, что считает своими
    // speakerOf, — это и проверяется: предикат запроса в точности повторяет
    // WHERE (speaker = :speaker OR (speaker IS NULL AND source = :source)), с
    // умолчанием «null в параметре — ветка не участвует», как в SQL.

    @Test
    fun `параметры запроса — обратное к говорящему`() {
        assertEquals(
            Coordinates.SpeakerSql(owner, SourceKind.USER_STATED.name),
            Coordinates.speakerQuery(PersonKey.OWNER, owner),
        )
        assertEquals(
            Coordinates.SpeakerSql(null, SourceKind.USER_STATED.name),
            Coordinates.speakerQuery(PersonKey.OWNER, null),
        )
        assertEquals(
            Coordinates.SpeakerSql(null, SourceKind.AGENT_INFERRED.name),
            Coordinates.speakerQuery(PersonKey.AGENT, owner),
        )
        assertEquals(
            Coordinates.SpeakerSql(other, null),
            Coordinates.speakerQuery(PersonKey(other), owner),
        )
    }

    @Test
    fun `предфильтр персоны отбирает те же записи, что speakerOf, для всякой персоны`() {
        val records = listOf(
            record(1, "Я химик."),                                   // владелец с экрана
            record(2, "Я химик.", owner),                           // владелец из канала
            record(3, "Я химик.", other),                           // другой человек
            Sticker(id = 4, content = "Я думаю", source = SourceKind.AGENT_INFERRED.name),
            Sticker(id = 5, content = "Я на картинке", source = SourceKind.OCR_EXTRACTED.name),
            record(6, "Я химик.", other).copy(reviewPending = true), // в очереди проверки
            record(7, "Я химик.", other).copy(rejectedAt = now),    // отвергнутая
        )
        val visible = records.filter { !it.reviewPending && it.rejectedAt == null }
        for (person in listOf(PersonKey.OWNER, PersonKey.AGENT, PersonKey(other))) {
            val sql = Coordinates.speakerQuery(person, owner)
            // Предикат запроса (StickerDao.recordsOf) — как SQL: null в параметре
            // не срабатывает никогда.
            val byQuery = visible.filter { r ->
                (sql.speaker != null && r.speaker == sql.speaker) ||
                    (r.speaker == null && r.source == sql.noSpeakerSource)
            }
            // То, что отбирают потребители (Portrait.ownRecords, OwnCorrection).
            val bySpeaker = visible.filter { Coordinates.speakerOf(it, owner) == person }
            assertEquals(person.id, bySpeaker, byQuery)
        }
    }
}
