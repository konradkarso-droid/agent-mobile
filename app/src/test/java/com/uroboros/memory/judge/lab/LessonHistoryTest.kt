package com.uroboros.memory.judge.lab

import com.uroboros.memory.SourceKind
import com.uroboros.memory.judge.MemoryJudge.Judgement
import com.uroboros.memory.judge.MemoryJudge.Verdict
import com.uroboros.memory.judge.lab.KnowledgeForge.Stage
import com.uroboros.memory.judge.lab.KnowledgeForge.Ticket
import com.uroboros.memory.judge.lab.LateCourt.Cause
import com.uroboros.memory.judge.lab.LateCourt.Finding
import com.uroboros.memory.judge.lab.LateCourt.Observation
import com.uroboros.memory.judge.lab.LateCourt.Review
import com.uroboros.memory.judge.lab.LateCourt.Step
import com.uroboros.memory.nav.PersonForm
import com.uroboros.memory.nav.TestVerbs
import java.nio.file.Files
import java.nio.file.Path
import java.time.YearMonth
import org.junit.Test

class LessonHistoryTest {
    private val key = StreamKey("автор урока", "мой разговор", "тайная тема")
    private val ticket = Ticket(Stage.READ, "", judgement = Judgement('1', '1', Verdict.DISPUTE))
    private val x = Observation("владелец", "утро", "объект", true)
    private val same = x.copy(yes = false)
    private val time = same.copy(period = "вечер")
    private val person = same.copy(actor = "коллега")
    private val whenText = "Это было в разное время."
    private val whoText = "Это были разные люди."
    private val both = "Это были разные люди и это было в разное время."

    private fun LateCourt.open(pair: Long, scope: StreamKey = key) =
        checkNotNull(watch(scope, pair - 1, pair, "Уникальный текст", "Вторая запись", ticket))

    private fun LateCourt.period(pair: Long, scope: StreamKey = key): Cause {
        val first = open(pair, scope)
        check(hear(pair + 1, scope, pair, whenText, pair + 1)?.step == Step.NEED_CONTROL)
        check(verify(pair + 2, scope, pair, pair + 2, x, time)?.learned == true)
        return first.first
    }

    private fun trained() = LateCourt().apply {
        for (pair in listOf(2L, 6L, 10L)) check(period(pair) == Cause.PERSON)
    }

    private fun withFile(test: (Path) -> Unit) {
        val dir = Files.createTempDirectory("lessons-")
        try { test(dir.resolve("history")) } finally { dir.toFile().deleteRecursively() }
    }

    @Test fun lossOfFirstSupportChangesNextChoiceBeforeReplacement() {
        val loop = trained()
        val second = loop.status(key, 6)
        check(loop.hear(13, key, 1, whoText, 13)?.review == Review.SUSPENDED)
        check(loop.open(15).first == Cause.PERSON)
        check(loop.status(key, 6) == second)
        check(loop.verify(16, key, 2, 16, x, person)?.review == Review.REPLACED)
        check(loop.status(key, 2)?.previous == setOf(Cause.PERIOD))
        check(loop.status(key, 2)?.cause == Cause.PERSON)
        check(loop.verify(17, key, 2, 17, x, person) == null)
    }

    @Test fun originalInquiryIsFrozenButSeparateSuccessfulComparisonsStillCount() {
        val loop = trained()
        val forecast = loop.open(14)
        check(forecast.first == Cause.PERIOD)
        val change = checkNotNull(loop.hear(15, key, 2, "Поправка, это были разные люди.", 15))
        check(change.affected == listOf(14L) && !change.learned && change.finding == null)
        check(loop.status(key, 14) == forecast)
        check(loop.verify(16, key, 2, 16, x, person)?.review == Review.REPLACED)
        loop.hear(17, key, 14, whenText, 17)
        check(loop.verify(18, key, 14, 18, x, time)?.first == forecast.first)
        check(loop.open(20).first == Cause.PERIOD)
    }

    @Test fun falseAccusationRestoresOnceAndNeverInventsAWinner() {
        val loop = trained()
        check(loop.hear(13, key, 2, whoText, 13)?.review == Review.SUSPENDED)
        check(loop.hear(14, key, 2, whoText, 14) == null)
        check(loop.verify(15, key, 2, 15, x, same) == null)
        val back = checkNotNull(loop.verify(16, key, 2, 16, x, time))
        check(back.review == Review.RESTORED && !back.learned)
        check(loop.open(18).first == Cause.PERIOD)
        check(loop.open(20).first == Cause.PERSON)
        val short = LateCourt()
        short.period(2)
        short.period(6)
        repeat(3) { i ->
            val t = 9L + 2 * i
            short.hear(t, key, 6, whoText, t)
            check(short.verify(t + 1, key, 6, t + 1, x, time)?.review == Review.RESTORED)
        }
        check(short.open(16).first == Cause.PERSON)
    }

    @Test fun disputedEvidenceCannotConfirmItself() {
        val loop = trained()
        val hold = checkNotNull(loop.verify(13, key, 2, 13, x, person))
        check(hold.review == Review.SUSPENDED && hold.cause == null)
        check(loop.verify(14, key, 2, 14, x, person) == null)
        check(loop.hear(15, key, 2, whoText, 15)?.review == Review.SUSPENDED)
        check(loop.verify(16, key, 2, 13, x, person) == null)
        check(loop.verify(17, key, 2, 17, x, person)?.review == Review.REPLACED)
        check(loop.hear(18, key, 1, whenText, 18)?.review == Review.SUSPENDED)
        check(loop.verify(19, key, 1, 19, x, time)?.review == Review.REPLACED)
        // Обе поправки вернули исходное основание. Два реальных выигрыша
        // сохраняются ровно как без поправок. Второй подсказки нет.
        val unchanged = trained()
        check(loop.open(21) == unchanged.open(21))
        check(loop.open(23).first == Cause.PERSON)
    }

    @Test fun noSilentReversalOnHearsayUnknownSourceOrAnotherTopic() {
        val loop = trained()
        val old = loop.status(key, 2)
        check(loop.hear(13, key, null, whoText, 13) == null)
        check(loop.hear(14, key, 2, whoText, null) == null)
        check(loop.hear(15, key, 2, whoText, 1) == null)
        check(loop.hear(16, key, 2, whoText, 16, SourceKind.AGENT_INFERRED) == null)
        check(loop.hear(17, key, 2, "Он говорил, что это были разные люди.", 17) == null)
        check(loop.hear(18, key.copy(author = "другой"), 2, whoText, 18) == null)
        check(loop.hear(19, key.copy(topic = "другая"), 2, whoText, 19) == null)
        check(loop.verify(20, key.copy(conversation = "чужой"), 2, 20, x, person) == null)
        check(loop.hear(21, key, 2, whenText, 21) == null)
        check(loop.status(key, 2) == old && loop.open(23).first == Cause.PERIOD)
    }

    @Test fun multipleDifferencesAreCheckedTogetherAndGiveNoSingleHint() {
        val loop = trained()
        val bothChanged = person.copy(period = time.period)
        check(loop.hear(13, key, 10, both, 13)?.review == Review.SUSPENDED)
        check(loop.verify(14, key, 10, 14, x, person) == null)
        val fixed = checkNotNull(loop.verify(15, key, 10, 15, x, bothChanged))
        check(fixed.causes == setOf(Cause.PERSON, Cause.PERIOD) && fixed.cause == null)
        check(!fixed.learned && fixed.review == Review.REPLACED && fixed.finding == Finding.FALSE_ALARM)
        check(loop.open(17).first == Cause.PERSON)
        check(loop.hear(18, key, 17, both, 18)?.step == Step.NEED_CONTROL)
        check(loop.verify(19, key, 17, 19, x, bothChanged)?.causes == fixed.causes)
        loop.open(21)
        loop.hear(22, key, 21, both, 22)
        check(loop.verify(23, key, 21, 23, x, time)?.step == Step.ABSTAIN)
    }

    @Test fun revisingFindingPreservesTheTicketAndNoExtraCreditForSharedRoots() {
        val loop = LateCourt()
        val outside = Ticket(Stage.OUTSIDE, "")
        loop.watch(key, 1, 2, "а", "б", outside)
        loop.watch(key, 1, 3, "а", "в", ticket)
        for (id in 2L..3L) {
            loop.hear(id * 2, key, id, whenText, id * 2)
            loop.verify(id * 2 + 1, key, id, id * 2 + 1, x, time)
        }
        check(loop.hear(8, key, 1, whoText, 8) == null)
        loop.hear(9, key, 2, "Первая запись ошибочна, вторая верна.", 9)
        val revised = checkNotNull(loop.verify(10, key, 2, 10, x, same))
        check(revised.finding == Finding.QUEUE && !revised.learned && outside.stage == Stage.OUTSIDE)
        loop.hear(11, key, 3, whoText, 11)
        check(loop.verify(12, key, 3, 12, x, person)?.learned == false)
    }

    @Test fun delayedFeedbackAndSuspensionSurviveRestartWithoutRawMessages() = withFile { path ->
        var loop = trained()
        loop.open(14)
        loop.open(16)
        loop.hear(17, key, 14, whenText, 17)
        loop.verify(18, key, 16, 18, x, person)
        val pending = loop.hear(19, key, 2, whoText, 19)
        loop.hear(20, key, 2, whenText, null)
        loop.save(path)
        val data = String(Files.readAllBytes(path))
        for (text in listOf(key.author, key.conversation, key.topic, "Уникальный текст", whenText, x.actor))
            check(text !in data)
        loop = LateCourt.restore(path)
        check(loop.status(key, 2) == pending)
        check(runCatching { loop.verify(20, key, 2, 20, x, person) }.isFailure)
        check(loop.hear(21, key, 16, whoText, 21)?.cause == Cause.PERSON)
        check(loop.verify(22, key, 2, 22, x, person)?.review == Review.REPLACED)
        check(loop.verify(23, key, 14, 23, x, time)?.cause == Cause.PERIOD)
        loop.save(path)
        val copy = LateCourt.restore(path)
        check(copy.status(key, 2) == loop.status(key, 2))
        check(copy.open(25) == loop.open(25))
    }

    @Test fun corruptFileAndStaleWriterCannotOverwriteNewerResults() = withFile { path ->
        val loop = trained()
        loop.save(path)
        val other = LateCourt.restore(path)
        loop.hear(13, key, 2, whoText, 13)
        loop.save(path)
        check(runCatching { other.save(path) }.isFailure)
        val current = Files.readAllBytes(path)
        for (invalid in listOf(current.copyOf(9), current + 1.toByte(), current.reversedArray())) {
            Files.write(path, invalid)
            check(runCatching { LateCourt.restore(path) }.isFailure)
            check(runCatching { loop.save(path) }.isFailure)
            check(Files.readAllBytes(path).contentEquals(invalid))
        }
    }

    @Test fun anchoredCalendarDisagreementSuspendsOnlyTheMatchedSchedule() = withFile { path ->
        val saved = Triple(PersonForm.verbs, PersonForm.words, PersonForm.lemmas)
        try {
            TestVerbs.install()
            val shadow = ShadowCourt(TestVerbs.lemmas)
            var loop = LateCourt(shadow)
            val vote = Ticket(Stage.READ, "", judgement = Judgement('4', '4', Verdict.NO_DISPUTE))
            loop.watch(key, 1, 2, CourtStudy.FIRST, CourtStudy.SECOND, vote, YearMonth.of(2026, 10))
            loop.hear(3, key, null, "До ноября я работал по субботам, а с ноября не работаю.", 3)
            loop.hear(4, key, null, "Я работал 2026-10-17.", 4)
            loop.save(path)
            check(runCatching { LateCourt.restore(path) }.isFailure)
            loop = LateCourt.restore(path, shadow)
            check(loop.hear(5, key, null, "Я не работал 2026-11-21.", 5)?.learned == true)
            check(loop.hear(6, key, null, "Я работал 2026-11-14.", 6) == null)
            check(loop.hear(7, key, null, "Я работал 2026-11-21.", 7)?.review == Review.SUSPENDED)
            check(loop.hear(8, key, 1, whoText, 8)?.review == Review.SUSPENDED)
            check(loop.verify(9, key, 1, 9, x, person)?.review == Review.REPLACED)
        } finally {
            PersonForm.verbs = saved.first
            PersonForm.words = saved.second
            PersonForm.lemmas = saved.third
        }
    }

    @Test fun revokedProposalCannotReturnThroughOldCheck() {
        val loop = trained()
        loop.hear(13, key, 2, whoText, 13)
        val withdrawn = checkNotNull(loop.hear(14, key, 2, "Речь об одном человеке.", 14))
        check(withdrawn.review == Review.SUSPENDED && withdrawn.causes.isEmpty())
        check(loop.verify(15, key, 2, 15, x, person) == null)
        check(loop.verify(16, key, 2, 16, x, time)?.review == Review.RESTORED)
    }

    @Test fun oldCorrectionDoesNotReplaceNewerVerifiedHint() {
        val loop = LateCourt()
        loop.open(2)
        loop.hear(3, key, 2, whoText, 3)
        loop.verify(4, key, 2, 4, x, person)
        for (pair in listOf(6L, 10L, 14L)) loop.period(pair)
        loop.hear(17, key, 2, "Это разные предметы.", 17)
        val fixed = loop.verify(18, key, 2, 18, x, same.copy(subject = "письмо"))
        check(fixed?.review == Review.REPLACED)
        check(loop.open(20).first == Cause.PERIOD)
    }

    @Test fun changingHintWithoutChangingItsSourceCannotCreateWins() {
        val loop = LateCourt()
        loop.open(2)
        loop.hear(3, key, 2, whoText, 3)
        loop.verify(4, key, 2, 4, x, person)
        loop.period(6)
        loop.period(10)
        loop.hear(13, key, 2, whenText, 13)
        loop.verify(14, key, 2, 14, x, time)
        // Подсказка от первой пары была про человека. Её воображаемый
        // выигрыш на второй паре нельзя прибавить к реальному на третьей.
        check(loop.open(16).first == Cause.PERSON)
    }

    @Test fun overlappingReviewsAreIsolatedAcrossStreams() {
        val loop = trained()
        val second = key.copy(topic = "отдельно")
        for (pair in listOf(14L, 18L, 22L)) loop.period(pair, second)
        check(loop.hear(25, key, 2, whoText, 25)?.review == Review.SUSPENDED)
        check(loop.hear(26, key, 10, whoText, 26)?.review == Review.SUSPENDED)
        check(loop.verify(27, key, 2, 27, x, time)?.review == Review.RESTORED)
        check(loop.open(29).first == Cause.PERSON)
        check(loop.open(31, second).first == Cause.PERIOD)
        check(loop.status(key, 10)?.review == Review.SUSPENDED)
    }
}
