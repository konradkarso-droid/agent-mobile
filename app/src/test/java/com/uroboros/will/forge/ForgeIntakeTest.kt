package com.uroboros.will.forge

import com.uroboros.will.forge.ForgeIntake.Entry
import com.uroboros.will.forge.ForgeIntake.EntryKind
import com.uroboros.will.forge.ForgeIntake.Origin
import com.uroboros.will.forge.ForgeIntake.Record
import com.uroboros.will.forge.ForgeIntake.Stage
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class ForgeIntakeTest {
    private fun edition(n: Int) = (1..n).joinToString("\n\n") { "## $it. Вопрос $it\n\n**Вопрос:** Ответ?" }
    private fun record(n: Int = 9): Record {
        val md = edition(n)
        return Record(
            orderId = "forge-order", orderSha = "a".repeat(40),
            discussion = listOf(Entry("владелец", EntryKind.THESIS, "тезис", "order:1"),
                Entry("агент", EntryKind.ACCEPTANCE, "принято", "order:2")),
            designMd = "- [x] id:b depends:a\n- [x] id:a",
            checklistMd = md, checklistRef = ForgeIntake.checklistRef(md),
            progon = (1..n).associateWith { "Ответ $it" },
            planChanged = true, boundaries = listOf("ресурс"),
            silenceChecks = listOf("тест на отказ"), draftOrigin = Origin.MODEL
        )
    }
    private val plan = listOf("a", "b")
    private fun reasons(r: Record?, stage: Stage = Stage.DRAFT) = ForgeIntake.missing(r, stage, plan = plan)

    @Test fun pointsFollowTheDocumentNotAConstant() {
        for (n in listOf(8, 9, 10)) {
            assertEquals((1..n).toList(), ForgeIntake.requiredPoints(edition(n)))
            assertTrue(reasons(record(n)).isEmpty())
        }
        val file = listOf(File("CHECKLIST.md"), File("../CHECKLIST.md")).first { it.isFile }
        val points = ForgeIntake.requiredPoints(file.readText())
        assertEquals((1..points.last()).toList(), points)
    }

    @Test fun malformedNumberingRefusesInsteadOfMakingFewerPointsRequired() {
        val malformed = listOf(
            "", "## 2. Пропущен первый", edition(8) + "\n## 10. Пропущен девятый",
            edition(8) + "\n## 8. Дубликат", edition(8) + "\n### 9. Уровень",
            edition(8) + "\n##9. Нет пробела", edition(8) + "\n## IX. Другой формат",
            edition(8) + "\n9. Нет заголовка", edition(8) + "\n## 9.", edition(8) + "\n## 09. Другой формат",
            edition(8) + "\n## Как пользоваться\n## 9. Поздний пункт",
        )
        for (md in malformed) {
            val r = record().copy(checklistMd = md, checklistRef = ForgeIntake.checklistRef(md))
            assertTrue(md, reasons(r).any { it.contains("аномалия редакции") || it.contains("не передана редакция") })
            assertEquals(Stage.PROGON, ForgeIntake.next(r, plan = plan))
        }
    }

    @Test fun oldEditionIsNotAttestedEvenIfNumberOfPointsIsUnchanged() {
        val old = record(8).copy(checklistMd = edition(9))
        val missing = reasons(old)
        assertTrue(missing.any { it.contains("хэш не совпадает") })
        assertTrue(missing.any { it.contains("старую редакцию: не отвечен пункт 9") })
        assertTrue(reasons(record().copy(checklistMd = edition(9).replace("Вопрос 9", "Новый вопрос 9")))
            .any { it.contains("хэш не совпадает") })
        assertTrue(reasons(record().copy(progon = record().progon - 9)).any { it.contains("не отвечен пункт 9") })
    }

    @Test fun unansweredAndNotApplicableWithoutReasonAreRefused() {
        val r = record()
        for (answer in listOf("", " ", "неприменимо", "Неприменимо: ", "неприменимо потому что")) {
            assertFalse(answer, reasons(r.copy(progon = r.progon + (9 to answer))).isEmpty())
        }
        assertTrue(reasons(r.copy(progon = r.progon + (9 to "Неприменимо: не расходует ресурс"))).isEmpty())
    }

    @Test fun absentRecordIsLoudAcrossStages() {
        val missing = ForgeIntake.missing(null, Stage.DRAFT)
        for (prefix in listOf("обсуждение", "заказ", "прогон", "границы", "план", "черновик"))
            assertTrue(prefix, missing.any { it.startsWith(prefix) })
        assertEquals(Stage.DISCUSSION, ForgeIntake.next(null))
    }

    @Test fun discussionRequiresEvidenceAndOtherAuthorOrExplicitSoloMode() {
        val r = record()
        val thesis = r.discussion.first()
        assertEquals(Stage.DISCUSSION, ForgeIntake.next(r.copy(discussion = listOf(thesis)), plan = plan))
        assertEquals(Stage.DISCUSSION, ForgeIntake.next(r.copy(discussion = r.discussion.map { it.copy(evidenceRef = null) }), plan = plan))
        assertEquals(Stage.DISCUSSION, ForgeIntake.next(r.copy(discussion = r.discussion.map { it.copy(author = "владелец") }), plan = plan))
        assertTrue(reasons(r.copy(discussion = listOf(thesis), singleAgentReason = "один исполнитель")).isEmpty())
    }

    @Test fun orderRequiresSourceOrExplicitCacheAndGraph() {
        val r = record()
        assertEquals(Stage.ORDER, ForgeIntake.next(r.copy(orderSha = null), plan = plan))
        assertEquals(Stage.ORDER, ForgeIntake.next(r.copy(orderId = "../../etc"), plan = plan))
        assertEquals(Stage.ORDER, ForgeIntake.next(r.copy(designMd = "просто текст"), plan = plan))
        val cache = r.copy(orderSha = null, deviceCache = true)
        assertTrue(reasons(cache).isEmpty())
        assertTrue(ForgeIntake.warnings(cache).any { it.contains("кэш") })
    }

    @Test fun boundariesForkGatesAndOriginStaySeparate() {
        val r = record()
        assertEquals(Stage.BOUNDARIES, ForgeIntake.next(r.copy(silenceChecks = listOf(" ")), plan = plan))
        assertEquals(Stage.BOUNDARIES, ForgeIntake.next(r.copy(boundaries = emptyList()), plan = plan))
        assertEquals(Stage.BOUNDARIES, ForgeIntake.next(r.copy(isFork = true), plan = plan))
        assertTrue(reasons(r.copy(isFork = true, forkAssumption = "есть источник")).isEmpty())
        assertEquals(Stage.GATES, ForgeIntake.next(r, listOf("слой не объявлен"), plan))
        assertEquals(Stage.GATES, ForgeIntake.next(r, plan = null))
        assertEquals(Stage.GATES, ForgeIntake.next(r, plan = listOf("b", "a")))
        assertEquals(Stage.DRAFT, ForgeIntake.next(r.copy(draftOrigin = Origin.UNKNOWN), plan = plan))
        assertTrue(reasons(r.copy(draftOrigin = Origin.UNKNOWN), Stage.PLAN).isEmpty())
        assertNull(ForgeIntake.next(r, plan = plan))
    }

    @Test fun unchangedOrUnrecordedPlanIsWarningNotRefusal() {
        for (changed in listOf(null, false)) {
            val r = record().copy(planChanged = changed)
            assertTrue(reasons(r).isEmpty())
            assertTrue(ForgeIntake.warnings(r).any { it.contains("перечитать") })
        }
        assertTrue(ForgeIntake.warnings(record()).isEmpty())
    }
}
