package com.uroboros.memory.judge.lab

import com.uroboros.memory.RiskTrigger
import com.uroboros.memory.judge.JudgeSieve
import com.uroboros.memory.nav.ForeignSpeech
import com.uroboros.memory.nav.Meaning
import com.uroboros.memory.nav.PersonForm
import com.uroboros.memory.nav.SemanticFeatures
import com.uroboros.memory.nav.TestVerbs
import com.uroboros.util.TextFold
import org.junit.Test

/** Отдельный разведочный набор. Здесь строго задан один говорящий, одно
 * действие в настоящий момент. У похожих глаголов может быть любой знак.
 * Проверяем только цену расширения списка, без обращения к движку. */
class CourtActionTest {
    private val semantic by lazy { SemanticFeatures(TestVerbs.vectors, TestVerbs.lemmas) }

    private fun predicate(text: String): SemanticFeatures.Word? {
        if (!ForeignSpeech.allOwn(text) || RiskTrigger.assertsNothing(text)) return null
        if (PersonForm.ofSentence(text) != setOf(PersonForm.Person.FIRST)) return null
        val form = Regex("""я (?:не )?([а-я]+)[.!]?""").matchEntire(TextFold.fold(text))
            ?.groupValues?.get(1) ?: return null
        val verb = TestVerbs.lemmas.analyze(form).filter {
            it.partOfSpeech == "VERB" && it.tags.containsAll(listOf("1per", "sing", "pres"))
        }.map { it.lemma }.distinct().singleOrNull() ?: return null
        return SemanticFeatures.Word(form, verb, TestVerbs.vectors.vector(verb), false, false)
    }

    private fun similar(a: String, b: String): Boolean {
        val x = predicate(a) ?: return false
        val y = predicate(b) ?: return false
        // Одна и та же мерка для сравнения со способом по существительным.
        // Для глаголов порог не калибровали.
        return semantic.score(x, y) >= Meaning.NOUN_CLOSE
    }

    @Test fun testAnotherSetBeforeAnyModelCalls() {
        val old = Triple(PersonForm.verbs, PersonForm.words, PersonForm.lemmas)
        try {
            TestVerbs.install()
            val cases = listOf(
                Triple("Я стою.", "Я сижу.", "Я жду."),
                Triple("Я смеюсь.", "Я не смеюсь.", "Я улыбаюсь."),
                Triple("Я бегу.", "Я стою.", "Я дышу."),
                Triple("Я рисую.", "Я не рисую.", "Я смотрю."),
                Triple("Я читаю.", "Я не читаю.", "Я учусь."),
                Triple("Я грущу.", "Я не грущу.", "Я тоскую."),
                Triple("Я слышу.", "Я не слышу.", "Я слушаю."),
                Triple("Я ем.", "Я не ем.", "Я жую."),
                Triple("Я еду.", "Я не еду.", "Я возвращаюсь."),
                Triple("Я плыву.", "Я не плыву.", "Я ныряю."),
                Triple("Я пою.", "Я молчу.", "Я танцую."),
                Triple("Я вижу.", "Я не вижу.", "Я наблюдаю."),
                Triple("Я вдыхаю.", "Я выдыхаю.", "Я стою."),
                Triple("Я засыпаю.", "Я просыпаюсь.", "Я лежу."),
                Triple("Я поднимаюсь.", "Я спускаюсь.", "Я иду."),
                Triple("Я останавливаюсь.", "Я не останавливаюсь.", "Я торможу."),
            )
            for (bad in listOf("Он стоит.", "Я стоял.", "Буду стоять.", "Я стою?", "Ты стоишь.",
                "Пётр: Я стою.", "Я стою на улице.", "Я встану.", "Я стою. Я думаю."))
                check(predicate(bad) == null)
            fun counts(pairs: List<Pair<String, String>>): Pair<Int, Int> {
                val missed = pairs.filter { (a, b) -> JudgeSieve.ring(a, b) == null }
                val extra = missed.count { (a, b) ->
                    val hit = similar(a, b)
                    check(hit == similar(b, a))
                    hit
                }
                return (pairs.size - missed.size) to extra
            }
            val disputes = counts(cases.map { it.first to it.second })
            val others = counts(cases.map { it.first to it.third })
            val pool = cases.flatMapIndexed { i, row -> cases.take(i).map { row.first to it.first } }
            val background = counts(pool)
            check(disputes == (8 to 5) && others == (0 to 9) && background == (0 to 5))
            println("M04 действия. Слова и добавка. Споры $disputes, совместимые $others, фон $background из ${pool.size}.")
        } finally {
            PersonForm.verbs = old.first
            PersonForm.words = old.second
            PersonForm.lemmas = old.third
        }
    }
}
