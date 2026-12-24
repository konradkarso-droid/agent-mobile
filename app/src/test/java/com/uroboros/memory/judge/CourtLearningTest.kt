package com.uroboros.memory.judge

import com.uroboros.memory.SourceKind
import com.uroboros.memory.Sticker
import com.uroboros.memory.judge.CourtLearning.Forecast
import com.uroboros.memory.judge.HumanVerdict.CONFIRMED
import com.uroboros.memory.judge.HumanVerdict.MISS
import com.uroboros.memory.judge.HumanVerdict.UNREVIEWED
import com.uroboros.memory.judge.lab.ForgeReview.Check
import com.uroboros.memory.nav.Place
import com.uroboros.memory.nav.TestVerbs
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Test

class CourtLearningTest {
    private val print = "судья"
    private val dispute = MemoryJudge.Verdict.DISPUTE.name
    private fun row(i: Long) = JudgeVerdict(2 * i - 1, 2 * i, print, "1", "1", dispute, 10 * i, 1)
    private fun JudgeVerdict.mark(mark: HumanVerdict = MISS, at: Long = judgedAt + 2) =
        copy(humanVerdict = mark.name, reviewedAt = at)

    private fun text(id: Long) = Sticker(id = id, content = "Закрыта дверь.", tag = "метка")
    private fun candidate(v: JudgeVerdict, axis: Check? = Check.WHEN) = checkNotNull(
        CourtLearning.candidate(text(v.firstId), text(v.secondId), axis, null))

    private class Batch {
        val rows = mutableListOf<JudgeVerdict>()
        var history: List<Forecast> = emptyList()
    }

    private fun Batch.next(i: Long, axis: Check? = Check.WHEN): CourtLearning.Result {
        val r = row(i)
        rows.add(r)
        val result = CourtLearning.observe(print, history, rows.reversed(), listOf(candidate(r, axis)), r.judgedAt + 1)
        history = result.forecasts
        return result
    }

    private fun train(): Batch = Batch().apply {
        for (i in 1L..3L) {
            check(!next(i).forecasts.last().warned)
            rows[rows.lastIndex] = row(i).mark()
        }
    }

    @Test fun warningIsOneUseAndNoOutcomeIsNotALoss() {
        val batch = train()
        val r = batch.next(4)
        check(r.forecasts.last().warned && r.evaluated == 3 && r.gains == 0)
        val again = CourtLearning.observe(print, r.forecasts, batch.rows, listOf(candidate(row(4))), 45)
        check(again == r)
        val waiting = batch.next(5)
        check(!waiting.forecasts.last().warned && waiting.evaluated == 3 && waiting.losses == 0)
        batch.rows[3] = row(4).mark(at = 57)
        val settled = batch.next(6)
        check(settled.forecasts.last().warned && settled.gains == 1 && settled.misses == 4)
    }

    @Test fun lossRemovesAdvantageAndTwoFreshWinsAreNeeded() {
        val batch = train()
        check(batch.next(4).forecasts.last().warned)
        batch.rows[3] = row(4).mark(CONFIRMED)
        for (i in 5L..7L) {
            val result = batch.next(i)
            check(result.losses == 1 && !result.forecasts.last().warned)
            batch.rows[batch.rows.lastIndex] = row(i).mark()
        }
        check(batch.next(8).forecasts.last().warned)
    }

    @Test fun withdrawingOrChangingEvidenceReevaluatesOnlyFutureChoices() {
        for (replacement in listOf(row(1), row(1).mark(CONFIRMED, 47))) {
            val batch = train()
            val old = batch.next(4).forecasts.last()
            batch.rows[3] = row(4).mark()
            batch.rows[0] = replacement
            batch.rows[1] = row(2)
            val revised = batch.next(5)
            check(revised.forecasts[3] == old.copy(firstReview = 42L) && old.warned && revised.gains == 1)
            check(!revised.forecasts.last().warned)
        }
    }

    @Test fun correctionIsNotASecondVoteOrANewHint() {
        val batch = train()
        batch.rows[0] = row(1).mark(CONFIRMED, 37)
        val corrected = batch.next(4)
        check(corrected.evaluated == 3 && corrected.misses == 2 && !corrected.forecasts.last().warned)
        check(corrected.forecasts.first().firstReview == 12L)
    }

    @Test fun noTrainingFromArchiveAnotherJudgeSimultaneousOrUnusableGrade() {
        val archived = row(1).mark()
        val initial = CourtLearning.observe(print, emptyList(), listOf(archived), listOf(candidate(archived)), 20)
        check(initial.forecasts.isEmpty() && initial.ignored == 1)
        val first = Batch().next(1)
        for (r in listOf(row(1).mark(at = 11), row(1).mark(at = 20), row(1).mark(at = 21),
            row(1).copy(humanVerdict = MISS.name), row(1).mark().copy(humanVerdict = "иной"))) {
            val result = CourtLearning.observe(print, first.forecasts, listOf(r), emptyList(), 20)
            check(result.evaluated == 0 && result.ignored == 1)
        }
        for (r in listOf(archived.copy(loadFingerprint = "другой"), archived.copy(judgedAt = 9),
            archived.copy(forward = "4"), archived.copy(verdict = "NO_DISPUTE"))) {
            val result = CourtLearning.observe(print, first.forecasts, listOf(r), emptyList(), 20)
            check(result.forecasts.isEmpty() && result.evaluated == 0)
        }
        check(CourtLearning.observe(print, first.forecasts, emptyList(), emptyList(), 20).forecasts.isEmpty())
    }

    @Test fun batchCannotPredictItselfAndLateGradesAreAppliedInReceiptOrder() {
        val initial = (1L..4L).map { row(it) }
        val candidates = initial.map { candidate(it) }
        val frozen = CourtLearning.observe(print, emptyList(), initial.reversed(), candidates, 50)
        check(frozen.forecasts.none { it.warned || it.proposedBy != null })
        val marked = initial.mapIndexed { n, row -> row.mark(at = 60L - n) }
        val next = row(7)
        val result = CourtLearning.observe(print, frozen.forecasts, marked + next, listOf(candidate(next)), 71)
        check(result.evaluated == 4 && result.gains == 0 && result.losses == 0)
        // Первым открыли первый спор, но последней пришла его оценка.
        check(result.forecasts.last().proposedBy == frozen.forecasts.first().key)
        check(result.forecasts.none { it.warned })
    }

    @Test fun boundedWindowDropsMissingLessonsWithoutRewritingPastPredictions() {
        val batch = train()
        val previous = batch.next(4).forecasts.last()
        val next = row(5)
        val left = listOf(row(4).mark(), next)
        val result = CourtLearning.observe(print, batch.history, left, listOf(candidate(next)), 51)
        check(previous.warned && result.gains == 1 && result.evaluated == 1)
        check(result.forecasts.size == 2 && !result.forecasts.last().warned)
        check(result.forecasts.first().key == previous.key)
        val overflow = (1L..CourtShadow.SNAPSHOT_LIMIT + 1L).map { row(it) }
        check(runCatching { CourtLearning.observe(print, emptyList(), overflow, emptyList(), 5000) }.isFailure)
    }

    /** Отрицательный контроль. Перебираем все цепочки одинаково часто.
     * Результат следующего хода независим от предыдущих. Положительный
     * баланс здесь был бы поводом искать утечку будущей оценки. */
    @Test fun exhaustiveTenGradesWithNoSignalGiveNoNetAdvantage() {
        var warningsRight = 0
        var warningsWrong = 0
        val series = IntArray(3)
        val pairs = (1L..10L).map { row(it) }
        val candidates = pairs.map { candidate(it) }
        for (sequence in 0 until 1024) {
            val marked = mutableListOf<JudgeVerdict>()
            var history = emptyList<Forecast>()
            var consecutive = 0
            for ((i, pair) in pairs.withIndex()) {
                val state = CourtLearning.observe(print, history, marked + pair,
                    listOf(candidates[i]), pair.judgedAt + 1)
                history = state.forecasts
                check(state.evaluated == i && history.size == i + 1)
                check(history.last().warned == (consecutive >= 3))
                val missed = sequence and (1 shl i) != 0
                marked.add(pair.mark(if (missed) MISS else CONFIRMED))
                consecutive = if (missed) consecutive + 1 else 0
            }
            val result = CourtLearning.observe(print, history, marked, emptyList(), 103)
            check(result.evaluated == 10 && result.misses == sequence.countOneBits())
            warningsRight += result.gains
            warningsWrong += result.losses
            series[1 + result.gains.compareTo(result.losses)]++
        }
        check(warningsRight == 448 && warningsWrong == 448)
        check(series.toList() == listOf(233, 655, 136))
    }

    @Test fun noDuplicatesForSharedRoots() {
        val shared = row(2).copy(firstId = 2L)
        val rows = listOf(shared, row(1))
        val r = CourtLearning.observe(print, emptyList(), rows, rows.map { candidate(it) }, 25)
        check(r.forecasts.size == 1 && r.shared == 1)
        val marks = rows.map { it.mark(at = 27) }
        val checked = CourtLearning.observe(print, r.forecasts, marks, emptyList(), 30)
        check(checked.evaluated == 1)
    }

    @Test fun noTransferAcrossPeopleChannelsTopicsAndQuestions() {
        val a = text(1)
        val b = text(2)
        fun group(x: Sticker, y: Sticker, axis: Check? = Check.WHEN) =
            CourtLearning.candidate(x, y, axis, null)?.group
        val base = checkNotNull(group(a, b))
        check(group(b, a) == base && group(a, b.copy(tag = "чужая")) != base)
        check(group(a, b.copy(source = SourceKind.AGENT_INFERRED.name)) != base)
        check(group(a, b, Check.WHO) != base && group(a, b, Check.LINK) == null)
        check(group(a, b.copy(source = SourceKind.OCR_EXTRACTED.name)) == null)
        check(group(a, b.copy(basedOnId = 1)) == null)
        check(group(a, b.copy(chat = "другая ветка")) == null)
        val peer = a.copy(place = Place.DIRECT.name, chat = "один", speaker = "первый")
        check(group(peer, peer.copy(id = 2)) != null)
        check(group(peer, peer.copy(id = 2, speaker = "второй")) == null)
        check(group(peer, peer.copy(id = 2, chat = "два")) == null)
        val multi = peer.copy(place = Place.GROUP.name)
        check(group(multi, multi.copy(id = 2)) == null)
        val batch = train()
        check(!batch.next(4, Check.WHO).forecasts.last().warned)
        check(batch.next(5).forecasts.last().warned)
    }

    @Test fun observerDoesNotTeachOnAnUnseenOrAnAlreadyMarkedPair() {
        val s = CourtShadow()
        val a = text(1)
        val b = text(2).copy(content = "Открыта дверь.")
        s.saved(a, b, '1', '1', dispute)
        s.saved(a.copy(id = 3), b.copy(id = 4), '1', '1', dispute, CONFIRMED.name)
        s.saved(a.copy(id = 5), b.copy(id = 6), '1', '4', "NO_DISPUTE")
        s.review(TestVerbs.lemmas, null, { true }, { 0L })
        check(s.observations.single().first == 1L)
        s.review(TestVerbs.lemmas, null, { false })
        check(s.observations.isEmpty())
        s.review(null, null, { true })
        check(s.observations.isEmpty())
    }

    private fun withFile(body: suspend (File) -> Unit) {
        val dir = Files.createTempDirectory("court").toFile()
        try { runBlocking { body(File(dir, "forecast")) } } finally { dir.deleteRecursively() }
    }

    @Test fun restartRetainsEarlyForecastAndViewsDoNotWrite() = withFile { file ->
        val rows = mutableListOf<JudgeVerdict>()
        for (i in 1L..4L) {
            val r = row(i)
            rows.add(r)
            CourtJournal(file).measure(print, listOf(candidate(r)), { true }, { rows }, { i * 10 + 1 })
            rows[rows.lastIndex] = r.mark()
        }
        val before = file.readBytes()
        val result = CourtJournal(file).measure(print, null, { true }, { rows }, { 50L })
        check("без опыта 0, с опытом 1" in result && "промахов 1 из 4" in result)
        check(before.contentEquals(file.readBytes()))
        for (secret in listOf(print, text(1).content, text(1).tag)) {
            check(secret !in String(before) && secret !in result)
        }
    }

    @Test fun interruptedOrCorruptMeasurementCannotOverwriteHistory() = withFile { file ->
        val j = CourtJournal(file)
        suspend fun run(guard: () -> Boolean) =
            j.measure(print, listOf(candidate(row(1))), guard, { listOf(row(1)) }, { 15L })
        check(run { false } == CourtJournal.PAUSED && !file.exists())
        var calls = 0
        check(run { ++calls < 3 } == CourtJournal.PAUSED && !file.exists())
        calls = 0
        check(run { ++calls < 4 } == CourtJournal.PAUSED && !file.exists())
        check(file.parentFile.listFiles()!!.isEmpty())
        check(runCatching { run { throw CancellationException() } }.exceptionOrNull() is CancellationException)
        run { true }
        val bad = file.readBytes().dropLast(1).toByteArray()
        file.writeBytes(bad)
        check(runCatching { run { true } }.isFailure)
        check(bad.contentEquals(file.readBytes()))
    }
}
