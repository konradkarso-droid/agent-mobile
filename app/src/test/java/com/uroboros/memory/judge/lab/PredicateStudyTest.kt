package com.uroboros.memory.judge.lab

import com.uroboros.memory.judge.lab.PredicateStudy.Line
import com.uroboros.memory.judge.lab.PredicateStudy.Pick
import com.uroboros.memory.nav.TestVerbs
import org.junit.Test

class PredicateStudyTest {
    private val key = StreamKey("автор", "чат", "тема")
    private val study = PredicateStudy(TestVerbs.lemmas)

    private fun expect(x: Line, y: Line, sameMoment: Boolean?, result: Pick) {
        check(study.pick(x, y, sameMoment) == result)
        check(study.pick(y, x, sameMoment) == result)
    }

    @Test fun timeAndRecipientAreIndependentOfWording() {
        val a = Line("Тебе сейчас удобно.", key, "А")
        val b = Line("ТЕБЕ СЕЙЧАС НЕУДОБНО!", key, "А")
        expect(a, b, true, Pick.CANDIDATE)
        expect(a, b, null, Pick.WHEN)
        expect(a, b, false, Pick.PASS)
        expect(a, b.copy(listener = "Б"), true, Pick.PASS)
        expect(a, b.copy(listener = null), true, Pick.WHO)
        expect(a.copy(listener = " "), b.copy(listener = null), null, Pick.WHO)
        for (other in listOf(key.copy(author = "Б"), key.copy(conversation = "Б"), key.copy(topic = "Б"))) {
            expect(a, b.copy(stream = other), true, Pick.PASS)
        }
    }

    @Test fun noGuessFromPrefixOrFragments() {
        val a = Line("Мне удобно.", key)
        expect(a, Line("Мне неудобно.", key), true, Pick.CANDIDATE)
        for (text in listOf("Мне неудобно?", "Мне не неудобно.", "Мне очень неудобно.",
                "Мне неудобно вчера.", "Мне неудобно. Поправка.", "«Мне неудобно»",
                "Тебе неудобно.", "Мне не удобно.", "Мне неудобно в кресле.")) {
            expect(a, Line(text, key), true, Pick.PASS)
        }
        for (word in listOf("когда", "неважно", "сплю", "зокрумо", "окно", "ясен")) {
            expect(Line("Мне $word", key), Line("Мне не$word", key), true, Pick.PASS)
        }
    }
}
