package com.uroboros.will.tasks

import com.uroboros.safety.SafetyZone
import com.uroboros.safety.SafetyZoneSource
import com.uroboros.will.StepOutcome
import com.uroboros.will.StepOperate
import com.uroboros.will.StepTest
import com.uroboros.will.ToteEngine
import com.uroboros.will.ToteResult
import com.uroboros.will.forge.ForgeRun
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Тот же допуск зоны, что у ChatTasks: ожидание не расходует попытку компиляции. */
internal suspend fun awaitTaskComfort(
    watchdog: SafetyZoneSource,
    current: () -> Boolean,
    onWait: () -> Unit,
) {
    if (watchdog.zone.value != SafetyZone.COMFORT) {
        onWait()
        watchdog.zone.first { it == SafetyZone.COMFORT || !current() }
    }
}

/** Агентный контур над единственным прогоном ForgeRun. Владелец — область процесса. */
internal class ForgeTask(
    private val scope: CoroutineScope,
    private val watchdog: SafetyZoneSource,
    private val safeToWork: () -> Boolean,
    private val runForge: suspend (Request, suspend () -> Boolean, (ForgeRun.ForgeReport) -> Unit) -> ForgeRun.ForgeReport,
) {
    data class Request(
        val designMd: String,
        val auditMapJson: String,
        val newFiles: List<String>,
        val initialDraft: String,
        val material: String,
    )
    enum class Phase { IDLE, RUNNING, FINISHED, STOPPED }
    enum class Thermal { NOT_CHECKED, WAITING, ALLOWED, REFUSED }
    data class Observation(
        val phase: Phase = Phase.IDLE,
        val thermal: Thermal = Thermal.NOT_CHECKED,
        val report: ForgeRun.ForgeReport? = null,
        val reason: String? = null,
        val diagnostic: ForgeDiagnostic.Scenario? = null,
        val diagnosticCalls: ForgeDiagnostic.Calls = ForgeDiagnostic.Calls(),
    )

    private val mutableObservation = MutableStateFlow(Observation())
    val observation: StateFlow<Observation> = mutableObservation
    private var job: Job? = null

    /** Один активный прогон; повторный тап не сбрасывает потолок попыток. */
    fun start(request: Request): Boolean = launchObservation(Observation(phase = Phase.RUNNING)) { publish ->
        suspend fun cooled(): Boolean {
            awaitTaskComfort(watchdog, { job?.isActive == true }) {
                publish { it.copy(thermal = Thermal.WAITING) }
            }
            val allowed = job?.isActive == true && safeToWork() && watchdog.zone.value == SafetyZone.COMFORT
            publish { it.copy(thermal = if (allowed) Thermal.ALLOWED else Thermal.REFUSED) }
            return allowed
        }
        val tote = ToteEngine<ForgeRun.ForgeReport?>(
            test = StepTest { report ->
                val success = report?.let { it.compiled && it.refused.isEmpty() } == true
                StepOutcome(success, success, report?.stop?.name ?: "forge",
                    detail = report?.let { (it.refused + listOfNotNull(it.stopReason)).joinToString("; ") }.orEmpty(), awaitingFirstAttempt = report == null)
            },
            operate = StepOperate { _, _ ->
                runForge(request, ::cooled) { report -> publish { it.copy(report = report) } }
            },
            watchdog = watchdog,
            // Одна агентная операция; иначе новый ForgeRun сбросит лимит компиляции.
            maxIterations = 1,
            verifyLastOperation = true,
        )
        when (val result = tote.run(null, "Кузница")) {
            is ToteResult.Success -> publish { it.copy(phase = Phase.FINISHED, report = result.finalState) }
            is ToteResult.HardStopped -> publish { it.copy(phase = Phase.STOPPED, report = result.lastState) }
            is ToteResult.Evacuated -> publish {
                it.copy(phase = Phase.STOPPED, reason = result.reason, report = result.lastState,
                    thermal = if (watchdog.zone.value == SafetyZone.CRITICAL) Thermal.REFUSED else it.thermal)
            }
        }
    }

    /** Симуляция использует тот же слот наблюдения/отмены, но не реальный Tote/инструменты. */
    fun startDiagnostic(scenario: ForgeDiagnostic.Scenario): Boolean =
        launchObservation(Observation(phase = Phase.RUNNING, diagnostic = scenario)) { publish ->
            if (!safeToWork() || watchdog.zone.value == SafetyZone.CRITICAL) {
                publish { it.copy(phase = Phase.STOPPED, reason = "симуляция не запущена: реальный допуск задачи не получен") }
            } else {
                val result = ForgeDiagnostic.run(
                    scenario,
                    // Объявленная пауза для чтения экрана, не замер тепла/скорости.
                    pauseForDisplay = { delay(2500L) },
                    onReport = { report -> publish { it.copy(report = report) } },
                    onThermal = { thermal -> publish { it.copy(thermal = thermal) } },
                    onCalls = { calls -> publish { it.copy(diagnosticCalls = calls) } },
                )
                publish { it.copy(phase = if (result.compiled) Phase.FINISHED else Phase.STOPPED, report = result) }
            }
        }

    private fun launchObservation(
        initial: Observation,
        run: suspend (((Observation) -> Observation) -> Unit) -> Unit,
    ): Boolean {
        if (job?.isCompleted == false) return false
        mutableObservation.value = initial
        val next = scope.launch(start = CoroutineStart.LAZY) {
            fun publish(change: (Observation) -> Observation) {
                mutableObservation.value = change(mutableObservation.value)
            }
            try {
                run(::publish)
            } catch (cancelled: CancellationException) {
                publish { it.copy(phase = Phase.STOPPED, reason = "прогон отменён",
                    thermal = if (it.thermal == Thermal.WAITING) Thermal.REFUSED else it.thermal) }
                throw cancelled
            } catch (failure: Exception) {
                publish { it.copy(phase = Phase.STOPPED, reason = "сбой прогона: ${failure.javaClass.simpleName}: ${failure.message}") }
            }
        }
        job = next
        // Отмена до первого входа в тело launch тоже должна быть видна.
        next.invokeOnCompletion {
            if (job === next && mutableObservation.value.phase == Phase.RUNNING) {
                mutableObservation.value = mutableObservation.value.copy(
                    phase = Phase.STOPPED, reason = "прогон отменён")
            }
        }
        next.start()
        return true
    }

    fun stop() { job?.cancel() }
}
