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
        assertNull(StudyLoop.finding(1, 1))
        assertNull(StudyLoop.finding(0, 1))
        assertNotNull(StudyLoop.finding(2, 1))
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
        val wrongShown = turn.copy(question = turn.question.replace("1 -> 2", "1 -> 3"))
        assertEquals(StudyProbe.Outcome.MISMATCH, StudyProbe.expression(wrongShown)?.outcome)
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
