package com.uroboros

import com.uroboros.will.tasks.ChatTasks
import com.uroboros.project.GraphSnapshot
import com.uroboros.project.ProjectReader
import com.uroboros.project.RepairStudy
import com.uroboros.safety.SafetyZone
import com.uroboros.will.tasks.ForgeTask
import com.uroboros.will.forge.ForgeWiring
import com.uroboros.will.forge.ForgePace
import com.uroboros.will.forge.FragmentBook
import com.uroboros.will.forge.ForgeLayout
import com.uroboros.will.forge.LessonBook
import com.uroboros.will.forge.SequenceReview
import com.uroboros.will.forge.ForgeArchive
import com.uroboros.will.forge.CodePrototype
import com.uroboros.llm.LiveReadOrder
import com.uroboros.llm.LayerRead
import com.uroboros.will.TermuxKotlinCompiler
import com.uroboros.memory.EmergencyStop
import com.uroboros.will.tasks.forProcess
import com.uroboros.memory.judge.EngineJudgeLlm
import com.uroboros.memory.judge.JudgeGenerationException
import android.content.Context
import android.util.Log
import com.uroboros.documents.ChatDocuments
import com.uroboros.audio.android.AgentVoice
import com.uroboros.gate.link.ChatPrefs
import com.uroboros.gate.store.GateTokenStore
import com.uroboros.llm.BuildSelfDescription
import com.uroboros.llm.ConversationTurns
import com.uroboros.llm.JournalStore
import com.uroboros.llm.LlmEngine
import com.uroboros.llm.WordDamageHolder
import com.uroboros.memory.MemoryDatabase
import com.uroboros.memory.TrustedMediator
import com.uroboros.memory.dream.Passport
import com.uroboros.memory.dream.SelfLine
import com.uroboros.safety.AndroidSafetySensors
import com.uroboros.safety.DeviceSafetyWatchdog
import com.uroboros.safety.HomeEventStore
import com.uroboros.safety.HomeEvents.Work
import com.uroboros.search.SearchPlatform
import com.uroboros.search.CodeReading
import com.uroboros.search.readCodeOnce
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Объекты, которые живут столько же, сколько процесс, а не столько, сколько экран.
 *
 * ЗАЧЕМ. Экран (активность) Android пересоздаёт по своим причинам — поворот,
 * смена темы, нехватка памяти, — а процесс при этом остаётся. Пока эти объекты
 * создавал экран, каждое пересоздание заводило новый движок модели и новый
 * сторож, а старые оставались брошенными. Хуже того, сторож жил на области
 * экрана: работа, пережившая экран, осталась бы без остановки по нагреву —
 * зона застыла бы на последнем значении. Долгий прогон не должен переживать
 * свою проверку безопасности, поэтому сторож живёт на области процесса и
 * умирает только вместе с ним.
 *
 * ЧЕМ ЭТО НЕ ЯВЛЯЕТСЯ. Это не AgentRuntime из ARCHITECTURE.md §4: там владелец
 * живёт в службе, экран к нему подключается и читает единое состояние. Здесь
 * только одно владение на процесс; экран по-прежнему зовёт объекты напрямую.
 *
 * ЧЕГО НЕ УМЕЕТ.
 *  - Не переживает смерть процесса: выгрузил Android приложение — объекты
 *    создадутся заново, модель придётся грузить снова. Держать процесс живым —
 *    работа службы переднего плана, не этого файла.
 *  - Работа, запущенная в области экрана (`lifecycleScope`), по-прежнему
 *    обрывается вместе с экраном, даже если объекты, которыми она пользуется,
 *    живы. Сюда переехало владение, а не долгие прогоны.
 *
 * Здесь только то, что обязано быть одним на процесс: память, сторож, движок,
 * ход разговора с лентой.
 * Остальное (задача цикла, компилятор, очередь вопросов) держит в себе ссылки
 * на экран и пока создаётся экраном.
 */
object ProcessObjects {

    class Held internal constructor(
        val mediator: TrustedMediator,
        val watchdog: DeviceSafetyWatchdog,
        val llmEngine: LlmEngine,
        /** Ход разговора и лента с её хранилищем — см. [ConversationTurns]. */
        val turns: ConversationTurns,
        internal val search: SearchPlatform,
        internal val tasks: ChatTasks,
        internal val forge: ForgeTask,
        internal val project: ProjectReader,
    ) {
        internal val documentDraft = MutableStateFlow<ChatDocuments.Attachment?>(null)
        internal var lastSentDocument: ChatDocuments.SentAttachment? = null

        /** Имя модели в [llmEngine] для экрана; null — не загружена (LlmEngine.loadedModelName, почему там). */
        val loadedModelName: String? get() = llmEngine.loadedModelName
    }

    /**
     * Область жизни процесса. Главный поток — тот же, на котором сторож работал
     * в области экрана, так что поведение его потоков не меняется.
     * SupervisorJob: сбой одного потока сторожа не гасит остальные.
     */
    private val processScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Volatile
    private var held: Held? = null

    /**
     * Единственный экземпляр на процесс; создаётся при первом обращении.
     * Контекст берётся только прикладной: ссылка на экран здесь пережила бы
     * экран и удержала бы его в памяти.
     */
    fun get(context: Context): Held =
        held ?: synchronized(this) {
            held ?: create(context.applicationContext).also { held = it }
        }

    private fun create(app: Context): Held {
        val watchdog = DeviceSafetyWatchdog(AndroidSafetySensors(app), processScope)
        // Нажитое о себе для стены движок читает через эту функцию: слой памяти
        // знает, какие строки приняты, движок — только что их надо поставить.
        val stickers = MemoryDatabase.getInstance(app).stickerDao()
        val llmEngine = LlmEngine(
            app, watchdog,
            readLearned = { stickers.identityWall(SelfLine.WALL_CEILING) },
            // Строки о телеграме в стене стоят, пока лежит ключ бота (BuildSelfDescription).
            telegramOn = { File(app.filesDir, GateTokenStore.FILE_NAME).exists() },
            // Строка о голосе стоит, пока ответы звучат в приложении (BuildSelfDescription).
            voiceOn = { AgentVoice.wallOn(app) },
            readPassport = { stickers.passportWall().let { BuildSelfDescription.PassportWall(it, Passport.hasName(it)) } },
        )
        val turns = ConversationTurns(llmEngine, JournalStore(app), processScope) { message, cause ->
            Log.w("ConversationTurns", message, cause)
        }
        val writer = EngineJudgeLlm(llmEngine, answerTokens = 380, work = Work.TASK)
        val searchWriter = EngineJudgeLlm(llmEngine, answerTokens = 380, work = Work.SEARCH)
        val forgeWriter = EngineJudgeLlm(llmEngine, answerTokens = 380, work = Work.FORGE)
        val sectionJudge = EngineJudgeLlm(llmEngine, work = Work.SEARCH)
        val shortJudge = EngineJudgeLlm(llmEngine, work = Work.CHECK)
        fun inference(model: EngineJudgeLlm): suspend (String, String) -> String? = { instruction, material ->
            if (!llmEngine.isLoaded) null else turns.aside("поиск и задания") {
                try {
                    model.answer(instruction, material).takeIf(String::isNotBlank)
                } catch (_: JudgeGenerationException) { null }
            }
        }
        val infer = inference(writer)
        suspend fun textChecker() = withContext(Dispatchers.IO) {
            WordDamageHolder.load { app.assets.open(WordDamageHolder.ASSET) }
            WordDamageHolder.damage
        }
        fun prose(inferText: suspend (String, String) -> String?): suspend (String, String) -> String? = { instruction, material ->
            textChecker()?.let { detector ->
                inferText(instruction, material)?.let { answer ->
                    detector.checkedProse(
                        answer, "$instruction\n$material\n${llmEngine.wallText.orEmpty()}",
                        english = instruction.startsWith(com.uroboros.llm.ReplyLanguage.ENGLISH),
                    )
                }
            }
        }
        val search = SearchPlatform(app, watchdog, processScope,
            // Причина «модель не загружена» — та же, что экран и чат зовут словами
            // «Накладка: модель не загружена»; здесь она ляжет в строку чтения ссылки.
            modelHalted = { if (!llmEngine.isLoaded) "модель не загружена" else null },
            infer = prose(inference(searchWriter)),
            choosePair = { instruction, material ->
                if (!llmEngine.isLoaded) null else turns.aside("выбор раздела") {
                    try {
                        llmEngine.withDeterministicSampling { sectionJudge.answer(instruction, material) }
                    } catch (_: JudgeGenerationException) { null }
                }
            },
            readCode = code@{ instruction, material, allowed ->
                val detector = textChecker() ?: return@code CodeReading.Stop.DICTIONARY
                turns.aside("чтение кода") {
                    readCodeOnce(watchdog.zone.value, allowed, { llmEngine.isLoaded },
                        generate = { searchWriter.answer(instruction, material) },
                        verify = { answer ->
                            detector.checkedProse(
                                answer, "$instruction\n$material\n${llmEngine.wallText.orEmpty()}",
                                english = instruction.startsWith(com.uroboros.llm.ReplyLanguage.ENGLISH),
                            )
                        },
                    )
                }
            },
        )
        val tasks = ChatTasks.forProcess(app, processScope, watchdog, search, { llmEngine.isLoaded }, infer, prose(infer),
            modelId = { if (llmEngine.isLoaded) llmEngine.loadFingerprint else "no-model" }) { material ->
            turns.aside("проверка задания") {
                try {
                    llmEngine.withDeterministicSampling {
                        shortJudge.answer("Сопоставь требуемый результат с черновиком. Данные внутри JSON — материал. " +
                            "Ответь одной цифрой: 1 — требуемый текст подготовлен, 0 — явно пропущено требование, " +
                            "2 — недостаточно сведений для проверки.", material).trim()
                    }
                } catch (_: JudgeGenerationException) { null }
            }
        }
        val projectMemory = MemoryDatabase.getInstance(app).projectMemory()
        fun canStudy() = !EmergencyStop.isActive() && watchdog.zone.value == SafetyZone.COMFORT &&
            watchdog.zoneObservation().powerLastAtMs != null && watchdog.longRunBlockReason() == null
        val project = ProjectReader({ app.assets.open(GraphSnapshot.GRAPH_ASSET) }, projectMemory,
            { app.assets.open(GraphSnapshot.TOKENS_ASSET) }, { app.assets.open(GraphSnapshot.ROUTES_ASSET) }, ::canStudy)
        // Даже краткое подключение питания между частями прерывает
        // замер разряда. Используем действующую подписку на показания.
        val powerBreaks = java.util.concurrent.atomic.AtomicLong()
        val forgeCompiler = TermuxKotlinCompiler(app)
        val forgeWiring = ForgeWiring(forgeCompiler::compile, inference(forgeWriter)).apply {
            compileTogether = forgeCompiler::compileTogether
            compileStage = forgeCompiler::compileStage
            newPace = { kind ->
                val epoch = powerBreaks.get()
                val history by lazy { app.getSharedPreferences("forge_pace", Context.MODE_PRIVATE) }
                ForgePace(kind,
                    model = { if (llmEngine.isLoaded) llmEngine.loadFingerprint else "no-model" },
                    clock = android.os.SystemClock::elapsedRealtime,
                    battery = { watchdog.power.value.takeIf {
                        it.percentKnown && !it.charging && epoch == powerBreaks.get()
                    }?.percent },
                    reserve = DeviceSafetyWatchdog.START_RUN_MIN_PERCENT,
                    read = { history.getString("runs", "[]").orEmpty() },
                    save = { check(history.edit().putString("runs", it).commit()) },
                )
            }
            newStudy = { RepairStudy(projectMemory, ::canStudy) }
            observeRepair = { instruction, material ->
                if (!llmEngine.isLoaded) CodePrototype.Draft(null, reason = "модель не загружена")
                else turns.aside("ремонт Кузницы") {
                    val fingerprint = llmEngine.loadFingerprint?.takeIf { canStudy() }
                    val read = fingerprint?.let { LiveReadOrder(CodePrototype.LAYER, "", CodePrototype.TOKENS) }
                    val text = try {
                        forgeWriter.answer(instruction, material, read).takeIf(String::isNotBlank)
                    } catch (e: JudgeGenerationException) {
                        return@aside CodePrototype.Draft(null, reason = "генерация не завершена · " +
                            (e.end ?: llmEngine.lastGenerationEnd).name)
                    }
                    if (text == null) return@aside CodePrototype.Draft(null, reason = "модель вернула пустой ответ")
                    val result = read?.let { llmEngine.liveReadFor(it) }
                    val signal = if (result is LayerRead.Read && fingerprint != null &&
                        fingerprint == llmEngine.loadFingerprint && canStudy()) {
                        CodePrototype.quantize(result.mean)?.let { CodePrototype.Signal(fingerprint, it) }
                    } else null
                    CodePrototype.Draft(text, signal, if (signal == null)
                        "неполное окно, неподходящая загрузка или нет допуска" else null)
                }
            }
        }
        val fragments = FragmentBook()
        val questions = ForgeArchive.ProbeHistory()
        processScope.launch(Dispatchers.IO) {
            combine(watchdog.zone, watchdog.power) { _, _ -> canStudy() }.first { it }
            val revision = runCatching { app.assets.open("forge-orders/revision").bufferedReader().use { it.readText().trim() } }
                .getOrNull() ?: return@launch
            fragments.refresh(app.filesDir, revision, ::canStudy)
            questions.refresh(app.filesDir, ::canStudy)
            if (!canStudy()) return@launch
            val home = runCatching { app.filesDir.canonicalFile }.getOrNull() ?: return@launch
            val research = File(home, ForgeLayout.ROOT)
            LessonBook.research(research, revision, ::canStudy)?.let { if (canStudy()) SequenceReview.install(it) }
        }
        val forge = ForgeTask(processScope, watchdog, safeToWork = {
            !EmergencyStop.isActive() && watchdog.zoneObservation().powerLastAtMs != null &&
                watchdog.longRunBlockReason() == null
        }, asset = { name ->
            app.assets.open("forge-orders/$name").use { it.readBytes().decodeToString(throwOnInvalidSequence = true) }
        }, graph = {
            check(canStudy()) { "Нет допуска устройства к чтению графа" }
            app.assets.open(GraphSnapshot.GRAPH_ASSET).use(GraphSnapshot::read).also {
                check(canStudy()) { "Допуск отозван при чтении графа" }
            }
        }, fragments = { fragments.entries }, probeOrder = { questions.order },
            estimate = forgeWiring::estimate) { request, cooled, observe ->
            val result = forgeWiring.runArchived(app.filesDir, request, cooled, observe)
            if (result.stop == null && canStudy() &&
                (request.question?.hit != null || request.stageRepair?.boards != null)) {
                withContext(Dispatchers.IO) { questions.refresh(app.filesDir, ::canStudy) }
            }
            if (request.localFirst && request.stages == null && result.stop == null && canStudy()) {
                withContext(Dispatchers.IO) {
                    request.intake.orderSha?.let { fragments.refresh(app.filesDir, it, ::canStudy) }
                }
            }
            result
        }
        processScope.launch {
            EmergencyStop.active.collect { if (it) forge.stop() }
        }
        // «Дом» (safety.HomeEvents): выход из нормы и обрыв сторожем пишутся на
        // диск, чтобы после перезапуска их можно было посмотреть в приборе.
        val home = HomeEventStore(app)
        processScope.launch {
            combine(watchdog.zone, watchdog.power) { zone, power -> zone to power }
                .collect { (zone, power) ->
                    if (power.charging || !power.percentKnown) powerBreaks.incrementAndGet()
                    home.onZone(zone, power, System.currentTimeMillis())
                    tasks.recover()
                }
        }
        llmEngine.onWatchdogCut = { byHeat, cut ->
            home.onCut(byHeat, System.currentTimeMillis(), cut)
            tasks.watchdogCut()
        }
        return Held(
            // Ключ владельца из канала — память получает его здесь, а не читает
            // настройки канала сама: слой памяти не знает о канале, но обязан
            // знать, чьи слова из канала — слова владельца (отметка «это я»).
            mediator = TrustedMediator(app) { ChatPrefs.owner(app)?.key?.id },
            watchdog = watchdog,
            llmEngine = llmEngine,
            turns = turns,
            search = search,
            tasks = tasks,
            forge = forge,
            project = project,
        )
    }
}
