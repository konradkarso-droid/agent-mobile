package com.uroboros.will.forge

import com.uroboros.project.RepairStudy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File
import com.uroboros.util.PromptBudget
import com.uroboros.will.CompileResult
import com.uroboros.will.TermuxKotlinCompiler

/**
 * Шов к настоящему kotlinc и модели; охлаждение и бюджет остаются снаружи L1.
 * Не пушит/не гоняет CI, не запускает код и не проверяет его смысл на устройстве.
 * Отсутствие Termux, запрет и сбой среды — громкий CompilerRefusal, не null.
 * В TermuxKotlinCompiler исходник и jar создаются в ~/uroboros_tote, НЕ в /tmp
 * (на устройстве /tmp недоступен для записи). Внутренние tmp JVM этим швом не управляются.
 * Фактическую запись файлов проверяет живой прогон L2 на устройстве по чек-листу;
 * JVM-тест намеренно не проверяет файловую систему чужого процесса Termux.
 * Termux ограничивает вывод; ForgeRun ограничивает черновик, не гарантируя
 * отсутствие OOM в чужом процессе. Ремонт best-effort, неизвестный формат
 * диагностики завершает прогон без ложного зелёного света.
 */
class ForgeWiring internal constructor(
    private val compile: suspend (String) -> CompileResult,
    private val infer: suspend (String, String) -> String?,
) {
    constructor(compiler: TermuxKotlinCompiler, infer: suspend (String, String) -> String?) :
        this(compiler::compile, infer) {
            compileTogether = compiler::compileTogether
            compileStage = compiler::compileStage
        }

    internal var newPace: ((String) -> ForgePace)? = null
    private fun pace(input: ForgeAdmission.Input) = newPace?.let { create ->
        val count = input.module?.files?.size ?: (input.compileDependencies.size + 1)
        create("${input.intake.orderId}/$count/${input.localFirst}/${input.participants.isNotEmpty()}")
    }

    // План получает отдельный снимок. Время чтения и ожидания согласия
    // не становится временем работы, отмена диалога не создаёт образец.
    internal fun estimate(input: ForgeAdmission.Input) = pace(input)?.estimate()

    internal var compileStage: (suspend (Int, List<String>, List<String>) -> CompileResult)? = null

    /** Каждая часть получает отдельный допуск. Успех промежуточного шага
     * никогда не закрывает попытку. Общий вход компилируем при каждом заказе. */
    private suspend fun staged(module: KotlinModule, pace: ForgePace?, cooled: suspend () -> Boolean,
                               progress: (String) -> Unit): CompileResult {
        val build = compileStage ?: return CompileResult.Unavailable("нет сборки по частям")
        val proofs = mutableListOf<String>()
        val count = module.groups.size
        for ((i, group) in module.groups.withIndex()) {
            if (i > 0 && !cooled()) return CompileResult.Denied("нет допуска к следующей части")
            val result = build(i + 1, group, emptyList())
            if (result !is CompileResult.Success) return result
            val reply = result.stdout.trim()
            val proof = reply.substringAfter(' ', "")
            val action = when (reply.substringBefore(' ')) {
                "REUSED" -> "повторно проверен JAR"
                "BUILT" -> "скомпилирована"
                else -> return CompileResult.Unavailable("нет подтверждения сборки части")
            }
            if (!KotlinModule.receipt.matches(proof)) return CompileResult.Unavailable("неверный отпечаток части")
            proofs += proof
            pace?.part(reply.startsWith("REUSED "))
            progress("Часть ${i + 1}/$count · $action")
        }
        if (!cooled()) return CompileResult.Denied("нет допуска к сборке общего входа")
        val linked = build(0, listOf(module.code), proofs)
        if (linked is CompileResult.Success) {
            if (linked.stdout.trim() != "LINKED") return CompileResult.Unavailable("общий вход не подтверждён")
            progress("Общий вход собран со всеми частями")
        }
        return linked
    }

    internal var compileTogether: (suspend (String, List<String>) -> CompileResult)? = null

    internal var observeRepair: (suspend (String, String) -> CodePrototype.Draft)? = null
    internal var newStudy: (() -> RepairStudy)? = null

    // Один вход на экземпляр проводки процесса. Не читаем дисковый архив ради
    // нескольких сравнений. Отпечаток шаблона повторно проверяется внутри L1.
    private data class Prior(val revision: String, val input: ShortlistProbe)
    @Volatile private var prior: Prior? = null

    /** Один локальный журнал на подтверждение. Блокирующая запись только на IO.
     * При отказе записи нельзя переходить к следующему вызову модели/компилятора. */
    internal suspend fun runArchived(
        files: File,
        input: ForgeAdmission.Input,
        cooled: suspend () -> Boolean,
        onReport: (ForgeRun.ForgeReport) -> Unit,
    ): ForgeRun.ForgeReport {
        val revision = input.intake.orderSha?.takeIf {
            it.isNotBlank() && input.intake.orderId == ShortlistStudy.ORDER
        }
        val pace = withContext(Dispatchers.IO) { pace(input) }
        suspend fun admit() = pace?.admit(cooled) ?: cooled()
        val archive = withContext(Dispatchers.IO) { ForgeArchive.begin(files, input) }
        val lesson = if (input.stages == null && input.stageRepair == null && input.participants.isEmpty()) ExampleLesson.open(archive.dir, input) else null
        val progress = mutableListOf<String>()
        fun progressReport(report: ForgeRun.ForgeReport) = report.copy(
            samples = report.samples + progress, pace = pace?.line,
        )
        var latest: ForgeRun.ForgeReport? = null
        var capture: CodePrototype.Draft? = null
        var refusal: String? = null
        var prediction: RepairMirror? = null
        suspend fun record(draft: String, parts: List<String>): CompileResult {
            val module = input.module
            check(if (module == null) parts.isEmpty() else draft == module.code && parts == module.dependencies) {
                "Состав модуля изменился после подтверждения"
            }
            val n = withContext(Dispatchers.IO) {
                val attempt = archive.before(draft, module)
                if (attempt == 1 && input.localFirst && input.stages != null) {
                    val basis = if (input.participants.isEmpty()) RepairMirror.Basis.STAGES else RepairMirror.Basis.FRAGMENTS
                    val prior = RepairMirror(basis, true, true)
                    archive.forecast(draft, prior)
                    prediction = prior
                }
                if (attempt == 2) {
                    val previous = capture?.let { archive.observe(input, draft, it) }
                    val reused = lesson?.reused(draft) == true
                    // Ремонт копии и локальные строковые правки уже прошли открытые входы.
                    val passed = when {
                        reused || input.exampleCount == 0 -> false
                        input.intake.orderId == ForgeAdmission.REPAIR_ORDER || latest?.stringRepair == true -> true
                        else -> input.spec?.check(draft, hidden = false)?.matched == input.exampleCount
                    }
                    val prior = if (input.stageRepair != null) RepairMirror(RepairMirror.Basis.STAGES, true, true)
                        else if (input.participants.isNotEmpty()) RepairMirror(RepairMirror.Basis.FRAGMENTS, true, true)
                        else RepairMirror.forecast(previous, passed, input.controlCount > 0, reused)
                    archive.forecast(draft, prior)
                    prediction = prior
                }
                attempt
            }
            pace?.compile(n)
            if (pace != null || prediction != null) latest?.let {
                onReport(progressReport(it).copy(mirror = prediction?.describe() ?: it.mirror))
            }
            // Пауза записи могла изменить физический допуск.
            val result = when {
                !admit() -> CompileResult.Denied("допуск отозван после записи")
                module != null && module.groups.isNotEmpty() -> staged(module, pace, ::admit) { step ->
                    progress += step
                    latest?.let { onReport(progressReport(it)) }
                }
                module != null -> compileTogether?.invoke(draft, parts)
                    ?: CompileResult.Unavailable("нет совместного компилятора")
                input.dependencies.isEmpty() -> compile(draft)
                else -> compileTogether?.invoke(draft, input.compileDependencies.map { it.text })
                    ?: CompileResult.Unavailable("нет совместного компилятора")
            }
            withContext(NonCancellable + Dispatchers.IO) { archive.after(n, result) }
            if (n == 1 && lesson != null && result is CompileResult.Success)
                withContext(Dispatchers.IO) { lesson.inspect(draft) }
            return result
        }
        val recording = ForgeWiring({ record(it, emptyList()) }, { prompt, material ->
            val observer = observeRepair
            val short = ForgeRepair.missingSpectrum(input.intake.orderId, input.initialDraft, latest?.errors.orEmpty())
            val system = if (short) ForgeRepair.PREFIX_SYSTEM else prompt
            val request = if (short) ForgeRepair.PREFIX_REQUEST else material
            val answer = observer?.invoke(system, request)
                ?: CodePrototype.Draft(infer(system, request))
            val text = answer.text
            if (text == null) refusal = answer.reason
            val revised = if (short && text != null) {
                ForgeRepair.appendSpectrum(input.initialDraft, text).also {
                    if (it == null) refusal = ForgeRepair.rejection(text, input.initialDraft)
                        ?: "ответ не совпал с контрактом LexemeSpectrum"
                }
            } else text
            capture = answer.copy(text = revised)
            revised
        }).also {
            it.newStudy = newStudy
            it.compileTogether = ::record
        }
        var state = "INTERRUPTED"
        try {
            val result = recording.run(input.designMd, input.auditMapJson, input.newFiles,
                input.compileDraft, input.material, ::admit, { latest = it; onReport(progressReport(it)) }, stagedOrder = true,
                textFoldStudy = input.intake.orderId == Counterexamples.ORDER,
                coreOrder = ForgeRun.LocalOrder.from(input.intake.orderId),
                task = input.task, author = if (input.task == null) null else { system, message ->
                    val local = if (system == ForgeRepair.FIX_EXAMPLE) lesson?.take() else null
                    local ?: infer(system, message)
                },
                fragments = input.participants,
                preferSeparate = input.stageRepair?.boards?.preferred == true,
                fileRepair = input.intake.orderId == ForgeAdmission.REPAIR_ORDER,
                compileOnly = input.dependencies.isNotEmpty() || (input.intake.draftOrigin == ForgeIntake.Origin.LOCAL_FILE &&
                    input.intake.orderId != ForgeAdmission.REPAIR_ORDER),
                firstProbe = prior?.takeIf { it.revision == revision }?.input)
            val shown = progressReport(if (result.stop == ForgeRun.Stop.REPAIR_STOPPED && refusal != null)
                result.copy(stopReason = refusal) else result)
            if (input.module?.groups?.isNotEmpty() == true && result.stop != null &&
                result.compilation != ForgeRun.Compilation.SUCCEEDED) {
                latest = shown.copy(samples = shown.samples +
                    "После устранения причины повторите заказ. Сверю сохранённые части перед сборкой.")
            } else latest = when {
                input.linked != null -> shown.copy(samples = shown.samples + input.linked.summary())
                lesson != null -> withContext(Dispatchers.IO) { lesson.assess(shown) }
                else -> shown
            }
            state = "FINISHED"
        } catch (e: CancellationException) {
            state = "CANCELLED"
            throw e
        } finally {
            val mirror = withContext(NonCancellable + Dispatchers.IO) { archive.finish(latest, state) }
            if (mirror != null) latest = latest?.copy(mirror = mirror)
            if (state == "FINISHED" && input.pending.isNotEmpty() && latest?.stop == null) {
                try {
                    withContext(NonCancellable + Dispatchers.IO) { ForgeBoard.publish(archive) }
                } catch (e: Exception) {
                    // Прогон уже записан. Не выдаём сбой доски за отказ компилятора.
                    latest = latest?.let { it.copy(samples = it.samples + "Не удалось обновить доску проверок") }
                }
            }
            val done = latest
            if (state == "FINISHED" && revision != null && done?.compiled == true &&
                done.stop == null && done.draftTested && done.nextProbe != null) {
                prior = Prior(revision, done.nextProbe)
            }
        }
        val finished = checkNotNull(latest)
        val note = if (lesson == null) null else withContext(Dispatchers.IO) { lesson.publish() }
        val timing = pace?.let { withContext(Dispatchers.IO) {
            it.finish(finished.compiled && finished.stop == null && finished.refused.isEmpty(), input.estimate, finished.stop)
        } }
        val final = finished.copy(pace = timing,
            learning = if (note == null) finished.learning else "${finished.learning} · $note")
        if (lesson != null || final.mirror != null || timing != null) onReport(final)
        return final
    }

    suspend fun run(
        designMd: String,
        auditMapJson: String,
        newFiles: List<String>,
        initialDraft: String,
        material: String,
        cooled: suspend () -> Boolean,
        onReport: (ForgeRun.ForgeReport) -> Unit = {},
        stagedOrder: Boolean = false,
        textFoldStudy: Boolean = false,
        coreOrder: ForgeRun.LocalOrder? = null,
        firstProbe: ShortlistProbe? = null,
        compileOnly: Boolean = false,
        fileRepair: Boolean = false,
        fragments: List<ForgeFragment> = emptyList(),
        task: String? = null,
        preferSeparate: Boolean = false,
        author: (suspend (String, String) -> String?)? = null,
    ): ForgeRun.ForgeReport {
        require(!compileOnly || task == null)
        val study = if (task != null || compileOnly || textFoldStudy || coreOrder != null) null else newStudy?.invoke()
        var latest: ForgeRun.ForgeReport? = null
        fun diagnostics(result: CompileResult): String? = when (result) {
            is CompileResult.Success -> null
            // Termux уже отделил шум; не переформулируем диагностику.
            is CompileResult.CompileFailure -> result.stderr
            is CompileResult.Unavailable -> throw ForgeRun.CompilerRefusal("компилятор недоступен: ${result.reason}")
            is CompileResult.Denied -> throw ForgeRun.CompilerRefusal("компиляция запрещена: ${result.reason}")
        }
        val final = ForgeRun.run(
            designMd, auditMapJson, newFiles, initialDraft,
            stagedOrder = stagedOrder,
            textFoldStudy = textFoldStudy, coreOrder = coreOrder, firstProbe = firstProbe,
            compile = { diagnostics(compile(it)) },
            preferSeparate = preferSeparate,
            compileModule = { draft, parts ->
                val together = compileTogether ?: throw ForgeRun.CompilerRefusal("нет совместного компилятора")
                diagnostics(together(draft, parts))
            },
            beforeCompile = cooled,
            task = task, author = author, fileRepair = fileRepair, fragments = fragments,
            preferLocal = stagedOrder && task != null && !fileRepair,
            repair = if (compileOnly || task != null) null else repairExample@ { prompt ->
                if (!cooled() || !PromptBudget.fits(prompt) || !PromptBudget.fits(material)) null
                else {
                    val failed = latest
                    if (textFoldStudy && failed?.compiled == true) {
                        val request = "$material $prompt"
                        return@repairExample if (PromptBudget.fits(request)) infer(Counterexamples.INSTRUCTION, request) else null
                    }
                    val hint = if (study != null && failed != null && failed.errors.isNotEmpty())
                        study.prior(failed.draft, failed.errors.map { it.message }) else null
                    val enriched = hint?.let { "$it\n$prompt" }?.takeIf { PromptBudget.fits(it) } ?: prompt
                    if (study != null && !cooled()) null else infer(enriched, material)
                }
            },
            onReport = { latest = it; onReport(it) },
        )
        if (study == null) return final
        if (final.attempts == 2 && final.draftTested &&
            (final.compiled || final.stop == ForgeRun.Stop.LIMIT)) {
            study.finish(final.draft, final.compiled)
        }
        return final.copy(learning = study.status).also(onReport)
    }
}
