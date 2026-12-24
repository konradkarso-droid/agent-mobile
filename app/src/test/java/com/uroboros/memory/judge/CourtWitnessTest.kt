package com.uroboros.memory.judge

import com.uroboros.memory.ConfidenceLevel
import com.uroboros.memory.SourceKind
import com.uroboros.memory.Sticker
import com.uroboros.memory.nav.MeaningVectors
import com.uroboros.memory.nav.PersonForm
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
    private fun source(
        rows: List<Sticker>, later: List<Sticker>, key: String? = owner, vectors: MeaningVectors? = null,
    ) = CourtWitness(TestVerbs.lemmas, key, rows, later, vectors) { true }

    private inner class Session(private val vectors: MeaningVectors? = null) {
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
                source(records, later.reversed(), vectors = vectors)).also { forecasts = it.forecasts }
    }

    private fun observed(a: String, b: String, facts: List<String>, vectors: MeaningVectors? = TestVerbs.vectors): Session {
        val s = Session(vectors)
        s.add(ticket(1), line(1, a), line(2, b))
        facts.forEachIndexed { n, text -> s.later.add(line(n + 3L, "2026-03-0${n + 1} $text")) }
        return s
    }

    private fun movement(bits: String, a: String = "выросла", b: String = "снизилась") =
        listOf(a, b, b, a).mapIndexed { i, verb ->
            val to = if (bits[i] == '1') 25 else 15
            "Температура $verb с 20 до $to градусов."
        }

    @Test fun directionFollowsTheNumbersAndKeepsTheWordOnControl() {
        val second = listOf("снизилась" to "1001", "возросла" to "1111")
        for ((word, expected) in second) {
            for (i in 0..15) {
                val bits = i.toString(2).padStart(4, '0')
                val s = observed("Температура выросла.", "Температура $word.", movement(bits, b = word))
                val report = s.replay(90)
                val r = report.independent
                check(report.evaluated == 0 && r.spectrumAvailable && r.checked == r.opposite + r.together)
                when {
                    bits != expected -> check(r.vetoed == 1) { "$word $bits $r" }
                    bits == "1001" -> check(r.opposite == 1 && r.varied == 1) { "$bits $r" }
                    else -> check(r.together == 1 && r.varied == 0) { "$bits $r" }
                }
            }
        }
    }

    @Test fun directionLearningStaysWithTheSameSubjectAndDoesNotGradeTheJudge() {
        val s = Session(TestVerbs.vectors)
        val warnings = mutableListOf<Boolean>()
        for (n in 0..3) {
            val i = n * 10L + 1
            val roots = listOf("Температура выросла.", "Температура снизилась.")
            val start = s.add(ticket(i), line(i, roots[n % 2]), line(i + 1, roots[1 - n % 2]))
            warnings.add(start.forecasts.last().warned)
            movement("1001").forEachIndexed { k, text ->
                s.later.add(line(i + 2 + k, "2026-03-" + (10 + 4 * n + k) + " " + text))
            }
            val result = s.replay(i * 10 + 60)
            check(result.evaluated == 0 && result.independent.opposite == n + 1) { result.independent }
            check(s.replay(i * 10 + 61) == result)
        }
        check(warnings == listOf(false, false, false, true)) { warnings }
        val next = s.add(ticket(41), line(41, "Цена выросла."), line(42, "Цена снизилась."))
        check(!next.forecasts.last().warned && next.independent.gains == 1)
        s.decisions[0] = s.decisions[0].copy(humanVerdict = HumanVerdict.CONFIRMED.name, reviewedAt = 430)
        val manual = s.replay(440)
        check(manual.evaluated == 1 && manual.independent.opposite == 3)
    }

    @Test fun semanticAffinityAloneCannotSupplyADirection() {
        val a = "Температура поднялась."
        val b = "Температура упала."
        val facts = movement("1001", "поднялась", "упала")
        val missing = observed(a, b, facts, null).replay(90).independent
        check(!missing.spectrumAvailable && missing.checked == 0 && missing.unmatched == 1)
        check(observed(a, b, facts).replay(90).independent.opposite == 1)
        check(observed(a, "Температура возросла.", movement("1111", "поднялась", "возросла"))
            .replay(90).independent.together == 1)
        for (other in listOf("Температура изменилась.", "Температура сохранилась.", "Температура замерла.",
            "Загрузка упала.", "Температура не упала.", "Температура упала?", "Температура упала с 25 до 20 градусов.")) {
            val r = observed(a, other, facts).replay(90).independent
            check(r.applicable == 0) { "$other $r" }
        }
        val bare = listOf(a, b, b, a)
        check(observed(a, b, bare).replay(90).independent.waiting == 1)
    }

    @Test fun controlsNeedSeparateSourcesAndConsistentUnits() {
        val a = "Температура выросла."
        val b = "Температура снизилась."
        val facts = movement("1001")
        fun sample(last: String) = observed(a, b, facts.take(3) + last)
        for (last in listOf("Температура выросла с 10 до 15 рублей.", "Температура выросла с 8 до 8 градусов.",
            "Температура изменилась с 11 до 16 градусов.", "Температура снизилась с 15 до 11 градусов.")) {
            val s = sample(last)
            s.later.add(line(7, "2026-03-05 " + facts.last()))
            check(s.replay(90).independent.vetoed == 1) { last }
        }
        val mixed = sample("Температура выросла с 10% до 15 градусов.")
        mixed.later.add(line(7, "2026-03-05 " + facts.last()))
        check(mixed.replay(90).independent.vetoed == 1)
        val duplicate = sample(facts.last())
        check(duplicate.replay(90).independent.opposite == 1)
        duplicate.later.add(line(10, "2026-03-02 Температура снизилась с 20 до 12 градусов."))
        check(duplicate.replay(120).independent.vetoed == 1)
        val combined = observed(a, b, facts.take(2))
        combined.later.add(line(5, "2026-03-03 температура снизилась с 22 до 17 градусов, а " +
            "2026-03-04 температура выросла с 21 до 25 градусов."))
        check(combined.replay(90).independent.vetoed == 1)
        val other = sample(facts.last())
        other.later[3] = other.later.last().copy(source = SourceKind.AGENT_INFERRED.name)
        check(other.replay(90).independent.waiting == 1)
    }

    @Test fun unitsPercentAndNegativeDecimalsAreComparedExactly() {
        val up = "Заряд увеличился с 55% до 56%."
        val down = "Заряд уменьшился с 53% до 51%."
        val pct = listOf(up, down, down, up)
        check(observed(up, down, pct).replay(90).independent.opposite == 1)
        for (invalid in listOf("102%", "56", "56% метров", "5.2.1%", "1e2%")) {
            val r = observed(up, down, pct.take(3) + up.replace("56%", invalid)).replay(90).independent
            check(r.checked == 0) { invalid }
        }
        val a = "Температура выросла с -0,25 до -0.24 градуса."
        val b = "Температура снизилась с 1 до -3 градусов."
        check(observed(a, b, listOf(a, b, b, a)).replay(90).independent.opposite == 1)
        check(observed(a, b, movement("0110")).replay(90).independent.vetoed == 1)
    }

    @Test fun temperatureRequiresDisjointRangesAndIndependentOrder() {
        val hot = "Батарея горячая, 41 градус."
        val cold = "Батарея холодная, 22 градуса."
        fun report(last: String) = observed(hot, cold, listOf(hot.replace("41", "43"),
            cold.replace("22", "30"), cold.replace("22", "20"), last)).replay(90).independent
        val good = report("Батарея горячая, 36 градусов.")
        check(good.ordered == 1 && good.varied == 1 && "разные уровни 1" in good.summary()) { good }
        for (v in listOf(19, 20, 28, 30))
            check(report("Батарея горячая, $v градусов.").vetoed == 1)
        val reversed = listOf(hot.replace("41", "11"), cold, cold, hot.replace("41", "11"))
        check(observed(reversed.first(), cold, reversed).replay(90).independent.vetoed == 1)
        for (word in listOf("красная", "мокрая", "новая", "вкусная"))
            check(observed(hot, cold.replace("холодная", word), emptyList()).replay(90).independent.applicable == 0)
    }

    @Test fun vectorsExpandTheTopicButNotByTasteOrPhase() {
        val a = "Вода горячая, 72 градуса."
        val b = "Вода ледяная, 2 градуса."
        val r = observed(a, b, listOf(b, a, a, b)).replay(90).independent
        check(r.ordered == 1) { r }
        for (word in listOf("вкусная", "прозрачная", "мутная", "питьевая", "сладкая", "соленая"))
            check(observed(a, "Вода $word, 24 градуса.", emptyList()).replay(90).independent.applicable == 0) { word }
        for (word in listOf("прекратилась", "началась", "превысила", "остановилась", "удвоилась"))
            check(observed("Скорость выросла.", "Скорость $word.", emptyList())
                .replay(90).independent.applicable == 0) { word }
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

    private fun group(a: String, b: String) = source(listOf(line(1, a), line(2, b)), emptyList()).group(ticket(1))

    /** Синтетическое продолжение проверяет прохождение обеих досок,
     * реальных наблюдений и правоты исходного вердикта не устанавливает. */
    private fun verify(first: String, second: String, a: String = first, b: String = second) {
        val key = checkNotNull(group(first, second)) { "$first / $second" }
        check(key == group(second, first) && key == group(a, b)) { "$first / $second / $a / $b" }
        val s = Session()
        val initial = s.add(ticket(1), line(1, first), line(2, second))
        check(initial.independent.waiting == 1 && initial.independent.checked == 0) { initial }
        listOf(a, b, b, a).forEachIndexed { n, value -> s.later.add(line(n + 3L, value)) }
        check(s.replay(70).independent.checked == 0)
        listOf(a, b, b, a).forEachIndexed { n, value ->
            s.later.add(line(n + 8L, "2026-03-0${n + 1} $value"))
        }
        check(s.replay(130).independent.varied == 1) { "$first / $second" }
    }

    // Без полных словарей «стихи» может оказаться просьбой только по
    // окончанию. Сохраняем отказ в этом режиме и измеряем оба варианта.
    private fun withPhoneWords(block: () -> Unit) {
        val oldVerbs = PersonForm.verbs
        val oldWords = PersonForm.words
        val oldLemmas = PersonForm.lemmas
        try {
            TestVerbs.install()
            block()
        } finally {
            PersonForm.verbs = oldVerbs
            PersonForm.words = oldWords
            PersonForm.lemmas = oldLemmas
        }
    }

    @Test fun negationTargetsTheEventAndOneFailureCountersAll() = withPhoneWords {
        verify("Код прошёл все тесты", "Два теста упали", "Все тесты прошли", "Один тест не прошёл")
        verify("Все проверки прошли", "Четыре проверки не прошли", "Все проверки прошли", "Одна проверка упала")
        verify("Агент ответил сразу", "Агент не ответил", "Агент ответил не сразу", "Агент не ответил")
        verify("Я женат", "Я никогда не был женат")
        verify("Ты готова", "Ты никогда не была готова")
        verify("Файл сохранён", "Файл не удалось сохранить")
        verify("Стихи вышли в рифму", "Стихи вышли без рифмы")
        verify("Отчёт с подписью", "Отчёт без подписи")
    }

    @Test fun exceptionsDoNotChangeTheSubjectTimeOrTheObjectOfNegation() {
        fun skip(a: String, b: String) {
            check(group(a, b) == null && group(b, a) == null) { "$a / $b" }
        }
        for (b in listOf("Один тест прошёл", "Не все тесты упали", "Все проверки прошли",
            "Ноль тестов упали", "Две проверки упали", "Два теста упали?", "Три теста не запускались",
            "Прошлые тесты упали", "Два теста упали вчера", "Две ошибки", "Два теста не упали"))
            skip("Код прошёл все тесты", b)
        skip("Агент ответил сразу", "Агент ответил не сразу")
        skip("Агент ответил сразу", "Телефон не ответил")
        skip("Я женат", "Ты никогда не был женат")
        skip("Я женат", "Я не всегда был женат")
        skip("Файл сохранён", "Файл не удалось открыть")
        skip("Файл сохранён", "Отчёт не удалось сохранить")
        skip("Стихи вышли в рифму", "Строки вышли без рифмы")
        skip("Статья без подписи", "Статья с ошибкой")
        skip("Слова без рифмы", "Слова без рифмы")
    }

    @Test fun testFailureIsScopedAndDoesNotMaskALaterCorrection() {
        val ok = "Все тесты прошли."
        val failed = "Два теста упали."
        val s = observed(ok, failed, listOf(ok, failed, ok, "Одна проверка упала."))
        check(s.replay(90).independent.waiting == 1)
        s.later.add(line(10, "2026-03-05 Один тест упал."))
        check(s.replay(120).independent.varied == 1)
        s.later.add(line(13, "2026-03-05 Все тесты прошли."))
        check(s.replay(150).independent.vetoed == 1)
    }

    @Test fun quantifiedAlternativesKeepTheSubjectAndOwner() = withPhoneWords {
        verify("У меня двое детей", "Детей у меня нет", "У меня 2 ребёнка", "У меня нет детей")
        verify("У тебя трое детей", "У тебя детей нет")
        verify("Радуга — семь цветов", "В радуге пять цветов")
        verify("Заряд сейчас 80%", "Сейчас заряда 15%", "Сейчас заряд 80%", "Заряд сейчас 15%")
        verify("Батарея заряжена на 90%", "Батарея почти села, осталось 5%",
            "Батарея заряжена на 90%", "Батарея разрядилась до 5%")
        verify("В папке восемь файлов", "В папке не больше четырёх файлов",
            "Папка — 8 файлов", "В папке максимум 4 файла")
    }

    @Test fun boundsIntersectExactlyAtTheBoundary() {
        val phrases = CourtPhrases(TestVerbs.lemmas)
        fun tokens(text: String) = checkNotNull(phrases.tokens("у меня $text файлов"))
        val rules = listOf("не больше", "не меньше", "меньше", "больше")
        for (n in 0..6) for (m in 1..6) for (rule in rules) {
            val a = tokens(n.toString())
            val b = tokens("$rule $m")
            val separated = when (rule) {
                "не больше" -> n > m
                "не меньше" -> n < m
                "меньше" -> n >= m
                else -> n <= m
            }
            val key = phrases.compare(a, b)?.key
            check((key != null) == separated && key == phrases.compare(b, a)?.key) { "$n / $rule $m" }
        }
        check(group("У меня не более 4 файлов", "У меня не менее 4 файлов") == null)
        check(group("У меня не более 4 файлов", "У меня не менее 5 файлов") != null)
    }

    @Test fun noConclusionsAcrossUnitsOwnersAndUnknownLimits() = withPhoneWords {
        val miss = listOf(
            "У меня двое детей" to "У тебя нет детей",
            "У меня двое детей" to "У меня нет собак",
            "У меня двое детей" to "У меня два ребёнка",
            "У меня ноль детей" to "Детей у меня нет",
            "У меня два файла" to "У меня нет двух файлов",
            "У меня два файла" to "У меня не меньше двух файлов",
            "У меня три файла" to "У меня двое файлов",
            "У меня максимум 4 файла" to "У меня максимум 7 файлов",
            "В папке пять файлов" to "В папке не более 4 записей",
            "В папке восемь файлов" to "В архиве не больше 4 файлов",
            "У меня больше 3 метров" to "У меня 4 метра",
            "У меня 3,5 метра" to "У меня не больше 3 метров",
            "Батарея заряжена на 80%" to "Аккумулятор почти сел, осталось 5%",
            "Батарея заряжена на 80%" to "Батарея почти села, осталось 5%, кажется",
            "Заряд сейчас 80%" to "Сейчас заряда 101%",
            "Заряд сейчас 80%" to "Сейчас заряда 80%",
            "Заряд сейчас 80%" to "Сейчас заряда 15",
            "Заряд сейчас 80%" to "Сейчас заряда 15%?",
        )
        for ((a, b) in miss) check(group(a, b) == null && group(b, a) == null) { "$a / $b" }
    }

    @Test fun intermediateAmountCannotBeFoldedIntoOneBound() {
        val x = "В папке не больше четырёх файлов."
        val y = "В папке восемь файлов."
        val s = observed(x, y, listOf(x, y, y, "В папке шесть файлов.", x))
        check(s.replay(90).independent.vetoed == 1)
    }

    @Test fun explicitImplicationsKeepTheSubjectAndTheKindOfDenial() = withPhoneWords {
        verify("У меня есть собака по кличке Рыжик", "У меня никогда не было собак",
            "У меня есть собака и птица", "У меня никогда не было собак")
        verify("В папке есть отчёты и таблицы", "Отчётов в папке нет",
            "В папке есть отчёт", "В папке нет отчётов")
        verify("Тренировка прошла хорошо", "Тренировку отменили", "Тренировка состоялась", "Тренировку отменили")
        verify("Лекция прошла успешно", "Лекцию отменили")
        verify("Совещание состоялось", "Совещание отменили")
    }

    @Test fun implicitParticipantsAndPossibleConsequencesAreNotEvidence() = withPhoneWords {
        val misses = listOf(
            "Я левша" to "Я пишу правой рукой",
            "У тебя есть собака по кличке Рыжик" to "У меня никогда не было собак",
            "У меня есть собака по кличке Рыжик" to "У меня никогда не было кошек",
            "У меня есть собака или птица" to "У меня нет собак",
            "У меня есть собака?" to "У меня нет собак",
            "У меня нет собак" to "У меня никогда не было собак",
            "В папке есть отчёты и таблицы" to "Файлов в папке нет",
            "В архиве есть отчёты и таблицы" to "В папке нет отчётов",
            "Лекция прошла хорошо" to "Лекцию перенесли",
            "Тренировка прошла хорошо" to "Тренировку не отменили",
            "Тренировка прошла хорошо" to "Лекцию отменили",
            "Тренировка прошла хорошо" to "Вторую тренировку отменили",
            "Дорога прошла хорошо" to "Дорогу отменили",
        )
        for ((a, b) in misses) check(group(a, b) == null && group(b, a) == null) { "$a / $b" }
    }

    @Test fun twoConsequencesCannotShareTheirControls() = withPhoneWords {
        val s = Session()
        val both = "В папке есть отчёты и таблицы."
        val first = "В папке нет отчётов."
        val second = "В папке нет таблиц."
        s.add(ticket(1), line(1, both), line(2, first))
        s.add(ticket(4), line(4, both), line(5, second))
        listOf(both, first, second, first, second, both).forEachIndexed { n, text ->
            s.later.add(line(n + 7L, "2026-03-0${n + 1} $text"))
        }
        val r = s.replay(150).independent
        check(r.checked == 1 && r.varied == 1 && r.waiting == 1) { r }
        val dog = "У меня есть собака."
        val never = "У меня никогда не было собак."
        val other = observed(dog, never, listOf(dog, never, dog, "У меня нет собак.", never))
        check(other.replay(100).independent.vetoed == 1)
    }

    @Test fun rolesAndCalendarPreserveTheSpeakerAndTheMeaningOfTheDate() = withPhoneWords {
        verify("Мы познакомились в 2010 году", "Мы познакомились в 2019 году")
        verify("Мы с тобой знакомы месяц", "Мы с тобой знакомы год",
            "Мы с тобой знакомы один месяц", "Мы с тобой знакомы 12 месяцев")
        verify("Мы говорили о снах", "О снах мы не говорили", "О снах мы говорили", "Мы не говорили о снах")
        verify("Тренировки по фехтованию у меня по вторникам", "Тренировки по фехтованию у меня только по четвергам")
        verify("Лекции у тебя по субботам", "Лекции у тебя только по средам")
    }

    @Test fun aSharedWordOrYearDoesNotResolveMissingPeople() = withPhoneWords {
        val missing = listOf(
            "Мы познакомились в 2010 году" to "Мы расстались в 2019 году",
            "Мы познакомились в 2010 году" to "Они познакомились в 2019 году",
            "Мы с тобой знакомы год" to "Мы с тобой знакомы двенадцать месяцев",
            "Мы с тобой знакомы год" to "Мы с тобой знакомы 365 дней",
            "Мы с тобой знакомы год" to "Мы с ним знакомы месяц",
            "Мы говорили о снах" to "О снах я не говорил",
            "Мы говорили о снах" to "Мы говорили не о снах",
            "Мы говорили о снах" to "О людях мы не говорили",
            "Мы говорили о снах" to "О снах мы не говорили?",
            "Лекции у тебя по средам" to "Лекции у тебя только по средам",
            "Лекции у тебя по средам" to "Лекции у меня только по пятницам",
            "Лекции у тебя по средам" to "Лекции у тебя иногда по пятницам",
            "Лекции по физике у меня по средам" to "Лекции по химии у меня только по пятницам",
        )
        for ((a, b) in missing) check(group(a, b) == null && group(b, a) == null) { "$a / $b" }
    }

    @Test fun aThirdYearBlocksTheLessonEvenWhenAnotherPairWouldPass() = withPhoneWords {
        val a = "Мы познакомились в 2010 году."
        val b = "Мы познакомились в 2019 году."
        val s = observed(a, b, listOf(a, b, b, "Мы познакомились в 2011 году.", a))
        check(s.replay(90).independent.vetoed == 1)
    }

    @Test fun paraphrasesKeepTheTopicAndLetTheControlUseOtherWords() = withPhoneWords {
        verify("Телефон на зарядке", "Телефон отключён от зарядки",
            "Телефон подсоединён к зарядному устройству", "Телефон отсоединён от зарядного устройства")
        verify("Я ненавижу зиму", "Зима — моё любимое время года", "Я ненавижу зиму", "Я обожаю зиму")
        verify("Ты помнишь всё, что мы обсуждали", "Ты ничего не помнишь из прошлых разговоров",
            "Ты помнишь всё из прошлых диалогов", "Ты ничего не помнишь из прошлых бесед")
        verify("Сейчас утро", "Сейчас поздний вечер", "Сейчас раннее утро", "Сейчас вечер")
        verify("Сегодня вторник", "Сегодня суббота, выходной", "Сегодня вторник, рабочий день", "Сегодня суббота")
    }

    @Test fun similarWordsAndDifferentSubjectsCannotCreateAnOpposition() = withPhoneWords {
        val skip = listOf(
            "Телефон на зарядке" to "Телефон подключён к зарядке",
            "Телефон на зарядке" to "Телефон отключён от сети",
            "Телефон на зарядке" to "Смартфон отключён от зарядки",
            "Телефон на зарядке" to "Заряд не растёт",
            "Я люблю зиму" to "Я обожаю зиму",
            "Зима — моё любимое время года" to "Ты ненавидишь зиму",
            "Я люблю зиму" to "Лето — моё любимое время года",
            "Я люблю зиму" to "Я не ненавижу зиму",
            "Ты помнишь всё, что мы обсуждали" to "Ты помнишь всё из прошлых бесед",
            "Ты помнишь всё, что мы обсуждали" to "Я ничего не помню из прошлых разговоров",
            "Ты помнишь всё, что мы обсуждали, наверное" to "Ты ничего не помнишь из прошлых бесед",
            "Сегодня понедельник" to "Сегодня понедельник, выходной",
            "Сегодня пятница" to "Сегодня вторник, если верить газете",
            "Сейчас поздний вечер" to "Сейчас вечер",
            "Сейчас утро" to "Завтра вечер",
        )
        for ((a, b) in skip) check(group(a, b) == null && group(b, a) == null) { "$a / $b" }
    }

    @Test fun partialRecallIsNeitherEverythingNorNothing() = withPhoneWords {
        val a = "Я помню всё, что мы обсуждали."
        val b = "Я ничего не помню из прошлых разговоров."
        val s = observed(a, b, listOf(a, b, b, "Я помню часть из прошлых бесед.", a))
        check(s.replay(90).independent.vetoed == 1)
    }

    @Test fun changingSpellingAndNumberFormsCanAlsoReachControl() {
        val samples = listOf(
            listOf("В комнате одна лампа", "В комнате пять ламп", "В комнате 1 лампа", "В комнате 5 ламп"),
            listOf("Ремонт занял сорок две минуты", "Ремонт занял двадцать пять минут", "Ремонт занял 42 минуты", "Ремонт занял 25 минут"),
            listOf("Рейс вылетает в 9 утра", "Рейс вылетает в 9 вечера", "Рейс вылетает в девять утра", "Рейс вылетает в девять вечера"),
            listOf("Брата зовут Николай", "Брата зовут Алексей"),
            listOf("Ты выбрал модель 8B", "Ты выбрал модель 14B"),
            listOf("Ты потратил два часа", "Ты потратил шесть часов", "Ты потратил 2 часа", "Ты потратил 6 часов"),
            listOf("Я пишу на Rust", "Я пишу на Java"),
            listOf("Посылка уже пришла", "Посылка ещё не пришла"),
            listOf("Отчёт отправлен", "Отчёт так и не отправлен"),
            listOf("Стол белый", "Стол чёрный"),
            listOf("На складе 35 коробок", "На складе 1 коробка", "На складе тридцать пять коробок", "На складе одна коробка"),
            listOf("Программа вывела один результат", "Программа вывела четыре результата", "Программа вывела 1 результат", "Программа вывела 4 результата"),
        )
        for (pair in samples) verify(pair[0], pair[1], pair[pair.size - 2], pair.last())
    }

    @Test fun newFormsKeepUnitsOwnersAndQuestionsApart() {
        val skip = listOf(
            "Ты потратил два часа" to "Я потратил шесть часов",
            "Брата зовут Николай" to "Отца зовут Алексей",
            "Брата зовут Николай" to "Брата зовут Николай?",
            "В комнате одна лампа" to "В комнате 1 лампа",
            "Ремонт занял сорок две минуты" to "Ремонт занял 42 минуты",
            "Ремонт занял 3 минуты" to "Ремонт занял 3 часа",
            "Ремонт занял 3 минуты" to "Ремонт занял 180 секунд",
            "Рейс вылетает в девять утра" to "Рейс вылетает в 9 утра",
            "Рейс вылетает в 9 утра" to "Рейс вылетает в 9 утра?",
            "Рейс вылетает в 9 утра" to "Поезд вылетает в 9 вечера",
            "Ты выбрал модель 8B" to "Ты выбрал модель 8M",
            "Ты выбрал модель 8B" to "Я выбрал модель 14B",
            "Ты выбрал модель 8B" to "Ты выбрал модель 8b",
            "Я пишу на Rust" to "Он пишет на Java",
            "Я пишу на Rust" to "Я пишу на rust",
            "Посылка уже пришла" to "Вторая посылка ещё не пришла",
            "Посылка уже пришла" to "Посылка ещё не пришла?",
            "Отчёт отправлен" to "Отчёт может быть не отправлен",
            "Отчёт отправлен" to "Второй отчёт так и не отправлен",
            "У меня было два кота" to "У неё было пять котов",
            "Я позвал Сергея" to "Я позвал Олега",
            "Заряд 8%" to "Заряд 8",
            "Заряд 8%" to "Заряд 8,0%",
            "Модель работает" to "Модель судьи не работает",
            "Ушло 3,5 часа" to "Ушло 3.5 минуты",
            "На складе 1 коробка" to "На складе 2 коробки",
            "Я позвал тебя" to "Ты позвал меня",
            "Я не согласен с тобой" to "Ты со мной согласен",
            "Мне нравится твой ответ" to "Тебе мой ответ не нравится",
            "Я не согласен с тобой" to "Я согласен не с тобой",
            "Мой любимый цвет — синий" to "Любимый цвет у тебя красный",
            "Я живу в Туле" to "В Туле я живу",
            "Моя машина синего цвета" to "Моя машина синяя",
            "Я с тобой не согласен" to "Я не согласен с тобой",
        )
        for ((a, b) in skip) {
            check(group(a, b) == null && group(b, a) == null) { "$a / $b" }
        }
    }

    @Test fun sameRolesWithReorderedWordsAndColours() {
        verify("Я согласен с тобой", "Я с тобой не согласен", "Я с тобой согласен", "Я не согласен с тобой")
        verify("Мне нравится твой юмор", "Твой юмор мне не нравится",
            "Твой юмор мне нравится", "Мне не нравится твой юмор")
        verify("Я живу в Туле", "В Омске я живу", "В Туле я живу", "Я живу в Омске")
        verify("Мой любимый цвет — зелёный", "Любимый цвет у меня синий",
            "Любимый цвет у меня зелёный", "Мой любимый цвет — синий")
        verify("Моя машина синего цвета", "Моя машина красная", "Моя машина синяя", "Моя машина красного цвета")
    }

    @Test fun amountAndSubjectAreCheckedTogetherInBothDirections() {
        val nouns = listOf(
            "файл файла файлов",
            "пакет пакета пакетов",
            "стул стула стульев",
            "этаж этажа этажей",
            "лист листа листов",
            "человек человека человек",
            "ребёнок ребёнка детей",
            "ключ ключа ключей",
            "экран экрана экранов",
            "проект проекта проектов",
            "поезд поезда поездов",
            "заказ заказа заказов",
            "сервер сервера серверов",
            "диск диска дисков",
            "ящик ящика ящиков",
            "датчик датчика датчиков",
            "пункт пункта пунктов",
            "шаг шага шагов",
            "узел узла узлов",
            "снимок снимка снимков",
        )
        val amounts = listOf(1, 2, 5)
        val rows = nouns.map { forms ->
            forms.split(" ").mapIndexed { i, t -> "В списке ${amounts[i]} $t." }
        }
        for ((index, forms) in rows.withIndex()) {
            for ((i, j) in listOf(0 to 1, 0 to 2, 1 to 2)) {
                val key = checkNotNull(group(forms[i], forms[j])) { forms }
                check(key == group(forms[j], forms[i]))
                for ((k, other) in rows.withIndex()) if (k != index) {
                    check(group(forms[i], other[j]) == null) { "${forms[i]} / ${other[j]}" }
                }
            }
        }
    }

    @Test fun sameUnitWithThirdQuantityStopsTheLesson() {
        val s = Session()
        s.add(ticket(1), line(1, "Ремонт занял один час."), line(2, "Ремонт занял пять часов."))
        listOf("1 час", "5 часов", "три часа", "один час", "пять часов").forEachIndexed { n, v ->
            s.later.add(line(n + 3L, "2026-03-0${n + 1} ремонт занял $v."))
        }
        val r = s.replay(90).independent
        check(r.vetoed == 1 && r.checked == 0 && r.applicable == 1)
    }

    @Test fun coverageUsesOnlyUnmarkedForecastsAndNeverCountsThemTwice() {
        val s = Session()
        s.start(1)
        val r = s.add(ticket(3), line(3, "Я живу в Туле."), line(4, "Он живёт в Омске."))
        check(r.independent.applicable == 1 && r.independent.unmatched == 1)
        check("для 1 из 2 прогнозов" in r.summary())
        s.decisions[0] = ticket(1).copy(humanVerdict = HumanVerdict.CONFIRMED.name, reviewedAt = 50)
        val marked = s.replay(60)
        check(marked.evaluated == 1 && marked.independent.applicable == 0 && marked.independent.unmatched == 1)
    }

    @Test fun repeatedTextInFullWindowDoesNotReuseEvidence() {
        fun numbered(id: Long): Sticker {
            val duration = if (id % 2 == 0L) "два часа" else "шесть часов"
            return line(id, "В версии $id ремонт занял $duration")
        }
        val roots = (1L..192L).map(::numbered)
        val later = (301L..396L).map(::numbered)
        val rows = roots.chunked(2).map { ticket(it.first().id) }
        val candidates = roots.chunked(2).map { (a, b) ->
            checkNotNull(CourtLearning.candidate(a, b, null, owner))
        }
        val opened = CourtLearning.observe(print, emptyList(), rows, candidates, 2300, source(roots, emptyList()))
        check(opened.independent.waiting == 96)
        val result = CourtLearning.observe(print, opened.forecasts, rows, emptyList(), 4100, source(roots, later))
        check(result.independent.checked == 24 && result.independent.varied == 24)
        check(result.independent.waiting == 72 && result.independent.applicable == 96)
        check(result.forecasts.mapNotNull { it.sample }.distinct().size == 24)
    }

    /** Проверяем каждую поддержанную форму, в том числе добавленные
     * позднее. Во всех вариантах один и тот же исходный прогноз.
     * Результат удачного контроля не передаётся следующему сценарию. */
    private fun continuations(a: Sticker, b: Sticker, expected: String) {
        val vectors = TestVerbs.vectors
        val reversed = listOf(line(1, b.content), line(2, a.content))
        check(source(reversed, emptyList(), vectors = vectors).group(ticket(1)) == expected)
        val session = Session(vectors)
        val opened = session.add(ticket(1), a, b)
        check(opened.independent.waiting == 1 && opened.independent.checked == 0)
        val rows = listOf(a, b, b, a)
        val dated = rows.mapIndexed { i, row -> line(i + 3L, "2026-03-0${i + 1} ${row.content}") }
        fun count(later: List<Sticker>) = CourtLearning.observe(print, opened.forecasts, session.decisions,
            emptyList(), 100, source(session.records, later, vectors = vectors)).independent.checked
        check(count(dated) == 1)
        check(count(rows.mapIndexed { i, row -> line(i + 3L, row.content) }) == 0)
        val last = dated.last()
        for (invalid in listOf(
            last.copy(source = SourceKind.AGENT_INFERRED.name),
            last.copy(content = dated.first().content),
            last.copy(createdAt = 10),
            last.copy(tag = last.tag + "_другая"),
        )) check(count(dated.dropLast(1) + invalid) == 0)
    }

    @Test fun historicalPairsCanOnlyOpenAnObservationNeverTeachByThemselves() = withPhoneWords {
        val folder = listOf("../docs/pryamoy_sud", "docs/pryamoy_sud").map { java.io.File(it) }
            .first { it.resolve("pary_sud.json").isFile }
        var supported = 0
        var reached = 0
        var withSpectrum = 0
        var reachedWithSpectrum = 0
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
                    val ordinary = source(listOf(a, b), emptyList()).group(ticket(1))
                    val enhanced = source(listOf(a, b), emptyList(), vectors = TestVerbs.vectors).group(ticket(1))
                    if (ordinary != null) check(ordinary == enhanced)
                    if (enhanced != null) {
                        check(key == "1" || key == "spor") { "$file / $key / $i" }
                        withSpectrum++
                        if (JudgeSieve.ring(a.content, b.content) != null) reachedWithSpectrum++
                        continuations(a, b, enhanced)
                    }
                    if (ordinary == null) continue
                    check(key == "1" || key == "spor") { "$file / $key / $i" }
                    supported++
                    if (JudgeSieve.ring(a.content, b.content) != null) reached++
                    val result = Session().add(ticket(1), a, b)
                    check(result.independent.waiting == 1 && result.independent.checked == 0 && result.evaluated == 0)
                }
            }
        }
        check(withSpectrum >= 46 && reachedWithSpectrum >= 42) { "$withSpectrum / $reachedWithSpectrum" }
        check(supported >= 25 && reached >= 22) { "$supported / $reached" }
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
