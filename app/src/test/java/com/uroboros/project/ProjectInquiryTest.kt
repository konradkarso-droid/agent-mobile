package com.uroboros.project

import org.junit.Assert.*
import org.junit.Test

class ProjectInquiryTest {
    private val source = "object Box { fun value() = 1 }\nfun use() = Box.value()"
    private val question = "Кто вызывает Box.value?"

    @Test fun reportLeadDoesNotMaskErrorsOrAmbiguity() {
        assertNull(ProjectInquiry.lead("Не удалось выделить функции Kotlin в просмотренном коде."))
        val prefix = "Kotlin · снимок 123\n"
        assertTrue(ProjectInquiry.lead(prefix + "Выбор неоднозначен.")!!.contains("неоднозначен"))
        assertTrue(ProjectInquiry.lead(prefix + "Разбор неполный.")!!.contains("часть"))
        assertTrue(ProjectInquiry.lead(prefix + "Объявление · get")!!.contains("не запускал"))
    }

    @Test fun onlyAnExplicitQuestionCanSelectCode() {
        assertNull(ProjectInquiry.targets("НЕ показывай код Box.value"))
        assertNull(ProjectInquiry.targets("Запусти код и покажи результат"))
        assertNull(ProjectInquiry.targets("Исправь функцию value"))
        assertEquals(emptyList<String>(), ProjectInquiry.targets("ПОКАЖИ КОД"))
        assertEquals(listOf("readNext"), ProjectInquiry.targets("КТО ВЫЗЫВАЕТ readNext?"))
        assertNull(ProjectInquiry.inline("Привет\n// $question\n$source"))
        assertNull(ProjectInquiry.inline("Исправь код, покажи Box.value\n$source"))
        assertNull(ProjectInquiry.inline("Кто вызывает Box.value?\nне исходник"))
        assertNull(ProjectInquiry.attachment(question, "file.zip", source))
        assertNull(ProjectInquiry.attachment(question, "file.txt", "Обычное письмо"))
        assertEquals(listOf("value"), ProjectInquiry.targets("Кто вызывает value?"))
        assertEquals(listOf("Box.value"), ProjectInquiry.targets("@agent Кто вызывает Box.value?"))
    }

    @Test fun singleMessageAndFileAreIsolated() {
        val ask = ProjectInquiry.inline("$question\n```kt\n$source\n```")!!
        val answer = ask.answer { true }!!
        assertTrue(answer, "Message.kt:1" in answer && "use (Message.kt:2)" in answer)
        val other = ProjectInquiry.attachment(question, "../Box.kt", "fun other() = 0")!!
        val absent = other.answer { true }!!
        assertTrue(absent, "не найдено" in absent && "use" !in absent && ".." !in absent)
        assertNull(ask.answer { false })
        var calls = 0
        assertNull(ask.answer { ++calls < 6 })
    }

    @Test fun ambiguityNeverSelectsTheFirstCandidate() {
        val ask = ProjectInquiry.attachment("Кто вызывает value?", "a.txt",
            "fun value() = 1\nfun value(n: Int) = n")!!
        assertTrue("неоднозначен" in ask.answer { true }!!)
        val large = ProjectInquiry.attachment(question, "a.kt", "я".repeat(33000))!!
        assertTrue("64 КиБ" in large.answer { true }!!)
    }
}
