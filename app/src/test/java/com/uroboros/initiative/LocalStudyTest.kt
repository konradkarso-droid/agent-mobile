package com.uroboros.initiative

import com.uroboros.memory.dream.Gaps
import com.uroboros.memory.dream.Mirror
import com.uroboros.memory.dream.MirrorVariant
import com.uroboros.memory.nav.LemmaDictionary
import org.junit.Assert.*
import org.junit.Test

class LocalStudyTest {
    private val turn = Gaps.Turn("Какая колодка рубанка?", "Не знаю, какая колодка рубанка.", 1)
    private fun variant(text: String, excluded: String = "") = MirrorVariant(
        nightAt = 1, kind = "NEXT", text = text, fromTurn = 1, toTurn = 3,
        excludedStems = excluded, repliesSeen = Mirror.CHECK_WINDOW,
    )

    @Test fun oneSessionTwoStepsNoWorkAfterExpiryOrClockRollback() {
        assertNull(LocalStudy.next(0, 100, false, false))
        assertNull(LocalStudy.next(100, 99, false, false))
        assertNull(LocalStudy.next(100, 100 + LocalStudy.TERM, true, false))
        assertEquals(LocalStudy.Step.MIRROR, LocalStudy.next(100, 100, false, false))
        assertEquals(LocalStudy.Step.GAP, LocalStudy.next(100, 101, true, false))
        assertNull(LocalStudy.next(100, 102, true, true))
    }

    @Test fun missedImpossibleAndUnfinishedPredictionsAreDifferent() {
        val ok = variant("Деревянная колодка рубанка")
        val impossible = ok.copy(excludedStems = Mirror.joinStems(
            com.uroboros.memory.RiskTrigger.significantStems(ok.text)))
        val rows = listOf(ok, impossible, variant("Рубанок"), ok.copy(repliesSeen = 1),
            ok.copy(fulfilledAt = 2, repliesSeen = 1))
        assertEquals(LocalStudy.Score(4, 2, 1, 0), LocalStudy.mirror(rows))
        assertEquals(1, LocalStudy.mirror(listOf(impossible.copy(fulfilledAt = 2))).inconsistent)
        assertEquals(0, LocalStudy.mirror(emptyList()).closed)
        assertEquals(LocalStudy.VARIANTS, LocalStudy.mirror(List(500) { ok }).closed)
    }

    @Test fun oneReplyCanSettleSeveralPredictionsButCountsOnce() {
        val hit = variant("Деревянная колодка рубанка").copy(fulfilledAt = 42L)
        val score = LocalStudy.mirror(listOf(hit, hit.copy(nightAt = 2L), hit.copy(fulfilledAt = 43L)))
        assertEquals(3, score.hits)
        assertEquals(2, score.replyEvents)
        assertTrue("моментов ответа с совпадением 2" in score.report())
    }

    @Test fun skipClosedPersonalAskedAndForbidden() {
        assertNotNull(LocalStudy.topic(listOf(turn)) { false })
        assertNull(LocalStudy.topic(listOf(turn)) { true })
        assertNull(LocalStudy.topic(listOf(turn, Gaps.Turn("Колодка рубанка деревянная.", "Спасибо.", 1))) { false })
        assertNull(LocalStudy.topic(listOf(Gaps.Turn("Что знаешь обо мне?", "Нет информации о вас.", 1))) { false })
        assertNull(LocalStudy.topic(listOf(turn.copy(answer = turn.answer + " А какая колодка рубанка?"))) { false })
        assertNull(LocalStudy.topic(listOf(turn) + List(LocalStudy.TURNS) { Gaps.Turn("Что?", "Да.", 1) }) { false })
    }

    @Test fun reviewKeepsTheOriginalOpenQuestionButNeverRevivesAClosedOne() {
        val newer = Gaps.Turn("Какая рукоятка молотка?", "Не знаю, какая рукоятка молотка.", 1)
        val turns = listOf(turn, newer)
        assertEquals(newer.question, LocalStudy.topic(turns) { false }?.question)
        fun review(rows: List<Gaps.Turn>) = LocalStudy.topic(rows, reviewOf = turn.question) { false }
        assertEquals(turn.question, review(turns)?.question)
        assertNull(review(listOf(newer)))
        assertNull(review(turns + Gaps.Turn("Колодка рубанка деревянная.", "Спасибо.", 1)))
        assertNull(review(turns + List(LocalStudy.TURNS) { newer }))
        assertNull(LocalStudy.topic(turns, reviewOf = turn.question) { it == turn.question })
        assertNull(review(listOf(turn.copy(answer = turn.answer + " А какая колодка рубанка?"), newer)))
    }

    @Test fun twoHostsAndDifferentExcerptsAreRequired() {
        val topic = LocalStudy.topic(listOf(turn)) { false }!!
        val a = LocalStudy.Page("https://a.example/doc", "Колодка рубанка бывает деревянной.")
        val b = LocalStudy.Page("https://b.example/doc", "Колодка рубанка бывает металлической.")
        val pages = listOf(a, b.copy(url = "https://www.a.example/test"), a.copy(url = "https://c.example"),
            b.copy(url = "file:///test"), b.copy(body = "Колодка бывает разной."), b)
        val hits = LocalStudy.compare(topic, pages)
        assertEquals(listOf(a.url, b.url), hits.matches.map { it.url })
        assertTrue("остаётся открытым" in LocalStudy.report(topic, hits))
        assertEquals(1, LocalStudy.compare(topic, List(LocalStudy.PAGES) { a } + b).matches.size)
        assertTrue(LocalStudy.compare(topic, emptyList()).matches.isEmpty())
    }

    @Test fun exactExperienceMovesTwoChecksWithoutHidingOtherSources() {
        val topic = requireNotNull(LocalStudy.topic(listOf(turn)) { false })
        val noise = List(4) { LocalStudy.Page("https://x.example/$it", "Другое предложение. ".repeat(120)) }
        val a = LocalStudy.Page("https://a.example", "Колодка рубанка из дерева.")
        val b = LocalStudy.Page("https://b.example", "Колодка рубанка из металла.")
        val pages = noise + a + b
        val first = LocalStudy.compare(topic, pages)
        val order = requireNotNull(first.order)
        assertFalse("example" in order || "Колодка" in order)
        assertEquals(6, first.inspected)
        val next = LocalStudy.compare(topic, pages, order = order, previousBest = 2)
        assertEquals(first.matches, next.matches)
        assertEquals(2, next.inspected)
        assertTrue(next.reordered)
        assertFalse(next.stalled)
        assertEquals(order, next.order)
        assertNull(LocalStudy.compare(topic, pages, rememberOrder = false).order)
        assertFalse(LocalStudy.compare(topic, listOf(a, b) + noise, order = order).reordered)
        assertNull(LocalStudy.compare(topic, listOf(a, b) + noise).order)
        val cheap = noise.map { it.copy(body = "Отвлечённая мысль.") } + a + b
        assertNull(LocalStudy.compare(topic, cheap, order = order).order)
        assertFalse(LocalStudy.compare(topic, cheap, order = order).reordered)
        assertFalse(LocalStudy.compare(topic, pages, "тупик", order).reordered)
        assertFalse(LocalStudy.compare(topic.copy(question = "Что ещё?"), pages, order = order).reordered)
        val changed = LocalStudy.compare(topic, noise + a + b.copy(body = a.body), order = order)
        assertFalse(changed.reordered)
        assertNull(changed.order)
        assertEquals(1, changed.matches.size)
        assertEquals(1, LocalStudy.compare(topic, noise + a + a + b, order = order).matches.size)
    }

    @Test fun checkingTwoEarlierPositionsNeverIncreasesTheNumberOfInspectedPages() {
        val topic = requireNotNull(LocalStudy.topic(listOf(turn)) { false })
        for (repeats in listOf(1, 120)) {
            var direct = 0
            var guided = 0
            for (left in 0..5) for (right in 0..5) {
                if (left == right) continue
                val pages = List(6) { index -> when (index) {
                    left -> LocalStudy.Page("https://a.example", "Колодка рубанка из дерева.")
                    right -> LocalStudy.Page("https://b.example", "Колодка рубанка из металла.")
                    else -> LocalStudy.Page("https://c.example/$index", "Материал о ремонте дома. ".repeat(repeats))
                } }
                val plain = LocalStudy.compare(topic, pages)
                val again = LocalStudy.compare(topic, pages, order = plain.order, previousBest = 2)
                assertEquals(plain.matches, again.matches)
                assertTrue(again.inspected <= plain.inspected)
                direct += plain.inspected
                guided += again.inspected
            }
            assertEquals(140, direct)
            assertEquals(if (repeats == 1) 140 else 60, guided)
        }
    }

    @Test fun changeScaleOnceAtAStallAndNeverCountAClueAsProof() {
        val topic = requireNotNull(LocalStudy.topic(listOf(turn)) { false })
        val a = LocalStudy.Page("https://a.example", "Колодка рубанка из дерева.")
        val b = LocalStudy.Page("https://b.example", "Колодка деревянная. У рубанка есть нож.")
        val result = LocalStudy.compare(topic, listOf(a, b), previousBest = 1)
        assertTrue(result.stalled)
        assertEquals(b.body, result.lead?.quote)
        assertEquals(1, result.matches.size)
        assertTrue("остаётся открытым" in LocalStudy.report(topic, result))
        assertNull(LocalStudy.compare(topic, listOf(a, b), previousBest = 0).lead)
        assertNull(LocalStudy.compare(topic, listOf(a, b.copy(url = a.url)), previousBest = 1).lead)
        assertNull(LocalStudy.compare(topic, listOf(b.copy(body = b.body.replace(". ", ".\n"))), previousBest = 0).lead)
        assertNull(LocalStudy.compare(topic, listOf(b.copy(url = "file:///x")), previousBest = 0).lead)
        assertNull(LocalStudy.compare(topic, emptyList(), previousBest = 0).lead)
        assertNull(LocalStudy.compare(topic, listOf(b)).lead)
    }

    @Test fun previousDeadEndChangesOrderOnlyAfterSeeingTheCopyAgain() {
        val topic = requireNotNull(LocalStudy.topic(listOf(turn)) { false })
        val a = LocalStudy.Page("https://a.example", "Колодка рубанка из дерева.")
        val b = a.copy(url = "https://b.example", body = a.body.uppercase())
        val c = LocalStudy.Page("https://c.example", "Колодка рубанка из металла.")
        val alternative = c.copy(url = "https://www.a.example/another")
        val failed = LocalStudy.compare(topic, listOf(a, b))
        val key = requireNotNull(failed.blocked)
        assertEquals(1, failed.matches.size)
        assertTrue("копии" in LocalStudy.report(topic, failed))
        assertFalse("рубанка" in key)
        val pages = listOf(a, b, alternative, c)
        fun paths(result: LocalStudy.Evidence) = result.matches.map { it.url }
        val direct = listOf(a.url, c.url)
        assertEquals(direct, paths(LocalStudy.compare(topic, pages)))
        val learned = LocalStudy.compare(topic, pages, key)
        assertTrue(learned.recalled)
        assertEquals(listOf(alternative.url, b.url), paths(learned))
        assertTrue("остаётся открытым" in LocalStudy.report(topic, learned))
        assertEquals(direct, paths(LocalStudy.compare(topic.copy(question = "Другая тема?"), pages, key)))
        assertEquals(direct, paths(LocalStudy.compare(topic, pages - b, key)))
        assertEquals(direct, paths(LocalStudy.compare(topic, pages - alternative, key)))
        assertTrue(LocalStudy.compare(topic, emptyList(), key).matches.isEmpty())
        assertNull(LocalStudy.compare(topic, pages - b - c, key).blocked)
    }

    @Test fun replacementNeedsAllStemsAndMustStayInTheSameSample() {
        val topic = requireNotNull(LocalStudy.topic(listOf(turn)) { false })
        val a = LocalStudy.Page("https://a.example", "Колодка рубанка из дерева.")
        val b = a.copy(url = "https://b.example")
        val alternative = a.copy(body = "Колодка рубанка из металла.")
        val key = requireNotNull(LocalStudy.compare(topic, listOf(a, b)).blocked)
        val pages = listOf(a, b, alternative.copy(body = "Колодка из металла."),
            alternative.copy(body = " ".repeat(LocalStudy.CHARS) + alternative.body),
            alternative.copy(url = "file:///example"), alternative.copy(url = "https://user@a.example"))
        for (prior in listOf(null, key)) {
            assertEquals(1, LocalStudy.compare(topic, pages + alternative, prior).matches.size)
            assertEquals(1, LocalStudy.compare(topic, listOf(a, alternative.copy(url = "https://www.a.example.")), prior).matches.size)
            assertTrue(LocalStudy.compare(topic.copy(subject = emptySet()), pages, prior).matches.isEmpty())
        }
    }

    /** Перебор всех троек страниц с двумя текстами. Эталон строится по
     * исходным меткам сайтов и текстов, без парсера и порядка обхода агента. */
    @Test fun pairsAgreeWithIndependentLabelsAcross250Samples() {
        val topic = requireNotNull(LocalStudy.topic(listOf(turn)) { false })
        val rows = listOf("", "A", "B", "AB", "BA")
        val texts = mapOf('A' to "Колодка рубанка деревянная", 'B' to "Колодка рубанка металлическая")
        var possible = 0
        for (third in listOf("c", "a")) for (a in rows) for (b in rows) for (c in rows) {
            val hosts = listOf("a", "b", third)
            val labels = listOf(a, b, c)
            val pair = labels.indices.any { i -> labels.indices.any { j ->
                hosts[i] != hosts[j] && 'A' in labels[i] && 'B' in labels[j]
            } }
            if (pair) possible++
            val pages = labels.mapIndexed { i, body ->
                val host = if (i == 2 && third == "a") "www.a" else hosts[i]
                LocalStudy.Page("https://$host.example/$i", body.map { texts.getValue(it) }.joinToString(". "))
            }
            val result = LocalStudy.compare(topic, pages)
            val expected = if (pair) 2 else if (labels.all { it.isEmpty() }) 0 else 1
            assertEquals("$hosts $labels", expected, result.matches.size)
            if (pair) {
                val sites = result.matches.map { hosts[it.url.last().digitToInt()] }
                assertNotEquals(sites.first(), sites.last())
                assertEquals(texts.values.toSet(), result.matches.map { it.quote }.toSet())
            }
        }
        assertEquals(194, possible)
    }

    @Test fun ordinaryMissesAreSeparateFromUncheckableGuesses() {
        val report = LocalStudy.Score(128, 58, 0, 0).report()
        assertTrue("70" in report)
        assertTrue("58 из 128" in report)
        assertTrue("Совпадений — 0" in report)
        val conflict = LocalStudy.Score(1, 1, 1, 1).report()
        assertTrue("расходятся" in conflict)
        assertFalse("не совпало" in conflict)
    }

    @Test fun vagueQuestionDoesNotSendAnAdverbToTheIndex() {
        val vague = Gaps.Turn("Подскажи, когда точно это случилось?", "Не знаю точно, когда это случилось.", 1)
        assertTrue(Gaps.of(listOf(vague)).isNotEmpty())
        assertNull(LocalStudy.topic(listOf(vague)) { false })
        assertEquals(turn.question, LocalStudy.topic(listOf(turn, vague)) { false }?.question)
        assertNull(LocalStudy.topic(listOf(turn, vague)) { it == turn.question })
    }

    @Test fun sharedSubjectMustComeFromTheAdmissionAndMayBeOneName() {
        val dictionary = LemmaDictionary.read(sequenceOf(
            "LEM1", "T 1", "NOUN", "E 1", "||0", "P 1", "|0", "S 1", "0байкал 0",
        ))
        val lake = Gaps.Turn("Где точно Байкал?", "Не знаю, где точно Байкал.", 1)
        val topic = LocalStudy.topic(listOf(lake), dictionary) { false }!!
        assertEquals(listOf("байкал"), topic.terms)
        assertNull(LocalStudy.topic(listOf(lake.copy(answer = "Не знаю точно.")), dictionary) { false })
        assertTrue(LocalStudy.compare(topic, listOf(LocalStudy.Page("https://a.example", "Точно такие же условия."))).matches.isEmpty())
        val term = Gaps.Turn("Что такое Kotlin?", "Не знаю, что такое Kotlin.", 1)
        assertEquals(listOf("kotlin"), LocalStudy.topic(listOf(term)) { false }!!.terms)
    }

    @Test fun sourcesStayIdentifiableAndEncodedSeparatorsRemainEncoded() {
        val topic = LocalStudy.topic(listOf(turn)) { false }!!
        val url = "https://a.example/Рубанок"
        val reserved = "https://b.example/doc%2Fpage"
        val pages = listOf(
            LocalStudy.Page(java.net.URI(url).toASCIIString(), "Колодка рубанка из дерева."),
            LocalStudy.Page(reserved, "Колодка рубанка из металла."),
        )
        val report = LocalStudy.report(topic, LocalStudy.compare(topic, pages))
        assertTrue(url in report)
        assertTrue(reserved in report)
        assertTrue("колодка, рубанка" in report)
    }
}
