package com.uroboros.will.tasks

import com.uroboros.safety.SafetyZone
import com.uroboros.initiative.ForgeInitiative
import com.uroboros.safety.SafetyZoneSource
import com.uroboros.will.StepOutcome
import com.uroboros.will.StepOperate
import com.uroboros.will.StepTest
import com.uroboros.will.ToteEngine
import com.uroboros.will.ToteResult
import com.uroboros.will.forge.ForgeAdmission
import com.uroboros.will.forge.ExampleSearch
import com.uroboros.will.forge.ForgeChoice
import com.uroboros.will.forge.Counterexamples
import com.uroboros.will.forge.LinkedChange
import com.uroboros.will.forge.ForgeIntake
import com.uroboros.will.forge.ForgeRun
import com.uroboros.will.forge.ForgeFragment
import com.uroboros.will.forge.ProbeOrder
import com.uroboros.will.forge.StagePlan
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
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
    private val asset: (String) -> String,
    private val graph: (() -> com.uroboros.project.ProjectGraph)? = null,
    private val fragments: () -> List<ForgeFragment> = { emptyList() },
    private val probeOrder: () -> ProbeOrder? = { null },
    private val estimate: ((ForgeAdmission.Input) -> ForgeAdmission.Estimate?)? = null,
    private val runForge: suspend (ForgeAdmission.Input, suspend () -> Boolean, (ForgeRun.ForgeReport) -> Unit) -> ForgeRun.ForgeReport,
) {
    enum class Phase { IDLE, RUNNING, FINISHED, STOPPED }
    enum class Thermal { NOT_CHECKED, WAITING, ALLOWED, REFUSED }
    data class Observation(
        val phase: Phase = Phase.IDLE,
        val thermal: Thermal = Thermal.NOT_CHECKED,
        val report: ForgeRun.ForgeReport? = null,
        val reason: String? = null,
        val intakeMissing: List<String> = emptyList(),
        val pending: List<String> = emptyList(),
        val intakeWarnings: List<String> = emptyList(),
        val chatId: String? = null,
    ) {
        fun nextStep(): String? {
            if (phase != Phase.STOPPED) return null
            if (thermal == Thermal.REFUSED) return "Остановился по условиям безопасности. Проверьте состояние телефона."
            if (intakeMissing.isNotEmpty()) return ForgeInitiative.afterStop(ForgeRun.Stop.GATES)
            val failedControl = report?.let { it.controlMatches != null && it.controlMatches != it.controlCount } == true
            return ForgeInitiative.afterStop(report?.stop, failedControl)
        }

        // В ленту не копируем диагностику, исходник и ответы скрытых проверок.
        fun chatStatus(): String = when (phase) {
            Phase.IDLE -> "Сборка не началась."
            Phase.RUNNING -> if (thermal == Thermal.WAITING) "Жду, пока телефон остынет."
                else listOfNotNull("Работаю над задачей в Кузнице.", report?.pace).joinToString("\n")
            Phase.STOPPED -> listOfNotNull("${nextStep()} Подробности на экране Кузницы.",
                report?.pace?.takeIf { report.stop != null }).joinToString("\n")
            Phase.FINISHED -> {
                val checked = report?.takeIf { it.compiled && it.draftTested && it.stop == null &&
                    it.exampleCount > 0 && it.exampleMatches == it.exampleCount &&
                    it.controlCount > 0 && it.controlMatches == it.controlCount }
                val counts = checked?.let { "Результат совпал с примерами (${it.exampleMatches}/${it.exampleCount}) " +
                    "и отдельной проверкой (${it.controlMatches}/${it.controlCount}). " }.orEmpty()
                listOfNotNull("Код собран. ${counts}Код не запускал. Результат в архиве Кузницы.",
                    report?.pace).joinToString("\n")
            }
        }
    }

    val dialogue: ForgeDialogue = ForgeDialogue(fragments)
    private val mutableObservation = MutableStateFlow(Observation())
    val observation: StateFlow<Observation> = mutableObservation
    @Volatile private var job: Job? = null

    /** Чтение из APK на IO. Проверка не расходует попытку и не запускает TOTE. */
    fun prepare(id: String, selected: String? = null, task: String? = null,
                question: StagePlan.Question? = null, document: String? = null,
                originalHash: String? = null): ForgeAdmission.Input {
        if (originalHash != null) {
            require(id == ForgeAdmission.REPAIR_ORDER && selected != null &&
                ForgeIntake.checklistRef(selected) == originalHash) {
                "Файл изменился после вопроса. Выберите его заново."
            }
        }
        val history = probeOrder()
        val order = if (id == ForgeAdmission.REPAIR_ORDER && !document.isNullOrBlank())
            history?.forDocument(document) else history
        val input = ForgeAdmission.read(id, selected, task, graph, asset, fragments(), order, question)
        if (originalHash != null) {
            require(input.searchRepair && (input.search ?: ExampleSearch.from(input.spec, repair = true))?.program != null) {
                "Уточнения не хватило для однозначного выбора. Опишите правило словами. Ремонт не запускал."
            }
        }
        return input.withEstimate(estimate?.invoke(input))
    }

    /** Сравнение на IO, без открытия графа и частных файлов. Явный
     * заказ идёт сразу в prepare. Здесь нет согласия и нет запуска. */
    fun assess(text: String, choices: List<String>): ForgeChoice.Report {
        val notes = mutableMapOf<String, String>()
        fun paused() = ForgeChoice.Report(null, "Сравнение приостановлено по условиям устройства.", emptyMap())
        fun ready() = safeToWork() && watchdog.zone.value == SafetyZone.COMFORT && job?.isCompleted != false
        if (!ready()) return paused()
        val inputs = mutableMapOf<String, String>()
        val candidates = choices.distinct().mapNotNull { id ->
            if (!ready()) return paused()
            when (id) {
                ForgeAdmission.TASK_ORDER, ForgeAdmission.FILE_ORDER, ForgeAdmission.REPAIR_ORDER -> return@mapNotNull null
                LinkedChange.ORDER -> {
                    notes[id] = "Для оценки нужен граф проекта"
                    return@mapNotNull null
                }
            }
            try {
                val input = ForgeAdmission.read(id) { name -> inputs.getOrPut(name) { asset(name) } }
                val time = estimate?.invoke(input)
                val local = ForgeRun.LocalOrder.from(id) != null
                if (time == null || time.model.isNullOrBlank()) {
                    notes[id] = "Прогноз недоступен"
                    return@mapNotNull null
                }
                if (!local && input.dependencies.isEmpty() && time.model == "no-model") {
                    notes[id] = "Для ремонта может потребоваться модель"
                    return@mapNotNull null
                }
                val names = (input.dependencies.map { it.path } + input.source).map {
                    it.substringAfterLast('/').removeSuffix(".kt").lowercase()
                }.toSet()
                ForgeChoice.Candidate(id, names, local || id == Counterexamples.ORDER, time)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                notes[id] = "Не удалось проверить постановку"
                null
            }
        }
        if (!ready()) return paused()
        val report = ForgeChoice.assess(text, candidates)
        return report.copy(details = report.details + notes)
    }

    private fun refuse(reason: String): Boolean {
        mutableObservation.value = Observation(phase = Phase.STOPPED, reason = reason,
            intakeMissing = listOf(reason))
        return false
    }

    /** Согласие относится к показанному снимку. Повторно читаем доверенный
     * источник, даже если переданная запись внутренне согласована. */
    @Synchronized fun start(confirmed: ForgeAdmission.Input, reread: String? = null, task: String? = null,
                            watch: ForgeDialogue.Watch? = null): Boolean {
        if (job?.isCompleted == false) return false
        val request = try {
            ForgeAdmission.read(confirmed.intake.orderId, reread, task, graph, asset, fragments(),
                confirmed.probeOrder, confirmed.question)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return refuse(e.message ?: "Не удалось прочитать заказ")
        }
        if (request != confirmed) return refuse("Снимок заказа изменился. Проверьте и подтвердите его заново.")
        return launchObservation(Observation(phase = Phase.RUNNING, pending = request.pending,
            chatId = task?.let { "forge-" + java.util.UUID.randomUUID() },
            intakeWarnings = ForgeIntake.warnings(request.intake))) { publish ->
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
                    val success = report?.let { it.compiled && it.stop == null && it.refused.isEmpty() } == true
                    StepOutcome(success, success, report?.stop?.name ?: "forge",
                        detail = report?.let { (it.refused + listOfNotNull(it.stopReason)).joinToString("; ") }.orEmpty(), awaitingFirstAttempt = report == null)
                },
                operate = StepOperate { _, _ ->
                    runForge(request.withEstimate(confirmed.estimate), ::cooled) { report -> publish { it.copy(report = report) } }
                },
                watchdog = watchdog,
                // Одна агентная операция; иначе новый ForgeRun сбросит лимит компиляции.
                maxIterations = 1,
                verifyLastOperation = true,
            )
            when (val result = tote.run(null, "Кузница")) {
                is ToteResult.Success -> publish { it.copy(phase = Phase.FINISHED, report = result.finalState) }
                is ToteResult.HardStopped -> {
                    val report = result.lastState
                    val chat = observation.value.chatId
                    if (watch != null && report?.repairProbe != null && chat != null &&
                        job?.isActive == true && watchdog.zone.value == SafetyZone.COMFORT && safeToWork()) {
                        dialogue.afterStop(watch, chat, request, report)
                    }
                    publish { it.copy(phase = Phase.STOPPED, report = report) }
                }
                is ToteResult.Evacuated -> publish {
                    it.copy(phase = Phase.STOPPED, reason = result.reason, report = result.lastState,
                        thermal = if (watchdog.zone.value == SafetyZone.CRITICAL) Thermal.REFUSED else it.thermal)
                }
            }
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

    @Synchronized fun stop() { job?.cancel() }
}
