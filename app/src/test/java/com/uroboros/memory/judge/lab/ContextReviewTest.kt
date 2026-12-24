package com.uroboros.memory.judge.lab

import com.uroboros.memory.SourceKind
import com.uroboros.memory.Sticker
import com.uroboros.memory.judge.lab.ContextReview.Axis
import com.uroboros.memory.nav.PersonForm
import com.uroboros.memory.nav.Place
import com.uroboros.memory.nav.TestVerbs
import org.junit.After
import org.junit.Before
import org.junit.Test

class ContextReviewTest {
    private val saved = Triple(PersonForm.verbs, PersonForm.words, PersonForm.lemmas)
    private val court by lazy { ShadowCourt(TestVerbs.lemmas) }
    private val a = CourtStudy.row(1, "Я сегодня читаю книгу.")
    private val b = CourtStudy.row(2, "Ты вчера не читал газету.")

    @Before fun init() = TestVerbs.install()
    @After fun reset() {
        PersonForm.verbs = saved.first
        PersonForm.words = saved.second
        PersonForm.lemmas = saved.third
    }

    private fun expect(x: Sticker, y: Sticker, axes: List<Axis>) {
        for ((u, v) in listOf(x to y, y to x)) {
            val actual = court.questions(u, v, "11", true)
            check(actual == axes) { "${u.content} / ${v.content} → $actual, ждали $axes" }
        }
    }

    @Test fun allGroupsAndOrdersWithSyntheticDisputes() {
        check(ContextCases.all.size == 28)
        for ((group, first, second) in ContextCases.all + ContextCases.holdout + ContextCases.speech) {
            val axes = when (group) {
                ContextCases.Group.PERSON -> listOf(Axis.WHO)
                ContextCases.Group.DAY -> listOf(Axis.WHEN)
                ContextCases.Group.OBJECT -> listOf(Axis.WHAT)
                ContextCases.Group.THREE -> listOf(Axis.WHO, Axis.WHEN, Axis.WHAT)
                ContextCases.Group.REPORTED -> listOf(Axis.SOURCE)
                else -> emptyList()
            }
            val left = a.copy(content = first)
            val right = b.copy(content = second)
            expect(left, right, axes)
            if (Axis.WHO in axes) expect(left, right.copy(source = SourceKind.AGENT_INFERRED.name), axes - Axis.WHO)
        }
    }

    @Test fun noLessonFromTheJudgement() {
        QuestionStudy.verify()
        val x = b.copy(content = "По словам Ивана, я сегодня не читаю книгу.")
        expect(a, x, listOf(Axis.SOURCE))
        expect(a, x.copy(content = "По словам Ивана, я сегодня читаю книгу."), emptyList())
        expect(a, x.copy(content = "По словам Ивана, «я сегодня не читаю книгу»."), emptyList())
        expect(x, x.copy(id = 3, content = "По словам Анны, я сегодня читаю книгу."), emptyList())
    }

    @Test fun onlyConditionalHints() {
        for (vote in listOf("22", "12", "21", "41", "44", "1?", "", "111"))
            check(court.questions(a, b, vote, true).isEmpty())
        check(court.questions(a, b, "11", false).isEmpty())
        for (row in listOf(b.copy(reviewPending = true), b.copy(rejectedAt = 3), b.copy(id = a.id),
            b.copy(place = Place.DIRECT.name), b.copy(speaker = "tg:user:3"), b.copy(chat = "другая ветка"),
            b.copy(source = SourceKind.OCR_EXTRACTED.name))) expect(a, row, emptyList())
        for (text in listOf("Ты вчера не читал газету?", "Ты вчера не читал первую книгу.",
            "Я сегодня не читаешь газету.", "Я сегодня не читаю баню.", "Ты вчера не читал отчёт вечером.",
            "Мы вчера не читали книгу.", "Я сегодня не проверяю книгу.", "«Ты вчера не читал газету».",
            "Он доказал, что я сегодня не читаю книгу.", "Ты сегодня читаешь книгу."))
            expect(a, b.copy(content = text), emptyList())
    }

    @Test fun otherWordsWithAndWithoutAttribution() {
        val x = a.copy(content = "Я сегодня изучаю закон.")
        expect(x, b.copy(content = "Ты сегодня не изучаешь закон."), listOf(Axis.WHO))
        expect(x, b.copy(content = "Мария говорит, что я сегодня не изучаю закон."), listOf(Axis.SOURCE))
        expect(x, b.copy(content = "Мария говорит, что я сегодня не изучаю план."), emptyList())
    }
}
