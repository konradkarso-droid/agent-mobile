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

    @Test fun timeCounterexampleIsOnlyAQuestion() = runBlocking {
        suspend fun inspect(a: String, b: String, votes: String = "11") =
            court.compare(a, b, month, null, Answers(votes))
        val before = "Доставка вчера не была оплачена."
        val now = "Доставка оплачена."
        for ((x, y) in listOf(
            now to before,
            "Сейчас лифт исправен." to "Вчера лифт не был исправен.",
            "Зал открыт." to "Завтра зал не будет открыт.",
            "Позавчера окно было закрыто." to "Окно сегодня не закрыто.",
        )) {
            for ((l, r) in listOf(x to y, y to x)) {
                val pair = inspect(l, r)
                check(pair.timeQuestion != null && !pair.uncertain && pair.reading == null)
                check(pair.judgement?.verdict == MemoryJudge.Verdict.DISPUTE)
            }
        }
        for (different in listOf(
            "Доставка не оплачена.", "Доставка сегодня не оплачена.",
            "Вчера доставка была оплачена.", "Вчера парковка не была оплачена.",
            "Вчера доставка не была оформлена.", "Вчера и сегодня доставка не оплачена.",
            "Со вчерашнего дня доставка не оплачена.", "Вчера доставка не была оплачена?",
            "Пётр: Вчера доставка не была оплачена.", "Вчера доставка заказа не была оплачена.",
        )) check(inspect(now, different).timeQuestion == null)
        for (vote in listOf("14", "41", "44", "12", "1?"))
            check(inspect(now, before, vote).timeQuestion == null)
        val shadow = ShadowCourt(TestVerbs.lemmas)
        val first = CourtStudy.row(1, now)
        val second = CourtStudy.row(2, before)
        check(shadow.timeChallenge(first, second.copy(chat = "другой"), month) == null)
        check(shadow.timeChallenge(first, second.copy(speaker = "tg:user:2"), month) == null)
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

    @Test fun pairedControlsAreSeparateFromTrainingAndBackground() = runBlocking {
        val all = CourtTransfer.book.values.flatten()
        check(all.size == 32 && all.distinct().size == all.size)
        val old = listOf("sud", "repliki").flatMap { suffix ->
            val book = JSONObject(root.resolve("docs/pryamoy_sud/pary_$suffix.json").readText())
            book.keys().asSequence().flatMap { key ->
                val rows = book.optJSONArray(key) ?: return@flatMap emptySequence()
                (0 until rows.length()).asSequence().map { i ->
                    val pair = rows.getJSONArray(i)
                    setOf(pair.getString(0), pair.getString(1))
                }
            }.toList()
        }.toSet()
        check(old.size >= 200)
        for ((base, conflict, compatible) in all) {
            check(setOf(base, conflict) !in old && setOf(base, compatible) !in old)
        }
        val survey = CourtTransfer.measure(court)
        check(survey.cases.size == 64 && survey.background.size == 496)
        check(survey.cases.all { it.selected.isEmpty() || CourtTransfer.Rule.WIDE in it.selected })
        check(CourtTransfer.Rule.entries.map(survey::count) == listOf(
            CourtTransfer.Tally(12, 10, 2), CourtTransfer.Tally(16, 15, 2),
            CourtTransfer.Tally(19, 17, 2), CourtTransfer.Tally(21, 19, 5),
        ))
    }

    @Test fun separateLossesAndReuseAnswers() = runBlocking {
        val answer = court.compare(a, b, month, null, Answers("11"))
        fun sample(conflict: Boolean, r: CourtComparison.Result) =
            CourtScore.Sample(CourtTransfer.Group.COMMON, conflict, r, 2, 10)
        val rows = listOf(
            sample(true, answer),
            sample(true, answer.copy(fast = SieveDecision.Drop)),
            sample(false, answer),
            sample(true, court.compare(a, b, month, null, Answers("14"))),
            sample(true, court.compare(a, b, month, null, Answers("?1"))),
            sample(true, court.compare("Я бодрствую.", "Я сплю.", month, null, Answers("11"))),
        )
        check(CourtScore.rate(rows, CourtTransfer.Rule.CURRENT, true) ==
            CourtScore.Score(5, 4, 1, 1, 1, 1, 2, 1, 1, 1, 50))
        check(CourtScore.rate(rows, null, false) ==
            CourtScore.Score(6, 6, 3, 1, 0, 0, 2, 1, 1, 1, 60))
        check(runCatching { sample(true, answer.copy(stop = "остановлен")) }.isFailure)
        check(runCatching { sample(true, answer.copy(judgement = null)) }.isFailure)
    }

    @Test fun predicateCoverageBeforeInference() = runBlocking {
        val study = PredicateStudy(TestVerbs.lemmas)
        val lines = study.report(court).trim().lines()
        check(lines.size == 6)
        check("из 12 широкий 5 · дополнительно 4 [1, 3, 5, 7]" in lines[0])
        check("из 12 широкий 4 · дополнительно 0 []" in lines[1])
        check("Штатных пар 31, дополнительных мест 2. Сдвигов 72." == lines[2])
        check("всего 1298" in lines[3] && "всего 1304" in lines[4] && "всего 1368" in lines[5])
        for (row in CourtTransfer.book.values.flatten()) {
            noPredicate(row.base, row.conflict)
            noPredicate(row.base, row.compatible)
        }
    }

    private fun noPredicate(x: String, y: String) {
        val stream = StreamKey("автор", "чат", "тема")
        fun line(text: String) = PredicateStudy.Line(text, stream, "адресат")
        check(PredicateStudy(TestVerbs.lemmas).pick(line(x), line(y), true) == PredicateStudy.Pick.PASS)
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
                    noPredicate(pair.getString(0), pair.getString(1))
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
