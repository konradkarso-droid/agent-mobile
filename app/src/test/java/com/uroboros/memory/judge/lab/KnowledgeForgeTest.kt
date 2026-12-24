package com.uroboros.memory.judge.lab

import com.uroboros.llm.GenerationEnd
import com.uroboros.llm.LayerRead
import com.uroboros.memory.judge.DirectJudge
import com.uroboros.memory.judge.DirectJudgeDirections
import com.uroboros.memory.judge.MemoryJudge
import com.uroboros.memory.judge.SieveDecision
import com.uroboros.memory.judge.lab.CourtBoards.Stop
import com.uroboros.memory.judge.lab.ForgeReview.Check
import com.uroboros.memory.judge.lab.ForgeReview.Proof
import com.uroboros.memory.judge.lab.KnowledgeForge.Stage
import com.uroboros.memory.nav.PersonForm
import com.uroboros.memory.nav.TestVerbs
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test

class KnowledgeForgeTest {
    private val saved = Triple(PersonForm.verbs, PersonForm.words, PersonForm.lemmas)
    private val root = listOf(File("."), File("..")).first { it.resolve("app/src/main/assets").isDirectory }
    private val raw = root.resolve("app/src/main/assets/${DirectJudge.ASSET}").readText()
    private val court by lazy {
        CourtComparison(TestVerbs.lemmas, TestVerbs.vectors, DirectJudgeDirections.parse(raw))
    }
    private val key = StreamKey("автор", "диалог", "тема")
    private val month = CourtStudy.may
    private val a = CourtStudy.row(1, "Я сегодня читаю книгу.")
    private val b = CourtStudy.row(2, "Ты вчера не читал газету.")
    private val example by lazy { CourtStudy.exampleLayer(raw) }
    private val up get() = LayerRead.Read(example.first)
    private val down get() = LayerRead.Read(example.second)
    private class Replies(val digits: String) : MemoryJudge.Llm {
        val prompts = mutableListOf<String>()
        override suspend fun answer(system: String, request: String): String {
            check(system == MemoryJudge.SYSTEM)
            prompts.add(request)
            return digits[prompts.lastIndex].toString()
        }
    }

    @Before fun init() = TestVerbs.install()
    @After fun reset() {
        PersonForm.verbs = saved.first
        PersonForm.words = saved.second
        PersonForm.lemmas = saved.third
    }

    private fun session(states: List<LayerRead>, llm: MemoryJudge.Llm, short: Boolean = true): KnowledgeForge {
        var index = 0
        return KnowledgeForge(court, ForkMeter.MODEL, llm, { _, _, _, _ -> states[index++] }, short, null)
    }

    @Test fun shortcutsAgreeWithFullEvenWhenOnlyReverseOrderKeeps() = runBlocking {
        for (x in listOf(up, down)) for (y in listOf(up, down)) {
            val series = listOf(up, up, down, down, up, down, x, y)
            val runs = listOf(false, true).map { short ->
                val replies = Replies("1113")
                val s = session(series, replies, short)
                s.submit(a, b, key, month)
                val result = s.submit(a.copy(id = 3), b, key, month)
                check((result.fast is SieveDecision.Drop) == (x.mean === example.second && y.mean === example.second))
                check(s.saved == if (short && x.mean === example.first) 1 else 0)
                check(s.layers + s.saved == 8)
                check(s.texts == if (result.fast is SieveDecision.Drop) 2 else 4)
                check(replies.prompts.take(2) == listOf(MemoryJudge.request(a.content, b.content),
                    MemoryJudge.request(b.content, a.content)))
                result.judgement to result.fast
            }
            check(runs.first() == runs.last())
        }
    }

    @Test fun failedLayerFallsBackButStopIsFinal() = runBlocking {
        val stop = LayerRead.Stopped(GenerationEnd.WATCHDOG_CRITICAL)
        for (i in 0..7) {
            val states = List(8) { k -> if (k == i) stop else if (k < 2) up else down }
            val s = session(states, Replies(""))
            val first = s.submit(a, b, key, month)
            val result = if (i < 6) first else s.submit(a.copy(id = 3), b, key, month)
            check(result.stage == Stage.STOP && result.judgement == null)
            check(s.submit(a.copy(id = 4), b, key, month).stage == Stage.STOP)
            check(s.layers == i + 1 && s.texts == 0)
        }
        for (bad in listOf(LayerRead.Failed("ошибка"), LayerRead.Read(floatArrayOf()),
            LayerRead.Read(FloatArray(3072) { Float.NaN }))) {
            val s = session(listOf(up, up, down, down, up, down, bad), Replies("111111"))
            s.submit(a, b, key, month)
            for (id in 3L..4L) check(s.submit(a.copy(id = id), b, key, month).fast is SieveDecision.Off)
            check(s.layers == 7 && s.texts == 6)
        }
    }

    @Test fun invalidOffUnreadableAndBrokenAreDistinct() = runBlocking {
        val s = KnowledgeForge(court, "другие веса", Replies("?4"), { _, _, _, _ -> error("слой") })
        check(s.submit(a, b.copy(content = "Привет!"), key, month).stage == Stage.INVALID)
        check(s.submit(a, b.copy(reviewPending = true), key, month).stage == Stage.INVALID)
        check(s.submit(a, b.copy(content = "Машина едет."), key, month).stage == Stage.OUTSIDE)
        check(s.layers == 0 && s.texts == 0)
        val reply = s.submit(a, a.copy(id = 3), key, month)
        check(reply.stage == Stage.UNREADABLE && reply.first == null && reply.fast is SieveDecision.Off)
        val broken = session(listOf(up, up, down, down, up, down), Replies("1"))
        check(runCatching { broken.submit(a, b, key, month) }.isFailure)
        check(broken.submit(a, b, key, month).stage == Stage.STOP && broken.texts == 2)
    }

    @Test fun commonLinkIsAskedOnceButNeverMergesVotes() = runBlocking {
        val replies = Replies("111141")
        val s = KnowledgeForge(court, ForkMeter.MODEL, replies, selection = null)
        val origin = b.copy(content = "Я такого не утверждал.")
        val x = s.submit(a, origin, key, month)
        val y = s.submit(origin, a.copy(id = 8), key, month)
        check(x.first?.question == Check.LINK && y.first?.previousQuestion == true)
        val other = s.submit(origin, a.copy(id = 9), key.copy(topic = "иная"), month)
        check(other.first?.question == Check.LINK)
        val first = checkNotNull(x.inquiry)
        val next = checkNotNull(y.inquiry)
        check(runCatching { next.next(listOf(Proof(Check.CLAIM, true, 12))) }.isFailure)
        first.locate(a.id)
        check(next.statementId == a.id && next.next().question == Check.CLAIM)
        check(other.inquiry?.statementId == null)
        check(runCatching { next.locate(8) }.isFailure)
        check(next.next(listOf(Proof(Check.CLAIM, false, 40))).result.stop == Stop.NO_CONTROL)
        check(next.next(control = listOf(Proof(Check.CLAIM, true, 41))).result.stop == Stop.VETO)
        check(first.next().question == Check.CLAIM)
        val replay = s.submit(origin, a, key, month)
        check(replay.repeated && replay.first == null && replay.judgement == x.judgement)
        check(runCatching { s.submit(origin, a.copy(content = "Замена."), key, month) }.isFailure)
        check(runCatching { s.submit(origin, a, key.copy(author = "другой"), month) }.isFailure)
        check(y.judgement?.verdict == MemoryJudge.Verdict.DISPUTE && s.texts == 6)
    }

    @Test fun twoReferencesOnBothSidesNeedACommonRootNotAnEntireChain() = runBlocking {
        val reply = b.copy(content = "Я об этом не говорил.")
        val left = a.copy(content = "Я это говорил.")
        val right = a.copy(id = 3, content = "Такое было.")
        fun pair(x: com.uroboros.memory.Sticker, y: com.uroboros.memory.Sticker) =
            KnowledgeForge.Input(x, y, key, month)
        val s = KnowledgeForge(court, ForkMeter.MODEL, Replies("1111"), selection = null)
        val (one, two, repeated) = s.batch(listOf(pair(left, reply), pair(reply, right), pair(reply, left)))
        check(one.first?.question == Check.LINK && one.inquiry?.link == reply.id)
        check(two.first?.previousQuestion == true && two.inquiry?.link == reply.id)
        check(repeated.repeated && repeated.first == null && s.texts == 4)
        val chain = KnowledgeForge(court, ForkMeter.MODEL, Replies("11".repeat(3)), selection = null)
        val middle = chain.batch(listOf(pair(left, reply), pair(reply, right), pair(right, left.copy(id = 4))))[1]
        check(middle.inquiry?.link == null && middle.first?.question == Check.CLAIM)
    }

    @Test fun multipleCausesNeedSeparateControlAndOnlyOneHint() = runBlocking {
        val s = KnowledgeForge(court, ForkMeter.MODEL, Replies("11".repeat(10)), selection = null)
        suspend fun run(id: Long, scope: StreamKey = key) =
            s.submit(a.copy(id = id), b.copy(id = id + 1), scope, month, true)
        val x = run(1)
        check(x.first?.question == Check.WHO)
        val inquiry = checkNotNull(x.inquiry)
        val facts = listOf(Proof(Check.WHO, true, 20), Proof(Check.WHEN, false, 21), Proof(Check.WHAT, true, 22))
        val control = facts.map { it.copy(source = it.source + 3) }
        check(inquiry.next(facts, facts).result.stop == Stop.NO_CONTROL)
        check(inquiry.next(control = control.take(1)).result.stop == Stop.NO_CONTROL)
        check(inquiry.next(control = control).learned)
        for ((i, scope) in listOf(key.copy(topic = "иная"), key.copy(author = "иной"),
            key.copy(conversation = "заново")).withIndex()) check(run(3L + i * 2, scope).first?.question == Check.WHO)
        val second = run(9)
        check(second.first?.question == Check.WHEN && second.first.hinted)
        check(!checkNotNull(second.inquiry).next(facts, control).learned)
        check(run(11).first?.question == Check.WHO)
        check(!checkNotNull(run(13).inquiry).next(facts.map { it.copy(source = it.source + 30, same = false) },
            control.map { it.copy(source = it.source + 30, same = false) }).learned)
        check(run(15).first?.question == Check.WHO)
        check(s.texts == 16)
    }
}
