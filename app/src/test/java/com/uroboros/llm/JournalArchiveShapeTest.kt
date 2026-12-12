package com.uroboros.llm

import org.junit.Assert.assertEquals
import org.junit.Test
import java.lang.reflect.Modifier

/**
 * Замок на форму архива ленты. Архив описан двумя классами с одними и теми
 * же полями: строкой диска [JournalArchiveTurnRow] и обычным классом
 * [JournalArchiveTurn], который читает мозг. Расходятся они молча:
 * лишнее поле в строке Room пропускает без ошибки, а читатель его не
 * увидит. Второй промах хуже и необратим: поле активной ленты, которого
 * нет в архиве, пропадает при закрытии разговора, потому что активная
 * лента стирается сразу после переноса.
 *
 * Тест сверяет имена и типы полей, а не их значения, и ничего не знает о
 * Room: он ловит расхождение форм, а не неверную схему на диске.
 */
class JournalArchiveShapeTest {

    private fun fieldsOf(cls: Class<*>): Map<String, Class<*>> =
        cls.declaredFields
            .filter { !Modifier.isStatic(it.modifiers) && !it.isSynthetic }
            .associate { it.name to it.type }

    @Test
    fun `строка диска и обычный класс архива несут одни и те же поля`() {
        assertEquals(
            fieldsOf(JournalArchiveTurnRow::class.java),
            fieldsOf(JournalArchiveTurn::class.java),
        )
    }

    @Test
    fun `у каждого поля активной ленты в архиве есть поле того же типа`() {
        val archive = fieldsOf(JournalArchiveTurnRow::class.java)
        for ((name, type) in fieldsOf(JournalTurn::class.java)) {
            assertEquals("поле $name активной ленты не доехало до архива", type, archive[name])
        }
    }
}
