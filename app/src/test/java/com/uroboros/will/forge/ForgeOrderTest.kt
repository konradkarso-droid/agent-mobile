package com.uroboros.will.forge

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class ForgeOrderTest {
    private val id = "forge-order-source"
    private val sha = "a".repeat(40)
    private fun edition(n: Int) = (1..n).joinToString("\n") { "## $it. Вопрос" }
    private fun order(md: String) = """
        checklist: ${ForgeIntake.checklistRef(md)}
        ~~~forge-intake
        THESIS: автор | задача | issue:1
        ACCEPTANCE: владелец | принято | issue:2
        boundary: без записи
        silence: нет файла
        fork: no
        1. неприменимо: чтение
        2. проверено
        ~~~
        - [x] id:sample
    """.trimIndent()

    private fun read(md: String, text: String, revision: String = sha) = ForgeOrder.read(id) {
        when (it) {
            "revision" -> revision
            "CHECKLIST.md" -> md
            "$id.md" -> text
            else -> error(it)
        }
    }

    @Test fun oldSelfConsistentPairDoesNotReplaceTrustedEdition() {
        val old = order(edition(2))
        val current = read(edition(3), old)
        assertTrue(current.missing.any { "не отвечен пункт 3" in it && "старую" in it })
        assertTrue(current.missing.any { "хэш" in it })
        assertEquals(edition(3),current.record.checklistMd)
        val sameCount = read(edition(2)+"\n",old)
        assertTrue(sameCount.missing.any { "хэш" in it })
    }
    @Test fun distinctAuthorshipAndMissingAnswers() {
        val md = edition(2)
        val valid = order(md)
        assertTrue(read(md,valid).missing.isEmpty())
        assertTrue(read(md,valid).summary().contains("кэш"))
        assertTrue(read(md,valid.replace("владелец","автор")).missing.any { "другой стороны" in it })
        assertTrue(read(md,valid.replace(": чтение","")).missing.any { "без причины" in it })
        assertTrue(read(md,valid,"").missing.isNotEmpty())
        assertTrue(read(md,valid.replace("fork: no","fork: yes")).missing.any { "допущение" in it })
        assertTrue(read(md,valid.replace("2. проверено","3. проверено")).missing.size>=2)
    }
    @Test fun malformedOrderDoesNotPass() {
        val md = edition(2)
        val valid = order(md)
        for (text in listOf(valid.substringAfter('\n'),valid.lines().first()+"\n"+valid,
            valid.replace("2. проверено","1. повтор"), valid.replace("fork: no","fork: maybe"),
            valid.replace("THESIS:", "UNKNOWN:"), valid.replace("~~~forge-intake", "")))
            assertTrue(runCatching { read(md,text) }.isFailure)
        assertTrue(runCatching { read("## 2. Бито",valid) }.isFailure)
        var accessed = false
        assertTrue(runCatching { ForgeOrder.read("../bad") { accessed=true; "" } }.isFailure)
        assertFalse(accessed)
    }
    @Test fun ownerQuestionNotEditOrArbitraryPath() {
        assertEquals(id, ForgeOrder.requested("Проверь постановку заказа $id"))
        assertEquals(id, ForgeOrder.requested("Покажи чек-лист docs/orders/$id.md"))
        assertNull(ForgeOrder.requested("Создай и проверь постановку заказа $id"))
        assertNull(ForgeOrder.requested("Проверь постановку заказа ../../x"))
        assertNull(ForgeOrder.requested("Проверь постановку заказа $id и заказа other"))
    }
    @Test fun currentOrderAndCurrentChecklist() {
        val root = listOf(File("."),File("..")).first { File(it,"CHECKLIST.md").isFile }
        val s = read(File(root,"CHECKLIST.md").readText(),File(root,"docs/orders/$id.md").readText())
        assertTrue(s.missing.toString(),s.missing.isEmpty())
        assertEquals(s.points.toSet(),s.record.progon.keys)
        assertTrue(s.summary().contains("не запускались"))
    }
}
