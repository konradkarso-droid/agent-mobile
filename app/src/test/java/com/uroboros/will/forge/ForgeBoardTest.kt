package com.uroboros.will.forge

import com.uroboros.will.CompileResult
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipInputStream

class ForgeBoardTest {
    @get:Rule val folder = TemporaryFolder()
    private val root = listOf(File("."), File("..")).first { File(it, "CHECKLIST.md").isFile }
    private fun board() = ForgeBoard.load(folder.root)

    private suspend fun repair(result: CompileResult = CompileResult.Success("")) {
        val id = ForgeAdmission.REPAIR_ORDER
        val code = "fun fold(text: String): String = text.lowercase().replace('Ё','е').replace('Ë','е')"
        val goal = "Замени ё и ë на е после понижения регистра. Примеры: «» → «», «Ёж» → «еж», «Ë» → «е»" +
            "\nКонтроль: «ТАЙНА Ёë» → «тайна ее»"
        val input = ForgeAdmission.read(id, code, goal) {
            when (it) {
                "revision" -> "a".repeat(40)
                "audit.map" -> """"util/TextFold.kt":"L1","""
                "CHECKLIST.md" -> File(root, it).readText()
                "$id.md" -> File(root, "docs/orders/$it").readText()
                else -> error(it)
            }
        }
        ForgeWiring({ result }, { _, _ -> error("Модель не нужна") })
            .runArchived(folder.root, input, { true }) {}
    }

    @Test fun offerOnceAndOnlyAnObservationAdvancesTheBoard() = runBlocking {
        repair()
        val first = board().cards.single()
        assertEquals("build", first.step.id)
        assertTrue(ForgeBoard.claim(first))
        val entry = first.archive()
        entry.describe()
        entry.exportZip()
        assertFalse(ForgeBoard.claim(board().cards.single()))
        assertTrue(runCatching { ForgeBoard.record(first, true, "  ") }.isFailure)
        assertEquals(first, board().cards.single())
        ForgeBoard.record(first, true, "Сборка с правкой прошла")
        assertTrue(runCatching { ForgeBoard.record(first, false, "Повтор") }.isFailure)
        val next = board().cards.single()
        assertEquals("behavior", next.step.id)
        assertTrue(ForgeBoard.claim(next))
        ForgeBoard.record(next, true, "Личная отметка о проверке границ")
        ForgeBoard.publish(entry)
        assertTrue(board().cards.isEmpty())
        assertTrue(entry.describe().contains("Личная отметка"))
        ZipInputStream(entry.exportZip().inputStream()).use {
            while (true) {
                val name = it.nextEntry?.name ?: break
                val data = it.readBytes().decodeToString()
                assertFalse(name.startsWith("owner-"))
                assertFalse("Личная отметка" in data)
                if (name == "report.json") assertTrue(JSONObject(data).isNull("behavior"))
            }
        }
    }

    @Test fun failedBuildBlocksDependentCheckAndLeavesOtherRunAlone() = runBlocking {
        repair()
        val first = board().cards.single()
        repair()
        assertEquals(2, board().cards.size)
        ForgeBoard.record(first, false, "Проект не собрался")
        assertTrue(first.archive().describe().contains("ошибка · Проект не собрался"))
        val other = board().cards.single()
        assertNotEquals(first.dir, other.dir)
        assertEquals("build", other.step.id)
        assertTrue(ForgeBoard.claim(other))
    }

    @Test fun noOfferWhenTheCompilerWasUnavailable() = runBlocking {
        repair(CompileResult.Unavailable("нет компилятора"))
        assertTrue(board().cards.isEmpty())
        assertEquals(0, board().damaged)
    }

    @Test fun changedArchiveCannotAcceptAStaleResult() = runBlocking {
        repair()
        val card = board().cards.single()
        for (name in listOf("run.json", "report.json", "order.md", "final.kt")) {
            val file = File(card.dir, name)
            val text = file.readText()
            file.appendText(" ")
            assertEquals(1, board().damaged)
            assertTrue(board().cards.isEmpty())
            assertTrue(runCatching { ForgeBoard.record(card, true, "Старый итог") }.isFailure)
            file.writeText(text)
        }
        assertEquals(card, board().cards.single())
    }
}
