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

    @Test fun shortRequestNeedsPurposeBeforePreparingEitherApk() {
        val chat = ForgeDialogue()
        fun say(phrase: String) = ChatTaskPlan.receiveForge(chat, phrase, ChatTaskPlan.forgeBuildRequest(phrase))
        val start = "Сделай мне программу"
        for (detail in listOf("Для учёта расходов на Android без интернета",
            "Учитывать расходы на телефоне с диаграммой", "Учёт трат без диаграммы")) {
            chat.askGoal("content://old")
            val prompt = requireNotNull(say(start))
            assertTrue(prompt.message.contains("Что должна делать"))
            assertNull(prompt.project)
            assertNull(prompt.selected)
            assertNull(prompt.task)
            assertTrue(chat.active)
            val reply = requireNotNull(say(detail))
            assertFalse(chat.active)
            assertNull(reply.task)
            assertNull(reply.selected)
            val project = requireNotNull(reply.project)
            val chart = "с диаграммой" in detail
            assertEquals(chart, project.chart)
            val req = ExpenseApk.request(project, null, ::read)
            assertEquals(if (chart) "diagram" else "simple", req.arguments.last())
            assertFalse(req.arguments.any { detail in it || start in it })
        }
        assertNotNull(say("Создай программу для учёта расходов")!!.project)
        for (line in listOf("отмена", "Как дела?", "Для заметок", "Для учёта расходов на компьютере",
            "Для учёта расходов на Python", "Для учёта расходов https://example.org")) {
            say(start)
            assertNull(line, say(line)?.project)
            chat.clear()
        }
        for (line in listOf("Сделай программу тренировок", "Сделай мне программу?", "Не делай мне программу",
            "«Сделай мне программу»", "Сделай программу передач")) assertFalse(line, ChatTaskPlan.forgeBuildRequest(line))
    }

    @Test fun platformFirstStillAsksForPurposeAndPreservesItAcrossTurns() {
        val expected = requireNotNull(reply("$request с диаграммой")?.project).files(::read)
        val direct = requireNotNull(reply("Сделай мне программу на телефоне для учёта расходов с диаграммой без интернета"))
        assertEquals(expected, requireNotNull(direct.project).files(::read))
        for (platform in listOf("На телефоне", "Android", "Для телефона", "На Андроиде")) {
            val chat = ForgeDialogue()
            fun say(text: String) = ChatTaskPlan.receiveForge(chat, text, ChatTaskPlan.forgeBuildRequest(text))
            chat.askGoal("content://previous")
            requireNotNull(say("Сделай мне программу"))
            val prompt = requireNotNull(say("$platform без интернета."))
            assertTrue(platform, "Что должна делать" in prompt.message && "Android" in prompt.message)
            assertFalse("где" in prompt.message)
            assertNull(prompt.task)
            assertNull(prompt.selected)
            assertNull(prompt.project)
            val answer = requireNotNull(say("Учёт расходов с диаграммой"))
            assertTrue("Отключить сеть" in answer.message)
            assertEquals(expected, requireNotNull(answer.project).files(::read))
            assertNull(answer.selected)
            assertNull(answer.task)
            assertFalse(chat.active)
        }
    }

    @Test fun platformIsNotPurposeOrPermissionToBuildAnAndroidProject() {
        val chat = ForgeDialogue()
        fun say(text: String) = ChatTaskPlan.receiveForge(chat, text, ChatTaskPlan.forgeBuildRequest(text))
        val desktop = requireNotNull(say("Сделай мне программу на компьютере"))
        assertTrue("Что должна делать" in desktop.message && "компьютер" in desktop.message)
        val answer = requireNotNull(say("Учитывать расходы"))
        assertNull(answer.project)
        assertTrue("компьютер" in answer.message)
        assertFalse(chat.active)
        for (line in listOf("Отмена", "Как дела?", "Поговорим о книгах", "На телефоне", "На ПК",
            "На телефоне нет связи", "Программа тренировок", "Для расходов https://example.org")) {
            requireNotNull(say("Сделай мне программу"))
            requireNotNull(say("На телефоне"))
            assertNull(line, say(line)?.project)
            assertFalse(line, chat.active)
            assertNull(say("Учёт расходов"))
        }
        assertNull(say("На телефоне"))
        assertFalse(ChatTaskPlan.forgeBuildRequest("Сделай программу тренировок на телефоне"))
    }

    @Test fun conversationalTrialReachesTheSameOfflineProjectBeforeGeneralPlanning() {
        val order = "Сделай мне приложение для учёта расходов на Android с диаграммой и возможностью работать без интернета."
        val direct = requireNotNull(reply(order))
        val expected = requireNotNull(direct.project).files(::read)
        for (intro in listOf("Ну что, испытаем Кузницу.", "Привет! Давай попробуем нашу Кузницу?",
            "Проверим Кузницу:", "Добрый день!", "Так, протестируем Кузницу!")) {
            val text = "$intro $order"
            assertFalse(com.uroboros.documents.ChatDocuments.requestsAppFile(text))
            assertTrue(text, ChatTaskPlan.forgeBuildRequest(text))
            val answer = requireNotNull(reply(text))
            assertNull(answer.task)
            assertNull(answer.selected)
            assertEquals(direct.message, answer.message)
            assertTrue(answer.message.contains("Отключить сеть"))
            assertTrue(answer.message.contains("Termux"))
            val project = requireNotNull(answer.project)
            assertTrue(project.chart)
            assertEquals(expected, project.files(::read))
        }
    }

    @Test fun neverSkipAnArbitrarySentenceOrTurnDiscussionIntoAnOrder() {
        for (intro in listOf("Не надо.", "Если согласишься.", "Друг попросил.", "Например.",
            "Пока ничего не собирай.", "Привет! Не проверяй Кузницу.")) {
            assertFalse(intro, ChatTaskPlan.forgeBuildRequest("$intro $request"))
        }
        for (line in listOf("«$request»", "Не делай приложение для расходов", "$request?",
            "Объясни, как сделать приложение", "$request https://example.org", "Пример. $request",
            "Если сможешь, сделай приложение", "$request " + "х".repeat(1600))) {
            assertFalse(line, ChatTaskPlan.forgeBuildRequest("Ну что, испытаем Кузницу. $line"))
        }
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
