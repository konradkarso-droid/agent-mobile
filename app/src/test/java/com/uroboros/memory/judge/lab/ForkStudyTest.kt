package com.uroboros.memory.judge.lab

import com.uroboros.memory.judge.MemoryJudge
import com.uroboros.memory.nav.PersonForm
import com.uroboros.memory.nav.TestVerbs
import kotlinx.coroutines.runBlocking
import org.junit.Test

class ForkStudyTest {
    @Test fun noDecisionsByMeter() {
        val vote = MemoryJudge.Judgement('1', '1', MemoryJudge.Verdict.DISPUTE)
        fun checkReading(x: Double?) = ForkStudy.Reading(vote, emptyList(), ForkMeter.Reading("учебное", x))
        for (x in listOf(null, 0.5, 1.0, Double.NaN, -0.5)) check(!checkReading(x).caution)
        val weak = checkReading(0.4999)
        check(weak.extra && weak.vote === vote)
        check(!weak.copy(context = listOf(ContextReview.Axis.WHEN)).extra)
        for ((a, b) in listOf('1' to '2', '2' to '1', '4' to '4', '2' to '2', '1' to null)) {
            val result = MemoryJudge.Judgement(a, b, MemoryJudge.verdictOf(a, b))
            val read = weak.copy(vote = result)
            check(!read.extra && !read.caution && read.vote === result)
        }
    }

    @Test fun agentFirstOwnerSecond() = runBlocking {
        val saved = Triple(PersonForm.verbs, PersonForm.words, PersonForm.lemmas)
        try {
            TestVerbs.install()
            val court = ShadowCourt(TestVerbs.lemmas)
            val a = "Я сегодня пишу письмо."
            val meter = ForkMeter.Reading("учебное", 0.01)
            suspend fun verify(b: String, expected: List<ContextReview.Axis>) {
                val calls = mutableListOf<String>()
                val llm = object : MemoryJudge.Llm {
                    override suspend fun answer(system: String, request: String): String {
                        check(system == MemoryJudge.SYSTEM)
                        calls.add(request)
                        return "1"
                    }
                }
                val result = ForkStudy.read(a, b, court, llm, meter)
                check(calls == listOf(MemoryJudge.request(a, b), MemoryJudge.request(b, a)))
                check(result.vote.verdict == MemoryJudge.Verdict.DISPUTE)
                check(result.context == expected) { "$b: ${result.context}" }
                check(result.extra == expected.isEmpty())
            }
            verify("Ты сегодня не пишешь письмо.", emptyList())
            verify("Ты вчера не писал письмо.", listOf(ContextReview.Axis.WHEN))
            verify("Ты сегодня не пишешь доклад.", listOf(ContextReview.Axis.WHAT))
            verify("Я сегодня не пишу письмо.", listOf(ContextReview.Axis.WHO))
        } finally {
            PersonForm.verbs = saved.first
            PersonForm.words = saved.second
            PersonForm.lemmas = saved.third
        }
    }
}
