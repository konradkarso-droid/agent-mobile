package com.uroboros.memory.dream

import com.uroboros.memory.judge.SelfJudgeDecision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.runBlocking

/**
 * Шаги ночи без кнопки (NightSteps). Главное — отказы: каждое условие по
 * отдельности обязано удержать модель, и зарядка среди них НЕ значится.
 */
class NightStepsTest {

    private val ready = NightSteps.Inputs(
        running = false,
        emergencyStop = false,
        powerKnown = true,
        watchdogRefusal = null,
        engineBusy = false,
        quietMs = SelfJudgeDecision.QUIET_MS,
        restLeftMs = 0,
        modelChosen = true,
    )

    private fun night(
        self: String? = null,
        mirror: String? = null,
        conclusions: String? = null,
        topics: String? = null,
    ) =
        DreamNight(
            nightAt = 1_000L,
            dreams = 3,
            dreamers = 3,
            dreamersCold = 0,
            dreamersArchive = 0,
            coldDreams = 0,
            archiveDreams = 0,
            skippedHidden = 0,
            skippedQuestions = 0,
            skippedAgentReports = 0,
            ceilingHit = false,
            selfLineOutcome = self,
            mirrorOutcome = mirror,
            conclusionsOutcome = conclusions,
            dreamTopics = topics,
        )

    @Test
    fun `условия выполнены — можно, и зарядка не нужна`() {
        assertNull(NightSteps.refusal(ready))
    }

    @Test
    fun `каждое условие по отдельности держит`() {
        assertEquals("идёт разбор или ночь", NightSteps.refusal(ready.copy(running = true)))
        assertEquals("взведён аварийный стоп", NightSteps.refusal(ready.copy(emergencyStop = true)))
        assertEquals("сторож ещё не прислал показаний батареи", NightSteps.refusal(ready.copy(powerKnown = false)))
        assertEquals(
            "заряд 20% без зарядки, нужно от 30%",
            NightSteps.refusal(ready.copy(watchdogRefusal = "заряд 20% без зарядки, нужно от 30%")),
        )
        assertEquals("модель занята", NightSteps.refusal(ready.copy(engineBusy = true)))
        assertEquals("тихо 14 мин из 15", NightSteps.refusal(ready.copy(quietMs = 14L * 60_000)))
        assertEquals(
            "пауза перед повтором, ещё 10 мин",
            NightSteps.refusal(ready.copy(restLeftMs = 9L * 60_000 + 1)),
        )
        assertEquals(
            "модель ни разу не выбиралась — загружать нечего",
            NightSteps.refusal(ready.copy(modelChosen = false)),
        )
    }

    @Test
    fun `разговор в телеграме держит шаги ночи с порогом суда`() {
        val chat: (Long) -> String? = { needed -> if (needed == SelfJudgeDecision.QUIET_MS) "в телеграме разговор: тихо 1 мин из 15" else "чужой порог" }
        assertEquals("в телеграме разговор: тихо 1 мин из 15", NightSteps.refusal(ready.copy(chatRefusal = chat)))
        assertNull(NightSteps.refusal(ready.copy(chatRefusal = { null })))
    }

    @Test
    fun `новая ночь без итогов — нужны все три`() {
        val missing = NightSteps.missing(night())
        assertTrue(missing.any)
        assertEquals("строка о себе, зеркало, выводы, темы снов", missing.words())
    }

    @Test
    fun `молчание — ночь по кнопке с итогами всех трёх не трогается`() {
        val missing = NightSteps.missing(night("Строка о себе: …", "Зеркало: …", "Выводы: …", topics = ""))
        assertFalse(missing.any)
        assertEquals("", missing.words())
    }

    @Test
    fun `отказ «не делаю» — тоже итог, шаг не повторяется`() {
        val missing = NightSteps.missing(night(self = "Строка о себе: не предлагаю — …"))
        assertFalse(missing.selfLine)
        assertEquals("зеркало, выводы, темы снов", missing.words())
    }

    @Test
    fun `заряд до и после`() {
        assertEquals("заряд 78% → 75%", NightSteps.battery(78, 75, charging = false))
        assertEquals("заряд 78% → 79%, на зарядке", NightSteps.battery(78, 79, charging = true))
        assertEquals("заряд ? → 75%", NightSteps.battery(null, 75, charging = false))
    }

    @Test
    fun `итог — первые строки шагов через точку`() {
        assertEquals(
            "Строка о себе: не предлагаю · Выводы: сделано 1",
            NightSteps.summary(listOf("Строка о себе: не предлагаю\nподробно", "", "Выводы: сделано 1")),
        )
        assertEquals("шаги ничего не сказали", NightSteps.summary(emptyList()))
    }

    @Test fun liveModelShowsWorkWithoutAnnouncingAnotherLoad() = runBlocking {
        val session = NightSteps.ModelSession()
        val messages = mutableListOf<String>()
        val report = session.prepare(true, "Зеркало", { messages += it }) { "Дневная накладка" }
        assertEquals("Дневная накладка", report)
        assertEquals(listOf("Зеркало"), messages)
        var returns = 0
        repeat(2) { assertTrue(session.restore(true) { returns++; true }) }
        assertEquals(1, returns)
    }

    @Test fun coldNightReplacesLoadingWithWorkBeforeTheFirstStep() = runBlocking {
        val session = NightSteps.ModelSession()
        val messages = mutableListOf<String>()
        session.prepare(false, "Выводы", { messages += it }) { loading ->
            loading()
            "Готово"
        }
        assertEquals(listOf("Загружаю модель для ночи", "Выводы"), messages)
        assertFalse(session.restore(true) { false })
        session.restore(true) { error("повтор возврата") }
        Unit
    }

    @Test fun failedColdStartDoesNotReadTheSameFileForDay() = runBlocking {
        val session = NightSteps.ModelSession()
        assertNull(session.prepare(false, "Суд", { error("загрузка не начиналась") }) { null })
        assertTrue(session.restore(false) { error("повторное чтение") })
    }

    @Test fun cancelledSwitchRestoresTheDayOnce() = runBlocking {
        val session = NightSteps.ModelSession()
        val failure = runCatching {
            session.prepare(true, "Суд", {}) { throw kotlinx.coroutines.CancellationException("уступил") }
        }
        assertTrue(failure.exceptionOrNull() is kotlinx.coroutines.CancellationException)
        var returns = 0
        repeat(2) { session.restore(false) { returns++; true } }
        assertEquals(1, returns)
    }

    @Test fun failedLoadDelaysBothPathsAndPartialWorkOnlyTheSameNight() {
        val retry = NightSteps.Retry()
        val start = 10L
        val pause = NightSteps.REST_AFTER_FAILED_LOAD_MS
        retry.loadFailed(start)
        assertEquals(30 * 60_000L, pause)
        assertEquals(pause, retry.left(start))
        assertEquals(1L, retry.left(start + pause - 1, 21))
        assertEquals(0L, retry.left(start + pause))
        retry.unfinished(21, start + pause)
        assertEquals(0L, retry.left(start + pause))
        assertEquals(0L, retry.left(start + pause, 22))
        assertEquals(pause, retry.left(start + pause, 21))
        assertEquals(0L, retry.left(start + 2 * pause, 21))
        assertEquals("пауза перед повтором, ещё 30 мин", NightSteps.refusal(ready.copy(restLeftMs = pause)))
    }
}
