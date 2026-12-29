package com.uroboros.initiative

import com.uroboros.memory.dream.CuriosityFollowUp
import com.uroboros.memory.dream.Gaps
import com.uroboros.project.ProjectStudy
import org.junit.Assert.*
import org.junit.Test

class StudyLoopTest {
    private val now = 100L + LocalStudy.TERM
    private val turn = Gaps.Turn("Удвой. Примеры: 1 -> 2, 0 -> 0. Контроль: -1 -> -2",
        "fun twice(n: Int) = n * 2", -1)

    @Test fun noSilentRenewalOrBackgroundWithoutNewOwnerActivity() {
        assertTrue(StudyLoop.renew(100, now, 101, true, false))
        assertFalse(StudyLoop.renew(100, now - 1, 101, true, false))
        assertFalse(StudyLoop.renew(100, now, 101, false, false))
        assertFalse(StudyLoop.renew(100, now, 101, true, true))
        for (at in listOf(null, 99L, 100L, now + 1)) assertFalse(StudyLoop.renew(100, now, at, true, false))
    }

    @Test fun cannotCarryNamesOrRenewNetworkPermission() {
        val subject = LocalStudy.Topic("не передавать", emptySet(),
            listOf("Иван", "KOTLIN", "gradle", "rust", "example.org", "123", "android app"))
        assertEquals(listOf("kotlin", "gradle"), StudyLoop.priorities(subject, 0))
        assertTrue(StudyLoop.priorities(subject, 2).isEmpty())
        fun allow(at: Long = now, grant: Long = 2L, done: Long = 0L, repeat: Boolean = true, failed: Boolean = false) =
            StudyLoop.mayFocus(100L, at, 2L, grant, done, repeat, failed)
        assertTrue(allow())
        assertFalse(allow(grant = 0))
        assertFalse(allow(grant = 3))
        assertFalse(allow(done = 100))
        assertFalse(allow(repeat = false))
        assertFalse(allow(failed = true))
        assertFalse(allow(at = 99L))
        assertFalse(allow(at = 100L + 3 * LocalStudy.TERM))
    }

    @Test fun onlyAnImprovementForTheSameQuestionCanBeAnnounced() {
        var previous = StudyLoop.Progress()
        val notices = listOf(1, 0, 1, 2, 2, 1, 0, 2).map { hits ->
            previous = StudyLoop.progress(hits, previous.best)
            previous.notice != null
        }
        assertEquals(listOf(true, false, false, true, false, false, false, false), notices)
        assertEquals(2, previous.best)
    }

    @Test fun installedCodeOnPairedSyntheticInputs() {
        for (topic in CuriosityFollowUp.Check.entries) {
            val result = StudyProbe.pair(topic, ProjectStudy.TestChange("graph", "evidence "))
            assertEquals(result.report(), StudyProbe.Outcome.MATCH, result.outcome)
            assertFalse(result.notice().contains("evidence"))
        }
    }

    @Test fun examplesAndControlAreDifferentAndBothCount() {
        val result = requireNotNull(StudyProbe.expression(turn))
        assertEquals(StudyProbe.Outcome.MATCH, result.outcome)
        val wrong = requireNotNull(StudyProbe.expression(turn.copy(answer = "fun twice(n: Int) = n * n * 2")))
        assertEquals(StudyProbe.Outcome.MISMATCH, wrong.outcome)
        assertTrue(wrong.report().contains("2/2"))
        assertTrue(wrong.report().contains("0/1"))
        assertNotEquals(wrong.identity, result.identity)
        assertFalse(wrong.notice().contains("twice"))
        val wrongShown = turn.copy(answer = "fun twice(n: Int) = n * 3 + 1")
        val caught = requireNotNull(StudyProbe.expression(wrongShown))
        assertEquals(StudyProbe.Outcome.MISMATCH, caught.outcome)
        assertTrue(caught.report().contains("0/2"))
        assertTrue(caught.report().contains("1/1"))
        val conflict = turn.copy(question = turn.question.replace("1 -> 2", "1 -> 3"))
        assertEquals(StudyProbe.Outcome.UNKNOWN, StudyProbe.expression(conflict)?.outcome)
    }

    @Test fun automaticExamplesUseOnlyTheTaskAndChallengeACopyOfTheEndpoints() {
        val goal = "Напиши функцию, которая ограничивает число от 20 до 40 и прибавляет 1."
        val correct = Gaps.Turn(goal, "fun f(n: Int) = n.coerceIn(20, 40) + 1", -1)
        val result = requireNotNull(StudyProbe.expression(correct))
        assertEquals(result.report(), StudyProbe.Outcome.MATCH, result.outcome)
        assertTrue(result.report().contains("5/5"))
        assertTrue(result.report().contains("Сам составил"))
        val bad = correct.copy(answer = "fun f(n: Int) = (n / 100).coerceIn(0, 1) * 20 + 21")
        val caught = requireNotNull(StudyProbe.expression(bad))
        assertEquals(caught.report(), StudyProbe.Outcome.MISMATCH, caught.outcome)
        assertTrue(caught.report().contains("4/5"))
        val conflict = correct.copy(question = "$goal Пример: 0 -> 21. Контроль: 30 -> 21")
        assertEquals(StudyProbe.Outcome.UNKNOWN, StudyProbe.expression(conflict)?.outcome)
        assertNull(StudyProbe.expression(correct.copy(question = "$goal Пример: 0 -> 21")))
        assertNull(StudyProbe.expression(correct.copy(question = "Сделай что-нибудь красивое.")))
    }

    @Test fun quotesStringsAndUnknownOperations() {
        val code = "```kotlin\nfun trim(x: String) = x.trim()\n```"
        val task = "Очисти. Пример: « a» -> «a». Контроль: « b » -> «b»"
        assertEquals(StudyProbe.Outcome.MATCH, StudyProbe.expression(Gaps.Turn(task, code, -1))?.outcome)
        for (bad in listOf("fun twice(x: Int) = other(x)", "fun twice(n: Int) = 2 / n",
            turn.answer + "\nfun other() = 0", "fun twice(n: Int) = n * 2; println(0)")) {
            assertEquals(StudyProbe.Outcome.UNKNOWN, StudyProbe.expression(turn.copy(answer = bad))?.outcome)
        }
    }

    @Test fun refusalMissingOrConflictingEvidenceAndAmbiguousTextStaySilent() {
        for (task in listOf(turn.question.substringBefore("Контроль"), "Не проверяй. " + turn.question,
            turn.question.replace("-1 -> -2", "0 -> -2"), "Примеры: 0 -> 1", "x".repeat(4097)))
            assertNull(StudyProbe.expression(turn.copy(question = task)))
        for (answer in listOf("Ответ — " + turn.answer, "x".repeat(2049), "```sh\n" + turn.answer + "\n```"))
            assertNull(StudyProbe.expression(turn.copy(answer = answer)))
    }
}
