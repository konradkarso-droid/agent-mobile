package com.uroboros.memory

import com.uroboros.memory.nav.TestVerbs
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Слова разных людей о себе не сравниваются ([RiskTrigger.differentPeopleAboutSelf]):
 * ни проверкой при сохранении, ни судьёй, ни сверкой — правило одно на проект.
 *
 * ЖИВОЙ ПРИМЕР, ради которого правило есть: «Пракс: Я не работаю по субботам»
 * и «Я работаю по субботам» владельца — верны ОБЕ, а похожесть и отрицание
 * делают из них ложный спор. Пары об одном внешнем факте от разных людей
 * сравниваются как раньше — спор о мире не становится чужим от того, кто его
 * назвал.
 */
class RiskTriggerSpeakersTest {

    /** Таблица глаголов — как на телефоне (см. nav.TestVerbs): «о себе» считается по лицу глагола. */
    @Before
    fun verbs() = TestVerbs.install()

    private val owner = "tg:user:1"
    private val other = "tg:user:2"

    private fun said(id: Long, text: String, speaker: String? = null) =
        Sticker(id = id, content = text, createdAt = id, source = SourceKind.USER_STATED.name, speaker = speaker)

    private val mine = said(1, "Я работаю по субботам")
    private val foreign = said(2, "Пракс: Я не работаю по субботам", other)

    @Test
    fun `слова разных людей о себе правилом разводятся`() {
        assertTrue(RiskTrigger.differentPeopleAboutSelf(mine, foreign, owner))
        assertTrue(RiskTrigger.differentPeopleAboutSelf(foreign, mine, owner))
    }

    @Test
    fun `слова одного человека о себе правилом не разводятся`() {
        assertFalse(RiskTrigger.differentPeopleAboutSelf(mine, said(2, "Я не работаю по субботам"), owner))
        assertFalse(RiskTrigger.differentPeopleAboutSelf(foreign, said(3, "Пракс: Я работаю по субботам", other), owner))
    }

    @Test
    fun `слова о мире и о другом человеке правилом не разводятся`() {
        val world = said(4, "Магазин открывается в восемь", other)
        val aboutAnother = said(5, "Ты работаешь по субботам", other)
        assertFalse(RiskTrigger.differentPeopleAboutSelf(mine, world, owner))
        assertFalse(RiskTrigger.differentPeopleAboutSelf(mine, aboutAnother, owner))
    }

    @Test
    fun `говорящий не ясен — не разводится, сомнение не повод молчать`() {
        val image = Sticker(id = 6, content = "Я не работаю по субботам", createdAt = 6, source = SourceKind.OCR_EXTRACTED.name)
        assertFalse(RiskTrigger.differentPeopleAboutSelf(mine, image, owner))
        assertFalse(RiskTrigger.differentPeopleAboutSelf(image, mine, owner))
    }

    // Проверка при сохранении поднимает бит только на настоящем споре.

    @Test
    fun `сохранение слов чужого человека о себе не поднимает спор с владельцем`() {
        assertFalse(RiskTrigger.evaluate(foreign, listOf(mine), owner).shouldReview)
        assertFalse(RiskTrigger.evaluate(mine, listOf(foreign), owner).shouldReview)
    }

    @Test
    fun `сохранение слов одного человека о себе поднимает спор как прежде`() {
        assertTrue(RiskTrigger.evaluate(said(2, "Я не работаю по субботам"), listOf(mine), owner).shouldReview)
    }

    @Test
    fun `сохранение слов разных людей об одном факте поднимает спор как прежде`() {
        val shopByOther = said(7, "Магазин открывается в девять", other)
        val shopByOwner = said(8, "Магазин открывается в восемь")
        assertTrue(RiskTrigger.evaluate(shopByOwner, listOf(shopByOther), owner).shouldReview)
    }
}
