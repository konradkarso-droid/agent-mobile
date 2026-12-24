package com.uroboros.memory.judge.lab

import com.uroboros.memory.SourceKind
import com.uroboros.memory.Sticker
import com.uroboros.memory.judge.DirectJudgeDirections
import com.uroboros.memory.judge.MemoryJudge
import com.uroboros.memory.judge.lab.PersonReview.Note
import com.uroboros.memory.nav.AddressSorter
import com.uroboros.memory.nav.PersonForm
import com.uroboros.memory.nav.Place
import com.uroboros.memory.nav.TestVerbs
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test

class PersonReviewTest {
    private val saved = Triple(PersonForm.verbs, PersonForm.words, PersonForm.lemmas)
    private val review by lazy { ShadowCourt(TestVerbs.lemmas, "tg:user:10") }
    private val first = CourtStudy.row(1, "Я дежурю.")
    private val second = CourtStudy.row(2, "Ты не дежуришь.")

    @Before fun init() { TestVerbs.install() }
    @After fun reset() {
        PersonForm.verbs = saved.first
        PersonForm.words = saved.second
        PersonForm.lemmas = saved.third
    }

    private fun expect(a: Sticker, b: Sticker, note: Note?) {
        for ((x, y) in listOf(a to b, b to a))
            check(review.personNote(x, y, "11") == note) { "${x.content} / ${y.content} → ${review.personNote(x, y, "11")}, ожидалось $note" }
    }

    @Test fun sameWordsDifferentSpeaker() {
        for ((a, b) in PersonCases.personal + listOf(
            "Я согласен." to "Ты против.", "Я слева." to "Ты справа.",
            "Я читаю." to "Ты не читаешь.", "Пишу." to "Не пишешь.",
        )) {
            val x = first.copy(content = a)
            val y = second.copy(content = b)
            expect(x, y, Note.ASK)
            expect(x, y.copy(source = SourceKind.AGENT_INFERRED.name), Note.SAME)
            expect(x.copy(source = SourceKind.AGENT_INFERRED.name), y, Note.SAME)
        }
    }

    @Test fun separatePeopleCanStillContradictEachOther() {
        for ((a, b) in PersonCases.exclusive + listOf(
            "Я первый." to "Ты первый.",
            "Я победил." to "Ты победил.",
            "Моя команда победила." to "Твоя команда проиграла.",
        )) {
            val x = first.copy(content = a)
            val y = second.copy(content = b)
            expect(x, y, Note.DIFFERENT)
            expect(x, y.copy(source = SourceKind.AGENT_INFERRED.name), Note.SAME)
        }
        for ((a, b) in PersonCases.controls)
            check(review.personNote(first.copy(content = a), second.copy(content = b), "11") != Note.ASK)
        expect(first, second.copy(content = "Я не дежурю."), Note.SAME)
        expect(first, second.copy(content = "Ты дежуришь."), Note.DIFFERENT)
    }

    @Test fun soleClaimIsOnlyAQuestionAfterTwoReadableVotes() {
        for ((a, b) in PersonCases.exclusive + PersonCases.extra) {
            val x = first.copy(content = a)
            val y = second.copy(content = b)
            for ((l, r) in listOf(x to y, y to x)) {
                check(review.personNote(l, r, "22") == Note.UNIQUE) { "$a / $b" }
                check(review.personNote(l, r.copy(source = SourceKind.AGENT_INFERRED.name), "22") == null)
                for (vote in listOf("12", "21", "13", "31", "23", "32", "33"))
                    check(review.personNote(l, r, vote) == Note.UNIQUE)
                for (vote in listOf("24", "44", "2?", "14", "41", "2", "222", ""))
                    check(review.personNote(l, r, vote) == null)
            }
        }
        for ((a, b) in PersonCases.near + listOf(
            "Я единственный сын своей матери." to "Ты единственный сын своей матери.",
            "Я не единственный участник." to "Ты не единственный участник.",
            "Только я знаю пароль." to "Только ты вводишь пароль.",
        )) check(review.personNote(first.copy(content = a), second.copy(content = b), "22") == null)
    }

    @Test fun noGuessForPendingTextQuotesOrUnknownAddress() {
        for (text in listOf(
            "Ты не дежуришь?", "Он не дежурит.", "Мы не дежурим.", "Мы с тобой не дежурим.",
            "Ты меня знаешь.", "Ты не дежуришь. Я работаю.", "Пётр: Ты не дежуришь.",
            "«Ты не дежуришь»", "Дежурил.", "Дежурь!",
        )) expect(first, second.copy(content = text), null)
        for (bad in listOf(
            second.copy(id = first.id), second.copy(reviewPending = true), second.copy(rejectedAt = 1),
            second.copy(source = SourceKind.OCR_EXTRACTED.name), second.copy(chat = "tg:chat:2"),
            second.copy(place = "неизвестно"), second.copy(speaker = "tg:user:10"),
        )) expect(first, bad, null)
    }

    @Test fun telegramKeepsChannelIdentityAndScope() {
        for (author in listOf("tg:user:10", "tg:user:20")) {
            fun direct(r: Sticker) = r.copy(speaker = author, chat = "tg:chat:3", place = Place.DIRECT.name,
                addressRing = AddressSorter.Ring.TO_AGENT.name)
            val a = direct(first)
            val b = direct(second)
            expect(a, b, Note.ASK)
            expect(a, b.copy(speaker = null), null)
            expect(a, b.copy(speaker = "tg:user:99"), null)
            expect(a, b.copy(chat = "tg:chat:3/1"), null)
            expect(a, b.copy(addressRing = null), null)
            expect(a, b.copy(addressRing = AddressSorter.Ring.DOUBTFUL.name), null)
            expect(a.copy(place = Place.GROUP.name), b.copy(place = Place.GROUP.name), null)
            expect(a.copy(chat = null), b.copy(chat = null), null)
        }
    }

    @Test fun noNewCallsOrReplacementVerdicts() = runBlocking {
        val court = CourtComparison(TestVerbs.lemmas, TestVerbs.vectors, DirectJudgeDirections.Parsed.Bad("без сита"))
        for (x in "1234?") for (y in "1234?") {
            val digits = "$x$y"
            val calls = mutableListOf<String>()
            val llm = object : MemoryJudge.Llm {
                override suspend fun answer(system: String, request: String): String {
                    check(system == MemoryJudge.SYSTEM)
                    calls.add(request)
                    return digits[calls.lastIndex].toString()
                }
            }
            val a = first.content
            val b = second.content
            val original = court.compare(a, b, CourtStudy.may, null, llm)
            val changed = court.explain(original, a, b, CourtStudy.may, true)
            check(original.person == if (digits == "11") Note.ASK else null)
            check(changed.person == if (digits == "11") Note.SAME else null)
            check(original.judgement === changed.judgement)
            check(court.explain(changed, a, b, CourtStudy.may, false) == original)
            check(calls == listOf(MemoryJudge.request(a, b), MemoryJudge.request(b, a)))
        }
    }
}
