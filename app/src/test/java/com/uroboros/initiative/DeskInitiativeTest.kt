package com.uroboros.initiative

import com.uroboros.initiative.DeskInitiative.Kind
import com.uroboros.memory.desk.Promises
import com.uroboros.memory.dream.CuriosityFollowUp
import com.uroboros.memory.dream.Gaps
import com.uroboros.memory.dream.SelfClaim
import org.junit.Assert.*
import org.junit.Test

class DeskInitiativeTest {
    private val now = 5 * Promises.TERM_MS
    private val promise = Promises.Promise("Проверю колодку рубанка.", "Проверь колодку рубанка.",
        now - CuriosityFollowUp.MIN_AGE_MS, false)
    private val turn = Gaps.Turn("Из какого дерева сделана колодка моего рубанка?",
        "Не могу сказать, из какого дерева колодка рубанка.", 1)
    private val reply = DeskInitiative.Reply(turn, emptyList(), true)

    @Test fun oneNewGapCanOfferALocalLookup() {
        val offer = DeskInitiative.choose(reply, listOf(promise), "night", now)!!
        assertEquals(Kind.GAP, offer.kind)
        assertEquals(turn.question, offer.query)
        assertNull(offer.promise)
        assertEquals(offer.identity, DeskInitiative.choose(reply.copy(before = Gaps.of(listOf(turn))),
            emptyList(), null, now)!!.identity)
    }

    @Test fun pastAnswerTakesPriorityAndCannotTriggerASearch() {
        val answer = "Колодка рубанка не деревянная."
        val history = Gaps.of(listOf(turn, Gaps.Turn(answer, "Спасибо.", 1)))
        val offer = DeskInitiative.choose(reply.copy(before = history), listOf(promise), "night", now)!!
        assertEquals(Kind.RECALL, offer.kind)
        assertTrue(answer in offer.detail)
        assertTrue(turn.answer in offer.detail)
        assertNull(offer.query)
    }

    @Test fun noLookupForAPersonARefusalAnAskedQuestionOrAnUnreadArchive() {
        val asked = turn.copy(answer = turn.answer + " А из чего колодка рубанка?")
        val personal = Gaps.Turn("Что знаешь обо мне?", "В моих записях нет информации о вас.", 1)
        for (case in listOf(reply.copy(before = null), reply.copy(searchAllowed = false),
            reply.copy(turn = personal), reply.copy(turn = asked), reply.copy(before = Gaps.of(listOf(asked))),
            reply.copy(turn = turn.copy(answer = "Не знаю.")))) {
            assertNull(DeskInitiative.choose(case, emptyList(), null, now))
        }
    }

    @Test fun unsupportedStatementIsPresentedForReviewOnly() {
        val claim = SelfClaim.Claim("Мне снился рубанок.", SelfClaim.Kind.DREAM, setOf("рубанок"))
        val found = SelfClaim.Unsupported(claim, listOf("рубанок"))
        val offer = DeskInitiative.choose(reply.copy(unsupported = found), listOf(promise), "night", now)!!
        assertEquals(Kind.CLAIM, offer.kind)
        assertTrue(claim.sentence in offer.detail)
        assertNull(offer.query)
    }

    @Test fun onlyPersonalMatureScreenPromiseIsEligible() {
        val chat = Promises.To("ему", "с ним", "группа", "chat:123")
        for (p in listOf(promise.copy(to = chat), promise.copy(together = true), promise.copy(asked = null),
            promise.copy(at = now - Promises.TERM_MS - 1), promise.copy(at = promise.at + 1), promise.copy(at = now + 1))) {
            assertNull(DeskInitiative.choose(null, listOf(p), null, now))
        }
        val offer = DeskInitiative.choose(null, listOf(promise), "night", now)!!
        assertEquals(Kind.PROMISE, offer.kind)
        assertEquals(promise, offer.promise)
        assertNull(offer.query)
    }

    @Test fun seenPromiseDoesNotHideCuriosityOrDrainBacklog() {
        val list = listOf(promise, promise.copy(at = promise.at - 1))
        val next = DeskInitiative.choose(null, list, "42/7,8", now) { it == promise }
        assertEquals(Kind.CURIOSITY, next?.kind)
        assertNull(DeskInitiative.choose(null, list, null, now) { it == promise })
    }

    @Test fun curiosityRequiresAReadySourceAndDoesNotCarryTheRecords() {
        assertNull(DeskInitiative.choose(null, emptyList(), null, now))
        val first = DeskInitiative.choose(null, emptyList(), "42/7,8", now)!!
        assertEquals(Kind.CURIOSITY, first.kind)
        assertFalse("42/7,8" in first.detail)
        assertNull(first.query)
        assertNotEquals(first.identity, DeskInitiative.choose(null, emptyList(), "43/7,8", now)!!.identity)
    }

    @Test fun ownTroubleCanInviteOneGroundedTestChange() = kotlinx.coroutines.runBlocking {
        var reads = 0
        suspend fun offer(text: String, previous: String? = null, recent: List<String> = emptyList(),
                          score: Int = 0, proof: Boolean = true) =
            DeskInitiative.suggestTest(text, previous, recent, { score }) { owner, helper ->
                reads++
                if (proof) com.uroboros.project.ProjectStudy.TestChange("id", "$owner.$helper ") else null
            }
        val trouble = "Кузница застряла на ремонте кода."
        val again = "Кузница снова застряла на ремонте кода."
        assertNull(offer(trouble))
        assertNull(offer(again, score = -1))
        assertNull(offer(again, "Что случилось?"))
        for (text in listOf("Он сказал «$again»", "Кузница снова застряла на ремонте кода?",
            "Кузница больше не застревает на ремонте кода.", "Не предлагай правки. $again",
            "Ты опять путаешь автора цитаты.", "Кузница работает.", "Ты снова ошибаешься при ремонте машины.",
            "Агент опять не путает автора.", "Кузница снова застряла на ремонте https://example.org"))
            assertNull(text, offer(text, score = 1))
        assertEquals(0, reads)
        assertNull(offer(again, proof = false))
        val next = requireNotNull(offer(again))
        assertEquals(Kind.TEST_CHANGE, next.kind)
        assertEquals(CuriosityFollowUp.Check.REPAIR, next.check)
        assertTrue("ForgeRepair.rejection" in next.detail)
        assertNotNull(next.outcome)
        assertTrue("на двух учебных входах" in next.detail)
        assertFalse(again in next.detail)
        assertNull(next.query)
        assertNull(next.promise)
        assertEquals(next, offer(trouble, recent = listOf(trouble)))
        assertNull(offer(trouble, recent = listOf(trouble) + List(4) { "Другая тема." }))
        assertEquals(next, offer(trouble, score = 1))
        assertEquals(CuriosityFollowUp.Check.SPEAKER, offer("Ты снова путаешь автора сообщения.")?.check)
        assertEquals(CuriosityFollowUp.Check.QUOTE, offer("Агент опять путает чужую речь.")?.check)
    }
}

class LocalToolsTest {
    private val body = LocalTools.Tool.BODY
    private val forge = LocalTools.Tool.FORGE
    private val both = "Кузница снова зависла и телефон нагрелся."
    private fun choose(text: String, preferred: LocalTools.Tool? = null, missed: LocalTools.Tool? = null) =
        LocalTools.initiative(text, null, emptyList(), { if (it == preferred) 1 else 0 }, { it == missed })

    @Test fun ordinaryQuestionsReachReadOnlyTools() {
        for ((text, expected) in mapOf(
            "Ты можешь исследовать себя?" to LocalTools.Tool.SELF,
            "Посмотри, как ты устроен." to LocalTools.Tool.SELF,
            "Как в твоём коде работает Кузница?" to forge,
            "Исследуй себя и посмотри, почему не работает Кузница." to forge,
            "Как в твоём коде работает любопытство?" to LocalTools.Tool.INTEREST,
            "Ты на связи?" to body, "Ты не перегреваешься?" to body,
            "Сколько у тебя заряда?" to body))
            assertEquals(text, LocalTools.Choice.Read(expected), LocalTools.request(text))
    }

    @Test fun ownerVetoAndOtherVoicesDominateInterest() {
        for (text in listOf("Он сказал «Ты на связи?»", "Не исследуй себя", "Как ты получил заряд бодрости?",
            "Сколько у тебя температура воды?", "Проверь свой код, но ничего не проверяй",
            "Если ты можешь исследовать себя?", "Как в твоём коде работает Кузница? https://example.org",
            "Мама сказала, что ты на связи.", "Исправь свой код", "Кузница снова зависла. Не смотри.",
            "Проверь свой код." + " ещё".repeat(1100) + " Не надо.")) {
            assertNull(text, LocalTools.request(text))
            assertNull(text, choose(text, forge))
        }
    }

    @Test fun aReportedFailureDoesNotDependOnModelToolCalls() {
        assertEquals(LocalTools.Choice.Read(forge), LocalTools.withoutModel("Кузница зависла."))
        assertEquals(LocalTools.Choice.Read(body), LocalTools.withoutModel("Телефон перегревается."))
        for (text in listOf("Он сказал «Кузница зависла».", "Кузница зависла, не проверяй.",
            "Установи программу.", "Кузница работает.", "Скачай проект, Кузница зависла.")) {
            assertNull(text, LocalTools.withoutModel(text))
        }
    }

    @Test fun tiedLocalReadsHaveAnAutomaticOrder() {
        val options = LocalTools.Choice.Ask(listOf(forge, body, forge))
        assertEquals(listOf(body, forge), LocalTools.ordered(options, { 0 }, { false }))
        assertEquals(listOf(forge, body), LocalTools.ordered(options, { if (it == forge) 1 else 0 }, { false }))
        assertEquals(listOf(forge, body), LocalTools.ordered(options, { 0 }, { it == body }))
        assertEquals(listOf(body), LocalTools.ordered(LocalTools.Choice.Read(body), { -1 }, { true }))
    }

    @Test fun cautiousTieAndUsefulFeedback() {
        val ask = choose(both) as LocalTools.Choice.Ask
        assertEquals(setOf(forge, body), ask.options.toSet())
        assertNull(LocalTools.resolve("Не проверяй", ask.options))
        assertNull(LocalTools.resolve("зеркало", ask.options))
        assertEquals(LocalTools.Choice.Read(forge), LocalTools.resolve("Кузницу", ask.options))
        assertEquals(LocalTools.Choice.Read(body), choose(both, body))
        assertEquals(LocalTools.Choice.Read(forge), choose(both, missed = body))
        assertNull(choose("Кузница зависла."))
        assertNull(choose("Кузница снова зависла.", missed = forge))
        assertEquals(LocalTools.Choice.Read(forge), choose("Кузница зависла.", forge))
        assertNull(LocalTools.initiative(both, "Что случилось?", emptyList(), { 1 }, { false }))
    }

    @Test fun declineOnlyAnswersPendingQuestion() {
        for (text in listOf("Не надо", "Нет, не надо.", "Отбой!", " Не проверяй. ", "Отмена", "нет")) {
            assertTrue(text, LocalTools.declines(text))
            assertNull(text, LocalTools.request(text))
            assertNull(text, LocalTools.resolve(text, listOf(forge, body)))
        }
        for (text in listOf("Нет?", "«не надо»", "Нет, проверь Кузницу", "Не надо. Как дела?",
            "Он сказал не проверяй", "Приборы", "Нет" + " ".repeat(120)))
            assertFalse(text, LocalTools.declines(text))
    }

    @Test fun wholeLongMessageMatters() {
        val msg = "Ты снова путаешь автора сообщения. " + "Это происходит в группе. ".repeat(20)
        assertEquals(CuriosityFollowUp.Check.SPEAKER, CuriosityFollowUp.interest(msg, null, emptyList()) { 0 })
        assertNull(CuriosityFollowUp.interest(msg + "Не предлагай правок.", null, emptyList()) { 1 })
    }
}
