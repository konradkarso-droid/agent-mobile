package com.uroboros.initiative

import com.uroboros.memory.Sticker
import com.uroboros.memory.dream.Dream
import org.junit.Assert.*
import org.junit.Test

class DreamStudyTest {
    private val dream = Dream(100, "1,2,3", "BRIDGE")
    private val chain = listOf(
        Sticker(1, "Столяр подготовил рубанок."),
        Sticker(2, "Рубанок лежит возле корзины."),
        Sticker(3, "Корзины сплетены вручную."),
    )
    private val witness = Sticker(4, "Мастер положил рубанок внутрь корзины.")
    private fun study(records: List<Sticker>) = DreamStudy.study(listOf(dream), records, null)

    @Test fun reserveSpaceForOldLinksAndOutsideEvidence() {
        val dreams = List(100) { i -> Dream(200L - i, "${3*i+1},${3*i+2},${3*i+3}", "BRIDGE") }
        val ids = DreamStudy.anchors(dreams)
        assertTrue(listOf(1L, 2L, 3L).all { it in ids })
        assertTrue(ids.size <= DreamStudy.LIMIT / 3)
        assertTrue(DreamStudy.anchors(listOf(dream.copy(askedAt = 3))).isEmpty())
    }

    @Test fun oldConsentCannotStartNewResearch() {
        assertNull(LocalStudy.next(1, 5, true, true))
        assertEquals(LocalStudy.Step.DREAM, LocalStudy.next(1, 5, true, true, true))
        assertNull(LocalStudy.next(1, LocalStudy.TERM + 1, true, true, true))
    }

    @Test fun neitherChainNorCopyIsEvidence() {
        val copy = Sticker(4, "РУБАНОК лежит возле корзины!")
        val trial = study(chain + copy)!!
        assertNull(trial.witness)
        assertTrue("не нашлось" in DreamStudy.report(trial, chain.associateBy { it.id })!!)
        assertNull(DreamStudy.study(listOf(dream), chain + witness, trial.key))
        assertNull(study(chain + witness.copy(content = "У мастера был рубанок."))!!.witness)
    }

    @Test fun witnessNeedsBothThemesAndOnlyIdsAreSaved() {
        val rows = chain + witness
        val trial = study(rows)!!
        assertEquals(4L, trial.witness)
        assertEquals("100,1,2,3,4", trial.encode())
        assertEquals(trial, DreamStudy.decode(trial.encode()))
        assertNull(DreamStudy.decode("100,1,2,3,2"))
        val pool = rows.associateBy { it.id }
        assertTrue(witness.content in DreamStudy.report(trial, pool)!!)
        for (row in rows) {
            assertNull(DreamStudy.report(trial, pool - row.id))
            assertNull(DreamStudy.report(trial, pool + (row.id to row.copy(reviewPending = true))))
        }
    }

    @Test fun hiddenAndTelegramRecordsCannotProvideEvidence() {
        for (bad in listOf(witness.copy(chat = "private"), witness.copy(rejectedAt = 1),
            witness.copy(reviewPending = true), witness.copy(speaker = "other"), witness.copy(source = "AGENT_INFERRED"))) {
            assertNull(study(chain + bad)!!.witness)
            assertNull(study(listOf(bad.copy(id = 1)) + chain.drop(1)))
        }
        assertNull(DreamStudy.study(listOf(dream.copy(askedAt = 4)), chain, null))
        assertNull(DreamStudy.study(listOf(dream.copy(recordIds = "1,X,2,3")), chain, null))
    }

    @Test fun particlesAloneCannotBridgeTwoEntries() {
        val weak = listOf(Sticker(1, "Летали даже зимой."), Sticker(2, "Даже корзины готовы."), chain[2])
        assertNull(study(weak))
        val old = DreamStudy.Trial(100, listOf(1, 2, 3), null)
        val report = DreamStudy.report(old, weak.associateBy { it.id })!!
        assertTrue("нет двух" in report)
        assertFalse("Летали" in report)
    }

    @Test fun showsConnectingWordsWithoutCopyingTheWholeChain() {
        val trial = study(chain)!!
        val text = DreamStudy.report(trial, chain.associateBy { it.id })!!
        assertTrue("«рубанок»" in text)
        assertTrue("«корзины»" in text)
        assertFalse("Столяр" in text)
    }
}
