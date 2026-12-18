package com.uroboros.will.forge

import org.junit.Assert.*
import org.junit.Test

class ForgeRepairTest {
    private val error = ForgeRepair.ForgeError("/tmp/File.kt", 12, "Unresolved reference: x")

    @Test fun `две ошибки и только они`() {
        val log = """
            warning: classpath is missing
            e: /tmp/File.kt:12:5 Unresolved reference: x
            note: candidate
            e: /tmp/Other.kt:3:9 Type mismatch
            w: /tmp/File.kt:2:1 Unused variable
        """.trimIndent()
        assertEquals(listOf(error, ForgeRepair.ForgeError("/tmp/Other.kt", 3, "Type mismatch")), ForgeRepair.parseErrors(log))
    }

    @Test fun `пустой лог не содержит ошибок`() = assertTrue(ForgeRepair.parseErrors("").isEmpty())

    @Test fun `только шум не превращается в ошибки`() {
        assertTrue(ForgeRepair.parseErrors("warning: e: /tmp/x.kt:1:2 X\nnote: message\njava.lang.Error").isEmpty())
    }

    @Test fun `путь с пробелами и двоеточиями сохраняется`() {
        assertEquals(listOf(ForgeRepair.ForgeError("file:///some dir/X.kt", 1, "Expected: value")),
            ForgeRepair.parseErrors("e: file:///some dir/X.kt:1:2 Expected: value"))
    }

    @Test fun `неполная или нечисловая позиция не угадывается`() {
        assertTrue(ForgeRepair.parseErrors("e: /tmp/X.kt:abc:1 message\ne: /tmp/X.kt:1 message\ne: /tmp/X.kt:999999999999:1 message").isEmpty())
    }

    @Test fun `ремонт после предела запрещён`() {
        assertNull(ForgeRepair.repairPrompt(listOf(error), "draft", 3))
    }

    @Test fun `без ошибок ремонт не вызывается`() {
        assertNull(ForgeRepair.repairPrompt(emptyList(), "draft", 1))
    }

    @Test fun `промпт напоминает схему и точные позиции`() {
        val prompt = ForgeRepair.repairPrompt(listOf(error), "fun f() = x", 2)!!
        assertTrue(prompt.contains("только код"))
        assertTrue(prompt.contains("/tmp/File.kt:12: Unresolved reference: x"))
        assertTrue(prompt.contains("fun f() = x"))
    }

    @Test fun `срез черновика видим и не захватывает хвост`() {
        val prefix = "a".repeat(1500)
        val prompt = ForgeRepair.repairPrompt(listOf(error), prefix + "НЕВИДИМЫЙ_ХВОСТ", 1)!!
        assertTrue(prompt.contains(prefix))
        assertFalse(prompt.contains("НЕВИДИМЫЙ_ХВОСТ"))
        assertTrue(prompt.contains("обрезан до 1500 знаков"))
    }
}
