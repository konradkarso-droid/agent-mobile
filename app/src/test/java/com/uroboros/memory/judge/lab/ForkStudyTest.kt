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

    @Test fun challengeNeedsOneSharedActionAndTwoPossibleTimes() {
        val saved = Triple(PersonForm.verbs, PersonForm.words, PersonForm.lemmas)
        try {
            TestVerbs.install()
            val court = ShadowCourt(TestVerbs.lemmas)
            val agent = CourtStudy.row(1, "Я сейчас читаю вторую главу книги.").copy(
                source = com.uroboros.memory.SourceKind.AGENT_INFERRED.name)
            val reply = CourtStudy.row(2, "Вчера ты не читал вторую главу книги.")
            fun ask(first: String, second: String, expected: Boolean) {
                val a = agent.copy(content = first)
                val b = reply.copy(content = second)
                for ((x, y) in listOf(a to b, b to a)) {
                    check((court.actionTimeChallenge(x, y, "11", true) != null) == expected) { "$first / $second" }
                }
            }
            ask(agent.content, reply.content, true)
            ask("Я уже перевёл первую страницу инструкции.", "Вчера ты ещё не перевёл первую страницу инструкции.", true)
            ask("Я сейчас читаю статью.", "Вчера ты не читал статью.", false)
            ask("Я уже проверил отчёт.", "Ты вчера ещё не проверил отчёт.", true)
            ask("Я сегодня рисую карту.", "Вчера ты не рисовал карту.", true)
            ask("Я уже проверил отчёт.", "Ты ещё не проверил отчёт.", false)
            ask("Я вчера уже проверил отчёт.", "Ты вчера ещё не проверил отчёт.", false)
            ask("Я уже проверил отчёт.", "Ты вчера ещё не проверил план.", false)
            for (s in listOf(
                "Сейчас ты не читаешь вторую главу книги.",
                "Вчера я не читал вторую главу книги.",
                "Вчера ты не читал первую главу книги.",
                "Вчера ты не писал вторую главу книги.",
                "Вчера ты читал вторую главу книги.",
                "Вчера ты не читал вторую главу книги?",
                "Вчера и сегодня ты не читал вторую главу книги.",
                "Вчера ты не читал вторую главу книги, и сегодня тоже.",
            )) ask(agent.content, s, false)
            for (votes in listOf("22", "12", "21", "14", "44", "1?", "")) {
                check(court.actionTimeChallenge(agent, reply, votes, true) == null)
            }
            check(court.actionTimeChallenge(agent, reply, "11", false) == null)
            check(court.actionTimeChallenge(agent, reply.copy(source = agent.source), "11", true) == null)
            check(court.actionTimeChallenge(agent, reply.copy(reviewPending = true), "11", true) == null)
            check(court.actionTimeChallenge(agent, reply.copy(chat = "elsewhere"), "11", true) == null)
        } finally {
            PersonForm.verbs = saved.first
            PersonForm.words = saved.second
            PersonForm.lemmas = saved.third
        }
    }
}
