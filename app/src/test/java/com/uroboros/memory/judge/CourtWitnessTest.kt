package com.uroboros.memory.judge

import com.uroboros.memory.ConfidenceLevel
import com.uroboros.memory.SourceKind
import com.uroboros.memory.Sticker
import com.uroboros.memory.nav.Place
import com.uroboros.memory.nav.TestVerbs
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.file.Files
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.Test

class CourtWitnessTest {
    private val print = "проверка"
    private val owner = "tg:user:42"
    private fun line(i: Long, content: String) = Sticker(id = i, createdAt = i * 10, content = content)
    private fun build(i: Long, success: Boolean) = line(i, "Сборка №$i ${if (success) "" else "не "}прошла.")
    private fun ticket(start: Long) = JudgeVerdict(start, start + 1, print, "1", "1",
        MemoryJudge.Verdict.DISPUTE.name, start * 10 + 12, 1)
    private fun source(rows: List<Sticker>, later: List<Sticker>, key: String? = owner) =
        CourtWitness(TestVerbs.lemmas, key, rows, later) { true }

    private inner class Session {
        val records = mutableListOf<Sticker>()
        val later = mutableListOf<Sticker>()
        val decisions = mutableListOf<JudgeVerdict>()
        var forecasts = emptyList<CourtLearning.Forecast>()
        fun add(row: JudgeVerdict, first: Sticker, second: Sticker): CourtLearning.Result {
            records.addAll(listOf(first, second))
            decisions.add(row)
            val s = CourtShadow()
            s.saved(first, second, '1', '1', row.verdict)
            s.review(TestVerbs.lemmas, owner, { true }, { 0L })
            return replay(row.judgedAt + 1, s.observations)
        }
        fun start(i: Long) = add(ticket(i), build(i, true), build(i + 1, false))
        fun proof(i: Long, states: String) {
            states.forEachIndexed { index, c -> later.add(build(i + 2 + index, c == '1')) }
        }
        fun replay(now: Long, candidates: List<CourtLearning.Candidate> = emptyList()) =
            CourtLearning.observe(print, forecasts, decisions, candidates, now,
                source(records, later.reversed())).also { forecasts = it.forecasts }
    }

    @Test fun noGradeCanLearnPredictAndLoseAnAdvantage() {
        val s = Session()
        val warnings = mutableListOf<Boolean>()
        for ((n, signs) in listOf("1010", "0110", "1001", "0101", "0000", "1111").withIndex()) {
            val i = n * 10L + 1
            val start = s.start(i)
            val frozen = start.forecasts.last()
            warnings.add(frozen.warned)
            s.proof(i, signs)
            val report = s.replay(i * 10 + 60)
            check(report.evaluated == 0 && report.misses == 0 && report.gains == 0)
            check(report.independent.checked == n + 1 && report.forecasts.last().sample != null)
            check(s.replay(i * 10 + 61) == report)
            check(report.forecasts.last().copy(sample = null) == frozen)
        }
        check(warnings == listOf(false, false, false, true, true, false))
        val tally = s.replay(600).independent
        check(tally.gains == 1 && tally.losses == 1 && tally.varied == 4) { tally }
    }

    @Test fun uncertainEvidenceCannotApproveItsOwnGuess() {
        val s = Session()
        s.start(1)
        s.proof(1, "10")
        check(s.replay(70).independent.waiting == 1)
        s.later.addAll(listOf(build(3, true).copy(id = 5, createdAt = 50),
            build(4, false).copy(id = 6, createdAt = 60)))
        check(s.replay(71).independent.waiting == 1)
        s.later.addAll(listOf(build(7, true), build(8, true)))
        check(s.replay(90).independent.vetoed == 1)
        s.later.addAll(listOf(build(9, false), build(10, true)))
        check(s.replay(110).independent.vetoed == 1)
        check(s.forecasts.single().sample == null)
    }

    @Test fun ownerSupersedesAndWithdrawalRestoresOnlyOneAssessment() {
        val s = Session()
        s.start(1)
        s.proof(1, "1010")
        check(s.replay(70).independent.varied == 1)
        s.decisions[0] = ticket(1).copy(humanVerdict = HumanVerdict.CONFIRMED.name, reviewedAt = 71)
        val marked = s.replay(80)
        check(marked.evaluated == 1 && marked.misses == 0 && marked.independent.checked == 0)
        s.decisions[0] = ticket(1)
        val undone = s.replay(85)
        check(undone.evaluated == 0 && undone.independent.checked == 1)
        s.later.add(build(3, false).copy(id = 9, createdAt = 90))
        val veto = s.replay(95)
        check(veto.independent.vetoed == 1 && veto.independent.checked == 0)
    }

    @Test fun noExtrapolationFromMissingOrSubstitutedControls() {
        val s = Session()
        s.start(1)
        s.proof(1, "1010")
        check(s.replay(80).independent.checked == 1)
        s.later.removeAt(3)
        check(s.replay(81).independent.vetoed == 1)
        s.later.add(build(8, false))
        check(s.replay(82).independent.vetoed == 1)
        s.later.addAll((10L..102L).map { line(it, "Привет") })
        s.later.sortByDescending { it.id }
        while (s.later.size > CourtShadow.SNAPSHOT_LIMIT + 1) s.later.removeAt(s.later.lastIndex)
        check(s.replay(1200).independent.incomplete == 1)
    }

    @Test fun noSharedVotesOrRecyclingControlsAsNewDisputes() {
        val s = Session()
        s.start(1)
        s.add(ticket(3), build(3, true), build(4, false))
        s.proof(3, "1001")
        val result = s.replay(95)
        check(result.independent.checked == 1 && result.independent.waiting == 1)
        val follow = s.add(ticket(5).copy(judgedAt = 98), build(5, true), build(6, false))
        check(follow.forecasts.size == 2 && follow.shared == 1)
    }

    @Test fun timingSourceAndDialogueBoundariesAreMandatory() {
        val s = Session()
        s.start(1)
        s.proof(1, "101")
        val last = build(6, false)
        val invalid = listOf(last.copy(source = SourceKind.AGENT_INFERRED.name),
            last.copy(source = SourceKind.OCR_EXTRACTED.name), last.copy(confidence = ConfidenceLevel.INFERRED.name),
            last.copy(tag = "новая тема"), last.copy(speaker = owner), last.copy(reviewPending = true),
            last.copy(rejectedAt = 61), last.copy(basedOnId = 1), last.copy(addressRing = "GENERAL"),
            last.copy(createdAt = 23), last.copy(createdAt = 80), last.copy(id = 2),
            last.copy(content = "Сборка №6 не прошла?"), last.copy(content = "Он сказал, что сборка №6 не прошла."),
            last.copy(content = "Программа №6 не прошла."), last.copy(content = "Сборка №6 не упала."),
            last.copy(content = "Не прошла."), last.copy(content = "Сборка №2 не прошла."),
            last.copy(content = "В версии 6 сборка не прошла."), last.copy(content = "Да."))
        for (invalidRow in invalid) {
            val trial = CourtLearning.observe(print, s.forecasts, s.decisions, emptyList(), 80,
                source(s.records, s.later + invalidRow))
            check(trial.independent.checked == 0) { invalidRow }
        }
        s.later.add(last)
        check(s.replay(80).independent.varied == 1)
    }

    @Test fun onlyDirectOwnerInTheSameConversation() {
        fun direct(row: Sticker) = row.copy(place = Place.DIRECT.name, chat = "один", speaker = owner, addressRing = "TO_AGENT")
        val s = Session()
        s.add(ticket(1), direct(build(1, true)), direct(build(2, false)))
        s.proof(1, "1010")
        check(s.replay(70).independent.checked == 0)
        val valid = s.later.map(::direct)
        for (other in listOf(valid.last().copy(chat = "два"), valid.last().copy(speaker = "чужой"),
            valid.last().copy(place = Place.GROUP.name), valid.last().copy(addressRing = null))) {
            val trial = source(s.records, valid.dropLast(1) + other)
            check(CourtLearning.observe(print, s.forecasts, s.decisions, emptyList(), 70, trial).independent.checked == 0)
        }
        check(source(s.records, valid, null).group(ticket(1)) == null)
        check(CourtLearning.observe(print, s.forecasts, s.decisions, emptyList(), 70,
            source(s.records, valid)).independent.checked == 1)
    }

    @Test fun calendarDatesAndVersionsWorkWithoutUsingTheClockAsAnEventDate() {
        for (prefix in listOf("В версии 2.", "2026-03-0", "24.12.2026 в 07:0")) {
            val s = Session()
            s.add(ticket(1), line(1, "Сервер работает."), line(2, "Сервер не работает."))
            s.later.add(line(3, "${prefix}1 сервер работает, а ${prefix}2 сервер не работает."))
            check(s.replay(40).independent.waiting == 1)
            s.later.add(line(4, "${prefix}3 сервер не работает, а ${prefix}4 сервер работает."))
            check(s.replay(50).independent.varied == 1) { prefix }
        }
    }

    @Test fun invalidCalendarDateAndSingleMessageCannotCloseTheCase() {
        val s = Session()
        s.add(ticket(1), line(1, "Дверь открыта."), line(2, "Дверь закрыта."))
        s.later.addAll(listOf(line(3, "2026-02-29 дверь закрыта."), line(4, "2026-03-02 дверь открыта."),
            line(5, "2026-03-03 дверь закрыта."), line(6, "2026-03-04 дверь открыта.")))
        check(s.replay(70).independent.waiting == 1)
        s.later.add(line(7, "05.03.2026 дверь закрыта."))
        check(s.replay(80).independent.checked == 1)
    }

    @Test fun explicitMonthsNeedYearAndCannotMixWithNumberedControls() {
        val s = Session()
        s.add(ticket(1), line(1, "Сервер работает."), line(2, "Сервер не работает."))
        val months = listOf("январе", "феврале", "марте", "апреле")
        months.forEachIndexed { index, month ->
            val no = if (index % 2 == 0) "" else "не "
            s.later.add(line(index + 3L, "В $month 2026 года сервер ${no}работал."))
        }
        val last = s.later.removeAt(3)
        s.later.add(last.copy(content = "В апреле сервер не работал."))
        s.later.add(line(7, "Сервер №4 не работал."))
        check(s.replay(80).independent.waiting == 1)
        s.later.add(last.copy(id = 8, createdAt = 80))
        check(s.replay(90).independent.varied == 1)
    }

    @Test fun independentControlChecksAllSixteenPatterns() {
        var varied = 0
        var stable = 0
        var refused = 0
        for (mask in 0 until 16) {
            val s = Session()
            s.start(1)
            val signs = mask.toString(2).padStart(4, '0')
            s.proof(1, signs)
            val result = s.replay(70)
            check(result.evaluated == 0)
            val proof = result.independent
            val left = signs.take(2).count { it == '1' }
            val right = signs.takeLast(2).count { it == '1' }
            when {
                left != right -> { check(proof.vetoed == 1 && proof.checked == 0); refused++ }
                left == 1 -> { check(proof.varied == 1 && proof.checked == 1); varied++ }
                else -> { check(proof.varied == 0 && proof.checked == 1); stable++ }
            }
        }
        check(varied == 4 && stable == 2 && refused == 10)
    }

    @Test fun outcomeOnRepeatedAndReversingPatternsIsMeasuredBeforeEachNewAnswer() {
        fun compare(patterns: List<String>): CourtLearning.Independent {
            val s = Session()
            for ((n, pattern) in patterns.withIndex()) {
                val i = n * 10L + 1
                val start = s.start(i)
                check(start.forecasts.size == n + 1 && start.independent.checked == n)
                s.proof(i, pattern)
            }
            val end = s.replay(1100)
            check(end.evaluated == 0 && end.independent.checked == patterns.size)
            return end.independent
        }
        val repeats = compare(List(10) { "0110" })
        check(repeats.gains == 7 && repeats.losses == 0)
        val reversal = compare(List(10) { if (it % 4 == 3) "0000" else "0110" })
        check(reversal.gains == 0 && reversal.losses == 2)
        val stable = compare(List(10) { "1111" })
        check(stable.gains == 0 && stable.losses == 0)
    }

    @Test fun recurringAlternativesMustHaveTheSameFrameAndIndependentDates() {
        fun exercise(last: String): CourtLearning.Independent {
            val s = Session()
            s.add(ticket(1), line(1, "Встреча в понедельник."), line(2, "Встреча в пятницу."))
            listOf("понедельник", "пятницу", "пятницу", last).forEachIndexed { index, day ->
                s.later.add(line(index + 3L, "2026-03-0${index + 1} встреча в $day."))
            }
            return s.replay(90).independent
        }
        check(exercise("понедельник").varied == 1)
        check(exercise("среду").vetoed == 1)
    }

    @Test fun cancellationPreservesUnitsActorAndPolarity() {
        fun group(a: String, b: String) = source(listOf(line(1, a), line(2, b)), emptyList()).group(ticket(1))
        check(group("Ставка 7.5.", "Ставка 7,50.") == null)
        check(group("Ставка 7.5%.", "Ставка 9.") == null)
        val rate = checkNotNull(group("Ставка 7.5.", "Ставка 9."))
        check(group("Ставка 9.", "Ставка 7,50.") == rate)
        check(group("Ставка 9.", "Ставка 8.") != rate)
        check(group("Я живу в Туле.", "Ты живёшь в Омске.") == null)
        check(group("Я живу в Туле.", "Я живу в Омске?") == null)
        check(group("Я работаю по субботам.", "Я не работаю по субботам.") != null)
        check(group("Я работаю по субботам.", "Я не работаю по четвергам.") == null)
    }

    @Test fun historicalPairsCanOnlyOpenAnObservationNeverTeachByThemselves() {
        val folder = listOf("../docs/pryamoy_sud", "docs/pryamoy_sud").map { java.io.File(it) }
            .first { it.resolve("pary_sud.json").isFile }
        var supported = 0
        var reached = 0
        val files = listOf("pary_sud.json" to listOf("1", "2", "3"),
            "pary_repliki.json" to listOf("spor", "razv", "sogl", "nesv"))
        for ((file, groups) in files) {
            val data = org.json.JSONObject(folder.resolve(file).readText())
            for (key in groups) {
                val rows = data.getJSONArray(key)
                for (i in 0 until rows.length()) {
                    val p = rows.getJSONArray(i)
                    val a = line(1, p.getString(0))
                    val b = line(2, p.getString(1))
                    if (source(listOf(a, b), emptyList()).group(ticket(1)) == null) continue
                    check(key == "1" || key == "spor") { "$file / $key / $i" }
                    supported++
                    if (JudgeSieve.ring(a.content, b.content) != null) reached++
                    val result = Session().add(ticket(1), a, b)
                    check(result.independent.checked == 0 && result.evaluated == 0)
                }
            }
        }
        check(supported >= 9 && reached >= 8) { "$supported / $reached" }
    }

    @Test fun journalRestartOldFormatAndReadOnlyReport() {
        val dir = Files.createTempDirectory("court-independent").toFile()
        val file = dir.resolve("observation")
        try {
            val s = Session()
            val old = CourtLearning.observe(print, emptyList(), listOf(ticket(1)),
                listOf(checkNotNull(CourtLearning.candidate(build(1, true), build(2, false), null, owner))), 23)
            val buffer = ByteArrayOutputStream()
            DataOutputStream(buffer).use {
                val record = old.forecasts.single()
                it.writeUTF("court-observation-1")
                it.writeInt(1)
                it.writeUTF(record.key)
                it.writeUTF(record.group)
                it.writeLong(record.at)
                it.writeUTF("")
                it.writeBoolean(false)
                it.writeLong(0)
            }
            val body = buffer.toByteArray()
            file.writeBytes(body + MessageDigest.getInstance("SHA-256").digest(body))
            fun run(readOnly: Boolean, now: Long) = runBlocking {
                CourtJournal(file).measure(print,
                    if (readOnly) null else s.records.chunked(2).map { checkNotNull(CourtLearning.candidate(it[0], it[1], null, owner)) },
                    { true }, { s.decisions }, { now }) { _, _ -> source(s.records, s.later) }
            }
            s.start(1)
            s.proof(1, "1010")
            val previous = file.readBytes()
            check("нет подходящих прогнозов" in run(true, 70))
            check(file.readBytes().contentEquals(previous))
            s.start(11)
            check("прогнозов 2" in run(false, 123))
            s.proof(11, "0101")
            val measured = run(false, 180)
            val stored = file.readBytes()
            check("Без оценок · проверено 1" in measured && run(true, 181) == measured)
            check(stored.contentEquals(file.readBytes()) && "Сборка" !in String(stored))
        } finally { dir.deleteRecursively() }
    }
}
