package com.uroboros.search

import com.uroboros.llm.GenerationEnd
import com.uroboros.memory.judge.JudgeGenerationException
import com.uroboros.safety.SafetyZone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CodeReadingTest {
    @Test fun screenKeepsTheActualReasonAndDistinguishesAFileFromARepository() {
        for (stop in CodeReading.Stop.entries) {
            val reply = stop.screenLead(4, 1154)
            assertTrue(reply.startsWith("Просмотрел 4 из 1154 файлов."))
            assertTrue(reply.length <= 160 && stop.reason in reply)
            assertTrue(stop.screenLead(1, null).startsWith("Открыл файл."))
        }
        assertEquals("Нашёл вызов.", CodeReading.Answer("Нашёл вызов.").screenLead(4, 1154))
    }

    @Test fun explicitRequestUsesOneCallThroughFatigue() = runBlocking {
        for (zone in listOf(SafetyZone.COMFORT, SafetyZone.WARNING, SafetyZone.FATIGUE)) {
            var calls = 0
            val result = readCodeOnce(zone, { true }, { true }, { calls++; "Готово" }, { it })
            assertEquals(CodeReading.Answer("Готово"), result)
            assertEquals(1, calls)
        }
    }

    @Test fun criticalStopPermissionsAndMissingWeightsNeverStart() = runBlocking {
        suspend fun attempt(zone: SafetyZone, allowed: Boolean = true, loaded: Boolean = true) =
            readCodeOnce(zone, { allowed }, { loaded }, { error("запуск запрещён") }, { it })
        assertEquals(CodeReading.Stop.CRITICAL, attempt(SafetyZone.CRITICAL))
        assertEquals(CodeReading.Stop.BLOCKED, attempt(SafetyZone.FATIGUE, allowed = false))
        assertEquals(CodeReading.Stop.UNLOADED, attempt(SafetyZone.WARNING, loaded = false))
        var allowed = true
        val stopped = readCodeOnce(SafetyZone.COMFORT, { allowed }, { true }, {
            allowed = false
            "текст"
        }, { error("после отзыва проверка не нужна") })
        assertEquals(CodeReading.Stop.BLOCKED, stopped)
    }

    @Test fun failuresStayWithTheirRequestAndNeverRevealEngineMessages() = runBlocking {
        suspend fun attempt(generate: suspend () -> String) =
            readCodeOnce(SafetyZone.WARNING, { true }, { true }, generate, { it.takeUnless { it == "порча" } })
        for ((end, expected) in listOf(
            GenerationEnd.WATCHDOG_TIMEOUT to CodeReading.Stop.LIMIT,
            GenerationEnd.WATCHDOG_CRITICAL to CodeReading.Stop.CRITICAL,
            GenerationEnd.ENGINE_ERROR to CodeReading.Stop.ENGINE,
            GenerationEnd.UNEXPLAINED to CodeReading.Stop.UNKNOWN,
        )) {
            var calls = 0
            assertEquals(expected, attempt { calls++; throw JudgeGenerationException("секрет", end) })
            assertEquals(1, calls)
            assertFalse(expected.reason.contains("секрет"))
        }
        assertEquals(CodeReading.Stop.EMPTY, attempt { " " })
        assertEquals(CodeReading.Stop.REJECTED, attempt { "порча" })
        assertEquals(CodeReading.Stop.CLEANED, attempt { "https://example.org" })
        assertTrue(runCatching { attempt { throw CancellationException() } }.exceptionOrNull() is CancellationException)
    }

    @Test fun repositoryUsesItsOwnReaderWithoutInvokingArticleSearch() = runBlocking {
        val reader = PageReader { _, _ -> error("повторный вызов") }
        val excerpt = RepositoryExcerpt("Main.kt", CodeSnippet(75, listOf("class Main")), "https://example.org")
        val response = reader.answerCode("Что в файле?", listOf(excerpt)) { _, body ->
            assertTrue("Main.kt" in body && "class Main" in body)
            CodeReading.Stop.DICTIONARY
        }
        assertEquals(CodeReading.Stop.DICTIONARY, response)
    }
}
