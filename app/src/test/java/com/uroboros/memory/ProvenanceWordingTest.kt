package com.uroboros.memory

import com.uroboros.memory.dream.DreamRecall
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
/**
 * Дословные подписи для модели. Остальные тесты берут подписи из
 * [ProvenanceLabels] ссылкой и проверяют устройство строк; здесь закреплён сам
 * текст, потому что малая модель переписывает подпись в ответ как есть и
 * собеседник читает именно его (см. шапку [ProvenanceLabels]).
 */
class ProvenanceWordingTest {

    @Test
    fun `подписи — речь агента к собеседнику, от первого лица`() {
        assertEquals("Твои слова", ProvenanceLabels.forModel(SourceKind.USER_STATED.name))
        assertEquals("Я сам вывел", ProvenanceLabels.forModel(SourceKind.AGENT_INFERRED.name))
        assertEquals("Мне снилось", ProvenanceLabels.DREAM_FOR_MODEL)
    }

    @Test
    fun `подписи не обращаются к модели и не называют собеседника в третьем лице`() {
        val labels = listOf(
            ProvenanceLabels.forModel(SourceKind.USER_STATED.name),
            ProvenanceLabels.forModel(SourceKind.AGENT_INFERRED.name),
            ProvenanceLabels.DREAM_FOR_MODEL,
        )
        for (label in labels) {
            assertFalse(label, label.startsWith("Тебе") || label.startsWith("Ты "))
            assertFalse(label, label.contains("Пользователь"))
        }
    }

    @Test
    fun `строка сна с прежней подписью узнаётся как сон, запись о снах — нет`() {
        assertTrue(DreamRecall.isDreamLine("Тебе снилось: «а» → «б»."))
        assertTrue(DreamRecall.isDreamLine("Тебе снилось, что рядом с «а» было: «б»."))
        assertFalse(DreamRecall.isDreamLine("Твои слова вчера: «Тебе снилось, что нет»."))
    }

    // Слова другого человека из канала подписываются словами собеседника, а
    // не «Твоими словами»: модель читает подпись дословно, и чужое «я» под
    // «Твоими словами» выдавало бы его за слова владельца. Имя — из подписи в
    // самом тексте записи (gate.TgWords.memoryText).

    @Test
    fun `чужие слова из канала подписаны словами собеседника с именем`() {
        val foreign = Sticker(
            id = 1,
            content = "Пракс: Я не работаю по субботам.",
            source = SourceKind.USER_STATED.name,
            speaker = "tg:user:2",
        )
        val parts = ProvenanceLabels.recordParts(foreign, "tg:user:1")
        assertTrue(parts.toString(), parts!!.who.startsWith("${ProvenanceLabels.FOREIGN_FOR_MODEL} (Пракс)"))
        val line = ProvenanceLabels.recordForModel(foreign, 1_000L, zone = java.time.ZoneId.of("UTC"), ownerKey = "tg:user:1")
        assertTrue(line, line.startsWith("${ProvenanceLabels.FOREIGN_FOR_MODEL} (Пракс)"))
        assertFalse(line, line.contains("Твои слова"))
    }

    @Test
    fun `слова владельца из канала и с экрана подписаны как его`() {
        val mineFromChat = Sticker(
            id = 1,
            content = "Я работаю по субботам.",
            source = SourceKind.USER_STATED.name,
            speaker = "tg:user:1",
        )
        assertEquals("Твои слова", ProvenanceLabels.recordParts(mineFromChat, "tg:user:1")!!.who)
        assertEquals("Твои слова", ProvenanceLabels.recordParts(mineFromChat.copy(speaker = null))!!.who)
    }
}
