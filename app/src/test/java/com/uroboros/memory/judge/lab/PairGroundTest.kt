package com.uroboros.memory.judge.lab

import com.uroboros.memory.judge.lab.AdvanceQueue.Kind
import com.uroboros.memory.judge.lab.AdvanceQueue.Mode
import com.uroboros.memory.judge.lab.AdvanceQueue.PairId
import com.uroboros.memory.judge.lab.AdvanceQueue.Past
import com.uroboros.memory.judge.lab.PairGround.Basis
import com.uroboros.memory.judge.lab.PredicateStudy.Line
import com.uroboros.memory.nav.TestVerbs
import org.junit.Test

class PairGroundTest {
    private val key = StreamKey("автор", "диалог", "предмет")
    private val ground = PairGround(TestVerbs.lemmas)

    private fun expect(x: String, y: String, result: Basis?) {
        val a = Line(x, key)
        val b = Line(y, key)
        check(ground.predict(a, b, true, true) == result) { "$x / $y" }
        check(ground.predict(b, a, true, true) == result)
        if (result == Basis.PROPERTY || result == Basis.RANGE) {
            check(ProbeOrder.compatible(x, y) && ProbeOrder.compatible(y, x))
        }
        check(ground.predict(a, b.copy(stream = key.copy(author = "другой")), true, true) == null)
        for (unknown in listOf(false, null)) {
            check(ground.predict(a, b, unknown, true) == null)
            check(ground.predict(a, b, true, unknown) == null)
        }
    }

    @Test fun exactScopeAndDictionary() {
        expect("Код верен.", "Код неверен.", Basis.PROPERTY)
        expect("Мне удобно.", "Мне неудобно.", Basis.STATE)
        for (other in listOf("Он неверен.", "Код не верен.", "Код неверен?", "Код неверен вчера.",
                "Код не записан.", "«Код неверен»", "Код неверен. Поправка.")) {
            expect("Код верен.", other, null)
        }
        expect("Тебе удобно.", "Тебе неудобно.", null)
        expect("Код зокрум.", "Код незокрум.", null)
    }

    @Test fun compareOnlyDisjointBounds() {
        expect("Вес 7 кг.", "Вес 9 кг.", Basis.RANGE)
        expect("Вес ровно 7,5 кг.", "Вес меньше 7.50 кг.", Basis.RANGE)
        expect("Вес больше 7 кг.", "Вес не больше 7 кг.", Basis.RANGE)
        expect("Вес не меньше 8 кг.", "Вес не больше 7 кг.", Basis.RANGE)
        expect("Вес не меньше 7 кг.", "Вес не больше 7 кг.", null)
        expect("Вес больше 5 кг.", "Вес меньше 9 кг.", null)
        for (other in listOf("Вес 7000 г.", "Вес 7,000 кг.", "Вес меньше 9 кг.", "Вес не меньше 7 кг.",
                "Вес больше 6 кг.", "Вес 8 кг?", "Вес около 8 кг.", "Объём 8 кг.", "Вес 8 кг вчера.",
                "Вес 9999999999 кг.", "Вес 9 кг. Вес 7 кг.")) {
            expect("Вес 7 кг.", other, null)
        }
    }

    @Test fun evidenceIsNotASecondVoteForTheSameTopic() {
        val first = PairId(1, Kind.NOUN)
        val spare = PairId(2, Kind.NOUN)
        val range = PairId(3, Kind.NOUN, Basis.RANGE)
        val prior = Past(11, Kind.NOUN, true, Basis.RANGE)
        fun select(mode: Mode, vararg past: Past): List<PairId> {
            val window = AdvanceQueue.Window(AdvanceQueue.forecast(past.toList(), mode))
            listOf(first, spare, range).forEach(window::offer)
            return window.finish().rows
        }
        check(select(Mode.EVIDENCE) == listOf(first, range))
        check(select(Mode.REPEATED) == listOf(first, spare))
        check(select(Mode.REPEATED, prior) == listOf(first, range))
        check(select(Mode.REPEATED, prior.copy(basis = Basis.PROPERTY)) == listOf(first, spare))
        check(select(Mode.REPEATED, prior, prior.copy(conflict = null)) == listOf(first, spare))
        check(select(Mode.REPEATED, prior, prior.copy(root = 12, conflict = false)) == listOf(first, spare))
    }
}
