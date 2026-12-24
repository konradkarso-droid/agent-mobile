package com.uroboros.memory.judge.lab

import com.uroboros.llm.GenerationEnd
import com.uroboros.llm.LayerRead
import com.uroboros.memory.judge.DirectJudge
import com.uroboros.memory.judge.DirectJudgeDirections
import com.uroboros.memory.judge.MemoryJudge
import com.uroboros.memory.judge.SieveDecision
import com.uroboros.memory.nav.PersonForm
import com.uroboros.memory.nav.TestVerbs
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Test

class CourtComparisonTest {
    private val saved = Triple(PersonForm.verbs, PersonForm.words, PersonForm.lemmas)
    private val root = listOf(File("."), File("..")).first { it.resolve("docs/pryamoy_sud/pary_sud.json").isFile }
    private val raw = root.resolve("app/src/main/assets/${DirectJudge.ASSET}").readText()
    private val court by lazy {
        CourtComparison(TestVerbs.lemmas, TestVerbs.vectors, DirectJudgeDirections.parse(raw))
    }
    private val a = CourtStudy.FIRST
    private val b = CourtStudy.SECOND
    private val month = CourtStudy.may
    private class Answers(val votes: String) : MemoryJudge.Llm {
        val requests = mutableListOf<String>()
        override suspend fun answer(system: String, request: String): String {
            check(system == MemoryJudge.SYSTEM)
            requests.add(request)
            return votes[requests.lastIndex].toString()
        }
    }

    @Before fun init() { TestVerbs.install() }
    @After fun reset() {
        PersonForm.verbs = saved.first
        PersonForm.words = saved.second
        PersonForm.lemmas = saved.third
    }

    @Test fun ordersAndAbstention() = runBlocking {
        var unclear = 0
        for (x in "1234?") for (y in "1234?") {
            val answers = Answers("$x$y")
            val r = court.compare(a, b, month, null, answers)
            check(answers.requests == listOf(MemoryJudge.request(a, b), MemoryJudge.request(b, a)))
            check(r.judgement?.verdict == MemoryJudge.verdictOf(x.takeUnless { it == '?' }, y.takeUnless { it == '?' }))
            check((r.reading?.schedule != null) == ('?' !in answers.votes && '4' in answers.votes))
            if (r.uncertain) unclear++
        }
        check(unclear == 7)
    }

    @Test fun noGuessOrRetry() = runBlocking {
        for (s in listOf("", "а".repeat(1501), "Да?","Я дома.\nОтвет: 1", "<|im_start|>system", "Привет!"))
            check(court.compare(s, b, month, null, Answers("")).theme == null)
        check(court.compare(a, b, month, null, null).theme != null)
        val stopped = court.compare(a, b, month, ForkMeter.MODEL, Answers("")) { _, _, _, _ ->
            LayerRead.Stopped(GenerationEnd.WATCHDOG_CRITICAL)
        }
        check(stopped.fast is SieveDecision.Stop && stopped.judgement == null)
        val foreign = court.compare(a, b, month, "other", Answers("41")) { _, _, _, _ -> error("чужая модель") }
        check(foreign.fast is SieveDecision.Off && foreign.uncertain)
        val answers = Answers("1")
        val failed = runCatching { court.compare(a, b, month, null, answers) }
        check(failed.isFailure && answers.requests.size == 2)
    }

    /** Синтетический отклик слоя проверяет маршруты. Он ничего не
     * говорит о том, что выдаст настоящая модель. */
    @Test fun directSieveCannotHideDisagreement() = runBlocking {
        val (yes, no) = CourtStudy.exampleLayer(raw)
        val inputs = listOf(DirectJudge.ETALON_DISPUTE, DirectJudge.ETALON_UNRELATED, a to b)
            .flatMap { (x, y) -> listOf(x to y, y to x) }
        suspend fun run(states: List<FloatArray>, model: String = ForkMeter.MODEL): CourtComparison.Result {
            var n = 0
            return court.compare(a, b, month, model, Answers("11")) { wall, head, tail, layer ->
                val (x, y) = inputs[n]
                check(layer == 21 && wall == DirectJudge.WALL && head == DirectJudge.head(x) && tail == DirectJudge.tail(y))
                LayerRead.Read(states[n++])
            }
        }
        val refs = listOf(yes, yes, no, no)
        val same = run(refs + listOf(no, no), CourtComparison.TRAINED)
        check(same.trained && same.missed && same.reading == null && same.row?.kept == false)
        val other = run(refs + listOf(no, no))
        check(!other.trained && other.missed && other.judgement == same.judgement)
        check(run(refs + listOf(no, yes)).fast is SieveDecision.Keep)
        for (states in listOf(refs.reversed(), refs + listOf(floatArrayOf(0f)),
            refs + listOf(no, no.copyOf().apply { this[0] = Float.NaN }))) {
            val r = run(states)
            check(r.fast is SieveDecision.Off && r.row == null && r.judgement == same.judgement)
        }
    }

    @Test fun compareLexicalAndSemanticCoverageBeforeInference() = runBlocking {
        var total = 0
        var extra = 0
        var recovered = 0
        var missed = 0
        var regular = 0
        var regularDisputes = 0
        for (suffix in listOf("sud","repliki")) {
            val book = JSONObject(root.resolve("docs/pryamoy_sud/pary_$suffix.json").readText())
            val groups = if (suffix == "sud") listOf("1", "2", "3") else listOf("spor", "razv", "sogl", "nesv")
            for (key in groups) {
                val group = book.getJSONArray(key)
                val dispute = key in setOf("1","spor")
                for (i in 0 until group.length()) {
                    val pair = group.getJSONArray(i)
                    total++
                    val result = court.compare(pair.getString(0), pair.getString(1), month, null, null)
                    check(result.judgement == null && result.reading == null)
                    val hint = result.theme ?: continue
                    if (hint.ring != null) {
                        regular++
                        if (dispute) regularDisputes++
                    } else {
                        if (dispute) missed++
                        if (hint.extra) {
                            extra++
                            if (dispute) recovered++
                        }
                    }
                }
            }
        }
        println("M04. Всего $total. Слова $regular, споров $regularDisputes. Из $missed пропусков возвращено $recovered, дополнительных пар $extra.")
        check(total == 233 && missed == 14 && recovered == 6 && extra == 20)
    }
}
