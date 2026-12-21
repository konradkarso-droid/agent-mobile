package com.uroboros.will.forge

import com.uroboros.will.tasks.ChatTaskPlan
import com.uroboros.will.tasks.ForgeDialogue
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.zip.ZipInputStream

class ExpenseProjectTest {
    private val assets = listOf(File("src/main/assets"), File("app/src/main/assets")).first { it.isDirectory }
    private val request = "Сделай мне приложение для учёта расходов на Android без интернета"
    private fun read(path: String) = File(assets, path).readText()
    private fun reply(line: String) = ChatTaskPlan.receiveForge(ForgeDialogue(), line,
        ChatTaskPlan.forgeBuildRequest(line))

    private fun unzip(project: ExpenseProject): Map<String, String> {
        val entries = mutableMapOf<String, String>()
        ZipInputStream(project.zip(::read).inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                assertTrue(entry.name.startsWith("Expenses/") && ".." !in entry.name)
                assertNull(entries.put(entry.name.removePrefix("Expenses/"), zip.readBytes().decodeToString()))
            }
        }
        return entries
    }

    @Test fun ordinaryChatProvidesSelfContainedSourcesOnly() {
        val answer = requireNotNull(reply("$request с диаграммой"))
        assertNull(answer.selected)
        assertNull(answer.task)
        assertTrue(answer.message.contains("ZIP"))
        val project = requireNotNull(answer.project)
        val files = unzip(project)
        assertEquals(project.files(::read), files)
        assertTrue(files.keys.containsAll(listOf("settings.gradle.kts", "build.gradle.kts",
            "app/build.gradle.kts", "checks/Check.kt", "README.md")))
        val manifest = files.getValue("app/src/main/AndroidManifest.xml")
        assertFalse("uses-permission" in manifest)
        assertTrue("allowBackup=\"false\"" in manifest)
        assertTrue(files.getValue("app/build.gradle.kts").contains("org.forge.expenses"))
        assertFalse(files.values.any { "com.uroboros" in it || request in it })
        assertFalse(files.keys.any { it.endsWith(".apk") || it.contains("keystore") })
    }

    @Test fun onlyRequestedChartIsLinkedAndTested() {
        for (chart in listOf(true, false)) {
            val suffix = if (chart) " с диаграммами" else " без диаграмм"
            val files = unzip(requireNotNull(reply(request + suffix)?.project))
            assertEquals(chart, files.keys.any { it.endsWith("/Chart.kt") })
            assertEquals(chart, "bars(items)" in files.values.single { "class MainActivity" in it })
            assertEquals(chart, "bars(" in files.getValue("checks/Check.kt"))
            assertTrue(files.values.none { "// CHART" in it || "// CHECK_CHART" in it })
        }
    }

    @Test fun doesNotOverrideLanguagePlatformOrPlanOnly() {
        for (line in listOf("Мне нужно приложение для расходов на Python и Kotlin",
            "Хочу приложение для учёта расходов на компьютере", "Создай приложение для заметок",
            "Спроектируй приложение для расходов", "$request без сохранения", "$request на Rust",
            "Не делай приложение для расходов", "Как сделать приложение для расходов?", "«$request»"))
            assertNull(line, reply(line)?.project)
    }

    @Test fun noPrivateTextOrStaleFileFromPreviousRepair() {
        val chat = ForgeDialogue()
        chat.askGoal("content://private")
        val personal = "$request для Иванова 989899"
        val answer = requireNotNull(ChatTaskPlan.receiveForge(chat, personal, ChatTaskPlan.forgeBuildRequest(personal)))
        assertNull(answer.selected)
        assertArrayEquals(requireNotNull(reply(request)?.project).zip(::read), requireNotNull(answer.project).zip(::read))
    }

    @Test fun incompleteOrAmbiguousTemplateCannotBePublished() {
        val project = requireNotNull(reply(request)?.project)
        assertThrows(IllegalStateException::class.java) {
            project.zip { if (it.endsWith("Amount.kt")) "" else read(it) }
        }
        assertThrows(IllegalStateException::class.java) {
            project.zip { if (it.endsWith("MainActivity.kt")) read(it).repeat(2) else read(it) }
        }
    }
}
