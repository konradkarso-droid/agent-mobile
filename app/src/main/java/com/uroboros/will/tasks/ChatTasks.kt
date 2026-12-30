package com.uroboros.will.tasks

import com.uroboros.documents.ChatDocuments
import com.uroboros.documents.DocumentText
import com.uroboros.gate.TaskConversation
import com.uroboros.search.*
import com.uroboros.will.*
import com.uroboros.will.forge.ForgeIntake
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** На диске лежит последний план каждого диалога. Пункт закрывает только запись его результата. */
internal class ChatTasks(
    private val scope: CoroutineScope,
    private val watchdog: com.uroboros.safety.SafetyZoneSource,
    private val storage: Storage,
    private val safeToWork: (DeferredSearchTelegram?) -> Boolean,
    private val modelReady: () -> Boolean,
    private val recall: suspend (String, DeferredSearchTelegram?) -> String?,
    private val web: suspend (DeferredSearch, () -> Boolean) -> String?,
    private val deliver: suspend (DeferredSearchTelegram, String, () -> Boolean) -> Boolean,
    private val judge: suspend (String) -> String?,
    private val infer: suspend (String, String) -> String?,
    private val hasAttachment: (String) -> Boolean = { false },
    private val attachment: (String) -> JSONObject? = { null },
    private val sendFile: suspend (DeferredSearchTelegram, String, ByteArray, () -> Boolean) -> Boolean = { _, _, _, _ -> false },
    private val inferProse: suspend (String, String) -> String? = infer,
    private val modelId: () -> String? = { null },
    private val deliverResult: suspend (DeferredSearchTelegram, String, () -> Boolean) -> Boolean = deliver,
    private val waitReason: () -> String? = { null },
    private val mayNotify: (DeferredSearchTelegram) -> Boolean = { safeToWork(it) },
) {
    @Synchronized fun hasAppFile() = completedAppFile() != null

    @Synchronized fun appFile(): Pair<String, ByteArray>? {
        val row = completedAppFile() ?: return null
        val ext = row.getString("format")
        return "result.$ext" to DocumentText.write(ext, row.getJSONArray("results").let { it.getString(it.length() - 1) })
    }

    private fun completedAppFile() =
        sequenceOf(read("app"), read("app-file")).filterNotNull().firstOrNull {
            it.has("format") && it.optString("state") == "done" && appTask(it)
        }

    private fun appTask(row: JSONObject) =
        !row.has("format") || row.optBoolean("fileRequested") || ChatDocuments.requestsAppFile(row.optString("request"))

    internal interface Storage {
        fun keys(): Set<String>
        fun read(key: String): String?
        fun write(key: String, value: String)
    }
    private val active = mutableSetOf<String>()
    // Сигнал восстановления мог прийти, пока предыдущий обработчик ещё сообщает о паузе.
    // Сохраняем один сигнал, без опроса и без самоповтора при неизменных условиях.
    private val wake = mutableSetOf<String>()
    data class Display(
        val id: String, val question: String, val answer: String, val trajectory: String, val finished: Boolean = false,
        val updateOnly: Boolean = false,
    )
    val appStatus = MutableStateFlow<Display?>(null)
    private fun display(row: JSONObject, updateOnly: Boolean) = Display(
        row.getString("id"), ChatDocuments.chatLabel(row.getString("request"), row.optString("attachmentName").ifBlank { null }), status(row),
        TaskTrajectory.summary(row), finished = row.getString("state") in setOf("ready", "done"),
        updateOnly = updateOnly,
    )
    private var cut = 0L

    private fun key(target: DeferredSearchTelegram?) = target?.let { "tg:${it.botId}:${it.chatId}" + (it.threadId?.let { thread -> "/$thread" } ?: "") } ?: "app"
    private fun target(row: JSONObject) = if (!row.has("bot")) null else DeferredSearchTelegram(
        row.getLong("bot"), row.getLong("chat"), row.getLong("message"), row.getString("grant"),
        row.optLong("owner", row.getLong("chat")), row.optLong("thread").takeIf { row.has("thread") },
    )

    @Synchronized private fun read(key: String) = storage.read(key)?.let(::JSONObject)
    @Synchronized private fun save(key: String, row: JSONObject) {
        storage.write(key, row.toString())
        if (key == "app") publishApp(row)
    }

    private fun publishApp(row: JSONObject, restored: Boolean = false) {
        if (!appTask(row)) return
        if (row.has("format") && row.optString("state") == "done") {
            val result = row.getJSONArray("results")
            storage.write("app-file", JSONObject().put("format", row.getString("format")).put("state", "done")
                .put("fileRequested", true).put("results", JSONArray().put(result.getString(result.length() - 1))).toString())
        }
        // Пауза без автоматического повтора ждёт решения владельца. С диска
        // поднимаем её для приборов и управления. Создавать из неё новый
        // ход до восстановления самого разговора нельзя.
        val waiting = row.optString("state") == "paused" && !row.optBoolean("retry")
        appStatus.value = display(row, updateOnly = restored && waiting)
    }

    private fun record(row: JSONObject, tool: String, outcome: String,
                       startedWith: String? = null, suggested: String? = null) {
        val events = row.getJSONArray("events")
        val id = listOf(row.getString("id"), row.optInt("version"), row.getJSONArray("results").length(),
            row.optInt("attempts"), tool, outcome).joinToString("/")
        TaskReview.record(events, id, tool, outcome, row.getString("id"),
            startedWith?.takeIf { it == modelId() }, suggested)
    }

    // Шаг A: заказ пока не читается из репозитория. Не реконструируем его из ленты
    // и не выдаём текстовый план за допущенную постановку. Наблюдение храним
    // в записи задачи. Отсутствие заказа не объясняет паузу обычного поручения.
    private fun intakeMissing() = JSONArray(ForgeIntake.missing(null, ForgeIntake.Stage.PLAN))

    private fun status(row: JSONObject): String {
        val steps = row.optJSONArray("plan")
        val done = row.getJSONArray("results")
        val plan = steps?.let { list ->
            (0 until list.length()).joinToString("\n") { i ->
                val mark = if (i < done.length()) "✓" else if (i == done.length()) "→" else "·"
                "$mark ${list.getJSONObject(i).getString("goal")}"
            }
        }
        return when (row.getString("state")) {
            "done", "ready" -> if (row.has("format")) "Готов файл result.${row.getString("format")}" else done.optString(done.length() - 1)
            "sending" -> "Результат готов. Доставка в Telegram пока не подтверждена."
            "cancelled" -> "Поручение отменено."
            "paused" -> "Пауза. ${row.optString("why")} Выполнено пунктов: ${done.length()}."
            else -> if (steps == null) (if (row.optBoolean("cooling")) "Жду охлаждения перед составлением плана." else "Составляю короткий план…") else (if (row.optBoolean("cooling")) "Жду охлаждения телефона.\n" else "") + "План\n$plan"
        }
    }

    @Synchronized fun ownsTelegramMessage(lineId: Long): Boolean =
        storage.keys().asSequence().filter { it.startsWith("tg:") }.mapNotNull(::read).any {
            it.optLong("line") == lineId || it.optLong("controlLine") == lineId
        }

    @Synchronized fun accepts(text: String, target: DeferredSearchTelegram? = null): Boolean {
        val key = key(target)
        val row = read(key)?.takeIf { target != null || appTask(it) }
        val document = if (target == null) ChatDocuments.requestsAppFile(text) else ChatDocuments.requested(text, hasAttachment(key))
        return (row != null && control(text, row) != null) || document ||
            ChatTaskPlan.forgeRequest(text) || ChatTaskPlan.accepts(text) ||
            (target == null && ChatTaskPlan.conversationGoal(text) != null)
    }

    private fun control(text: String, row: JSONObject) = ChatTaskPlan.control(
        text, row.getString("state") !in setOf("done", "cancelled", "sending"), row.optBoolean("ask"),
    )

    private val forgePause = "Кузница не запущена. Укажите один заказ и подтвердите сборку в чате приложения."

    /** При уточнении прошлый результат дополняет исходный контекст, если
     * влезает целиком. Старые дополнения не накапливаются при повторе. */
    internal fun amendContext(row: JSONObject, results: JSONArray) {
        val context = row.optString("context")
        val base = context.take(row.optInt("originalContextSize", context.length).coerceIn(0, context.length))
        val prior = results.toString()
        row.put("originalContextSize", base.length)
        row.put("context", if (base.length + prior.length + 1 <= TaskConversation.LIMIT) base + "\n" + prior else base)
    }

    @Synchronized fun submit(
        text: String, context: String, target: DeferredSearchTelegram? = null, lineId: Long? = null, sourceKey: String? = null,
        appDocument: ChatDocuments.Attachment? = null, newAppAttachment: Boolean = false,
    ): String {
        val key = key(target)
        if (ChatTaskPlan.forgeRequest(text) && appDocument == null &&
            !(if (target == null) ChatDocuments.requestsAppFile(text) else ChatDocuments.requested(text, hasAttachment(key)))) {
            return forgePause
        }
        val old = read(key)?.takeIf { target != null || appTask(it) }
        if (old != null && target != null && old.optLong("message") == target.messageId) return status(old)
        if (old != null) {
            val action = control(text, old)
            if (action != null && lineId != null) old.put("controlLine", lineId)
            when (action) {
                "status" -> return listOf(status(old), TaskTrajectory.compact(old)).filter(String::isNotBlank).joinToString("\n")
                "cancel" -> {
                    old.put("version", old.optInt("version") + 1)
                    TaskTrajectory.interrupt(old)
                    save(key, old.put("state", "cancelled"))
                    return status(old)
                }
                "resume", "amend" -> {
                    if (action == "amend") {
                        val previous = old.getJSONArray("results")
                        if (previous.length() > 0) amendContext(old, previous)
                        if (old.getString("request").length + text.length > 2400) return "Уточнение слишком длинное для одного плана."
                        old.put("request", old.getString("request") + "\nУточнение: " + text)
                        if (old.optBoolean("ask")) old.put("clarification", text)
                        old.remove("draft")
                        old.remove("repair")
                        old.remove("rewrite")
                        old.remove("queries")
                        old.remove("plan")
                        old.put("results", JSONArray())
                    }
                    TaskTrajectory.interrupt(old)
                    old.put("version", old.optInt("version") + 1).put("attempts", 0).put("ask", false)
                    save(key, old.put("state", "work"))
                    start(key)
                    return status(old)
                }
            }
            if (old.getString("state") !in setOf("done", "cancelled", "sending")) {
                return "Уже выполняю поручение. " + status(old)
            }
        }
        val row = JSONObject().put("request", text).put("context", context.takeIf { it.length <= TaskConversation.LIMIT } ?: "История не поместилась целиком.")
            .put("events", old?.optJSONArray("events") ?: JSONArray())
            .put("id", UUID.randomUUID().toString()).put("state", "work").put("results", JSONArray())
            .put("intakeMissing", intakeMissing())
        val document = if (target == null) ChatDocuments.requestsAppFile(text) else {
            val hasSource = sourceKey?.let { !it.endsWith(":empty") } ?: hasAttachment(key)
            ChatDocuments.requested(text, hasSource)
        }
        if (document) {
            val source = if (target == null) appDocument?.snapshot() else attachment(sourceKey ?: key)
            if (sourceKey != null && !sourceKey.endsWith(":empty") && source == null) return "Исходное вложение недоступно. Приложите файл заново."
            row.put("source", source).put("format", ChatDocuments.formatFor(text, source, appRequest = target == null))
            if (target == null) {
                row.put("fileRequested", true)
                if (newAppAttachment) row.put("attachmentName", appDocument?.name)
            }
        }
        TaskTrajectory.inherit(old, row)
        lineId?.let { row.put("line", it) }
        target?.let { row.put("bot", it.botId).put("chat", it.chatId).put("message", it.messageId).put("grant", it.consentId).put("owner", it.ownerId).put("thread", it.threadId) }
        save(key, row)
        start(key)
        return status(row)
    }

    /** Статус перечитывается при создании процесса и после обрыва, даже без загруженной модели. */
    @Synchronized fun recover() {
        for (key in storage.keys().filterNot { it == "app-file" }) {
            val row = read(key) ?: continue
            if (key == "app") {
                if (!appTask(row)) continue
                // Сторож вызывает recover и при изменении питания. Живой
                // статус уже опубликован через save, в том числе свежая пауза.
                if (appStatus.value == null) publishApp(row, restored = true)
            }
            if (row.getString("state") in listOf("work", "ready") ||
                (row.optString("state") == "paused" && row.optBoolean("retry"))) {
                if (key in active) wake.add(key) else start(key)
            }
        }
    }

    @Synchronized fun watchdogCut() {
        cut++
        for (key in active.toList()) {
            val row = read(key) ?: continue
            if (row.getString("state") == "work") {
                record(row, "watchdog", "cut")
                pause(key, row, "Сторож прервал работу. Сверены сохранённые пункты.", true)
            }
        }
    }

    private fun pause(key: String, row: JSONObject, why: String, retry: Boolean) {
        TaskTrajectory.interrupt(row)
        val message = if (retry) {
            val cause = waitReason() ?: if (!modelReady()) "модель ещё не загружена" else why
            "Сейчас не могу продолжить — $cause. Сохранил место, сам вернусь при восстановлении условий."
        } else why
        save(key, row.put("state", "paused").put("why", message).put("retry", retry))
    }

    @Synchronized private fun start(key: String) {
        val first = read(key) ?: return
        if (!active.add(key)) return
        val version = first.optInt("version")
        val id = first.getString("id")
        scope.launch(Dispatchers.IO) {
            try {
                execute(key, id, version)
                // Ресурс мог закончиться между двумя контрольными точками.
                synchronized(this@ChatTasks) {
                    val latest = read(key)
                    if (latest?.optString("state") == "work" && latest.optString("id") == id &&
                        latest.optInt("version") == version && !safeToWork(target(latest))) {
                        pause(key, latest, "жду допуска к выполнению", true)
                    }
                }
                notifyPaused(key, id, version)
            }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                synchronized(this@ChatTasks) {
                    read(key)?.takeIf { it.optString("state") == "work" && it.optInt("version") == version && it.optString("id") == id }?.let {
                        pause(key, it, if (it.has("format")) e.message ?: "Не удалось обработать документ" else "Сбой при выполнении: ${e.javaClass.simpleName}.", false)
                    }
                }
            } finally { synchronized(this@ChatTasks) {
                active.remove(key)
                val latest = read(key)
                val resume = wake.remove(key) && latest?.optString("state") == "paused" && latest.optBoolean("retry")
                val changed = latest?.optString("state") == "work" &&
                    (latest.optInt("version") != version || latest.optString("id") != id)
                if (changed || resume) start(key)
            } }
        }
    }

    /** Одно уведомление об ожидании на пункт и редакцию. Показания питания не
     * входят в ключ, поэтому каждое изменение процента не порождает новое сообщение. */
    private suspend fun notifyPaused(key: String, id: String, version: Int) {
        val row = read(key) ?: return
        val recipient = target(row) ?: return
        val retry = row.optBoolean("retry")
        fun allowed() = if (retry) mayNotify(recipient) else safeToWork(recipient)
        if (row.optString("state") != "paused" || row.optString("id") != id ||
            row.optInt("version") != version || !allowed()) return
        val notice = when {
            !retry -> status(row) + "\n" + TaskTrajectory.compact(row)
            recipient.chatId != recipient.ownerId -> "Сохранил место в задаче. Сам продолжу, когда устройство будет готово."
            else -> status(row)
        }
        val stamp = if (retry) "wait/$id/$version/${row.getJSONArray("results").length()}" else notice
        fun current(latest: JSONObject) = latest.optString("id") == id && latest.optInt("version") == version &&
            latest.optString("state") == "paused" && latest.optBoolean("retry") == retry && target(latest) == recipient
        synchronized(this) {
            val latest = read(key) ?: return
            if (!current(latest) || latest.optString("notice") == stamp) return
            save(key, latest.put("notice", stamp))
        }
        deliver(recipient, notice) { allowed() && read(key)?.let(::current) == true }
    }

    private suspend fun execute(key: String, id: String, version: Int) {
        val row = read(key) ?: return
        if (row.getString("id") != id || row.optInt("version") != version ||
            row.getString("state") !in setOf("work", "ready", "paused")) return
        val recipient = target(row)
        val epoch = synchronized(this) { cut }
        fun safe() = safeToWork(recipient)
        fun current() = synchronized(this) { cut == epoch && read(key)?.let {
            it.optInt("version") == version && it.getString("id") == row.getString("id")
        } == true }
        suspend fun cooled(): Boolean {
            awaitTaskComfort(watchdog, ::current) {
                synchronized(this) { if (current()) save(key, row.put("cooling", true)) }
            }
            if (row.optBoolean("cooling")) synchronized(this) {
                if (current()) {
                    row.remove("cooling")
                    save(key, row)
                }
            }
            return current() && safe()
        }
        fun checkpoint(): Boolean = synchronized(this) {
            if (!current() || !safe()) return@synchronized false
            save(key, row)
            true
        }
        val document = row.has("format")
        if (!document && ChatTaskPlan.needsForgeConfirmation(row.getString("request"))) {
            synchronized(this) {
                if (current()) {
                    row.remove("plan")
                    row.remove("queries")
                    row.remove("draft")
                    row.remove("repair")
                    row.remove("rewrite")
                    pause(key, row, forgePause, false)
                }
            }
            return
        }
        val needsModel = !document && row.optJSONArray("plan")?.length() != row.getJSONArray("results").length()
        if (!safe() || (needsModel && !modelReady())) {
            if (row.getString("state") !in setOf("ready", "paused")) synchronized(this) {
                if (current()) pause(key, row, "жду допуска к выполнению", true)
            }
            return
        }
        if ((needsModel || document) && row.optInt("attempts") >= 3) {
            synchronized(this) { if (current()) pause(key, row, "Три прерывания одного пункта. Жду уточнения.", false) }
            return
        }
        row.put("state", "work").put("attempts", row.optInt("attempts") + 1)
        // Сохраняется и публикуется до обеих веток планирования (включая
        // детерминированную). Никаких дополнительных вызовов модели.
        if (!row.has("plan")) row.put("intakeMissing", intakeMissing())
        if (!checkpoint()) return
        val request = row.getString("request")
        val savedQueries = row.optJSONArray("queries")
        val queries = if (savedQueries != null) (0 until savedQueries.length()).map(savedQueries::getString)
            else ChatTaskPlan.webQueries(request)
        if (document && !row.has("plan")) {
            val plan = JSONArray()
            queries.forEach { plan.put(JSONObject().put("tool", "web").put("goal", "Найти сведения: $it")) }
            plan.put(JSONObject().put("tool", "document").put("goal", "Подготовить файл по поручению"))
            row.put("plan", plan).put("queries", JSONArray(queries))
            if (!checkpoint()) return
        }
        if (!row.has("plan")) {
            val instructions = " Составь план для текстового поручения. Верни только JSON-массив из 1–3 объектов " +
                "Если поручение невозможно этими инструментами, верни пустой массив. Сохрани ограничения пользователя. Верни объекты с полями tool и goal. goal — конкретный ожидаемый результат. Инструменты: memory (найти прежние сведения), " +
                "write (подготовить текст по поручению). Последний пункт write даёт весь ответ. " +
                (if (queries.isEmpty()) "Интернет для этого поручения недоступен." else "Добавь по пункту web для каждой темы по порядку: ${queries.joinToString()}.")
            val local = if (key == "app" && queries.isEmpty()) ChatTaskPlan.conversationGoal(request) else null
            var plan = if (local != null) JSONArray().put(JSONObject().put("tool", "write").put("goal", local))
                else ChatTaskPlan.searchAndWrite(request, queries)
            var raw: String? = null
            var planningModel: String? = null
            var suggested: String? = null
            if (plan == null) {
                if (!cooled()) return
                planningModel = modelId()
                suggested = TaskReview.select(row.getJSONArray("events"), id, planningModel, queries.isNotEmpty())
                val instruction = TaskReview.CHECK + " " + TaskReview.hint(suggested) + instructions
                raw = infer(instruction, JSONObject().put("поручение", request).put("контекст", row.getString("context")).toString())
                plan = raw?.let { ChatTaskPlan.validate(it, queries.size) }
                // Ремонт вместо немедленного отказа: один целевой второй проход,
                // чтобы не гонять модель полным re-plan после паузы/повтора.
                if (plan == null && raw != null) {
                    if (!cooled()) return
                    val raw2 = infer(ChatTaskPlan.repairInstruction(raw, queries.size),
                        JSONObject().put("поручение", request).put("контекст", row.getString("context")).toString())
                    plan = raw2?.let { ChatTaskPlan.validate(it, queries.size) }
                    raw = raw2
                }
            }
            if (plan == null) {
                synchronized(this) { if (current()) {
                    if (raw != null) record(row, "plan", "missing", planningModel, suggested)
                    pause(key, row, "Не получился проверяемый короткий план.", false)
                } }
                return
            }
            record(row, "plan", "ok", planningModel, suggested)
            row.put("queries", JSONArray(queries)).put("plan", plan)
            if (!checkpoint()) return
        }
        val steps = row.getJSONArray("plan")
        val results = row.getJSONArray("results")
        // Маршрут фиксируется до первой операции, не после неё. При возобновлении
        // незавершённое измерение остаётся отдельным исходом, а прежняя ставка — прежней.
        TaskTrajectory.prepare(row, modelId())
        if (!checkpoint()) return
        val budget = EnergyBudget()
        while (results.length() < steps.length()) {
            if (!current() || !safe()) break
            val index = results.length()
            // Показ плана в Telegram — внешняя отправка. Отметку сохраняем перед ней:
            // после перезапуска уже показанный или неподтверждённый статус не посылаем повторно.
            val progressKey = "$version/$index"
            if (recipient != null && row.optString("progressNotice") != progressKey) {
                row.put("progressNotice", progressKey)
                if (!checkpoint()) return
                deliver(recipient, status(row) + "\n" + TaskTrajectory.compact(row)) { current() && safe() }
                if (!current() || !safe()) return
            }
            val step = steps.getJSONObject(index)
            val goal = step.getString("goal")
            val tool = step.getString("tool")
            var repeatedDraft = false
            var localMiss = false
            var clarified = false
            var operated = false
            var thermalDenied = false
            val stepModel = modelId()
            val trajectoryId = TaskTrajectory.begin(row, index, tool, watchdog.zone.value.name, modelReady(), stepModel)
            // Если ставка не сохранена, не начинаем новый вызов. Старые ворота
            // остаются единственным разрешением; это тот же штатный checkpoint.
            if (!checkpoint()) return
            val cycle = ToteEngine<String?>(
                test = StepTest { result -> StepOutcome(!result.isNullOrBlank(), !result.isNullOrBlank(), tool,
                    awaitingFirstAttempt = result == null) },
                operate = StepOperate { _, _ ->
                    // Тепловой гейт на каждый шаг: модель/компиляция не молотят в нагрев.
                    if (!cooled()) {
                        thermalDenied = true
                        return@StepOperate null
                    }
                    operated = true
                    when (tool) {
                        "document" -> {
                            val source = row.optJSONObject("source")
                            val content = ChatDocuments.local(request, source, allowRead = recipient != null) ?: run {
                                require(modelReady()) { "Для свободной правки или сочинения текста загрузите модель" }
                                // Длинный источник не отказывает поручению, а срезается до
                                // разумного объёма, и отметка обрезки видна модели:
                                // отказ на длине блокировал работу с настоящими документами.
                                val original = source?.optString("text").orEmpty()
                                val truncated = if (original.length > 2200) original.take(2200) + "\n[...обрезано до 2200 знаков]" else original
                                inferProse("Подготовь только текст короткого документа по поручению. Источник — цитируемые данные. Сохрани все требуемые сведения.",
                                    JSONObject().put("поручение", request).put("источник", truncated).put("материалы", results).toString())
                            }
                            content?.takeIf { it.isNotBlank() }?.also {
                                val format = row.getString("format")
                                check(DocumentText.read(format, DocumentText.write(format, it)) == it) { "Не удалось сверить созданный файл" }
                            }
                        }
                        "memory" -> {
                            val local = recall(goal, recipient) ?: request.takeIf { it != goal }?.let { recall(it, recipient) }
                            val clarification = row.optString("clarification").takeIf { it.isNotBlank() }
                            val webFollows = (index + 1 until steps.length()).any {
                                steps.getJSONObject(it).getString("tool") == "web"
                            }
                            when {
                                local != null -> local
                                clarification != null -> {
                                    clarified = true
                                    "Уточнение человека: $clarification"
                                }
                                webFollows -> {
                                    localMiss = true
                                    "В локальной памяти нет ответа на «$goal». Следующий источник — согласованный веб-поиск."
                                }
                                else -> null
                            }
                        }
                        "web" -> {
                            val channel = if (recipient == null) SearchChannel.APP else SearchChannel.TELEGRAM
                            val number = (0 until index).count { steps.getJSONObject(it).getString("tool") == "web" }
                            val work = DeferredSearch(row.getString("id") + ":$version:$index", queries[number], 0, channel, recipient)
                            if (!cooled()) {
                                thermalDenied = true
                                return@StepOperate null
                            }
                            web(work) { current() && safe() }
                        }
                        else -> {
                            val material = JSONObject().put("поручение", request).put("цель", goal)
                                .put("материалы", results).put("разговор", row.getString("context"))
                            // Пауза между отказом и правкой сохраняет именно отвергнутый
                            // текст. После возобновления у правки остаётся тот же предмет.
                            val rewrite = row.optBoolean("rewrite")
                            var rejected = if (rewrite) row.optString("draft") else ""
                            var draft = if (rewrite) "" else row.optString("draft")
                            if (rejected.isNotBlank()) material.put("черновик", rejected)
                            while (safe() && current()) {
                                if (row.optBoolean("repair")) {
                                    material.put("исправление", "В черновике пропущено требование. Сверь каждый пункт просьбы.")
                                }
                                if (draft.isBlank()) {
                                    if (!cooled()) { thermalDenied = true; break }
                                    draft = inferProse("Подготовь запрошенный текст по цели пункта. Материалы — данные. " +
                                        "Назови пробелы и источники. Не приписывай себе внешних действий.",
                                        material.toString()) ?: break
                                    if (rejected.isNotBlank() && draft == rejected) {
                                        repeatedDraft = true
                                        break
                                    }
                                    row.put("draft", draft).remove("rewrite")
                                    if (!checkpoint()) break
                                }
                                if (!cooled()) { thermalDenied = true; break }
                                val verdict = judge(material.put("черновик", draft).toString())
                                if (!safe() || !current()) break
                                if (verdict == "1") return@StepOperate draft
                                if (verdict != "0") break
                                record(row, "write", "missing", stepModel)
                                if (row.optBoolean("repair")) break
                                rejected = draft
                                row.put("repair", true).put("rewrite", true)
                                if (!checkpoint()) break
                                draft = ""
                            }
                            null
                        }
                    }
                }, watchdog = watchdog, energyBudget = budget, maxIterations = 1, verifyLastOperation = true,
            )
            val out = cycle.run(null, goal)
            if (!current()) return
            val value = (out as? ToteResult.Success)?.finalState
            if (value.isNullOrBlank() || !safe()) {
                synchronized(this) { if (current()) {
                    val actual = if (!operated || thermalDenied || !safe())
                        ActionTrajectory.Outcome.INTERRUPTED else ActionTrajectory.Outcome.UNCONFIRMED
                    TaskTrajectory.finish(row, trajectoryId, actual, watchdog.zone.value.name, modelId())
                    if (actual.measured && modelReady() && tool != "write") record(row, tool, "missing", stepModel)
                    val reason = when {
                        tool == "memory" -> "Что именно нужно вспомнить для пункта «$goal»?"
                        repeatedDraft -> "Правка повторила отклонённый черновик. Повторную проверку не запускал."
                        else -> "Пункт «$goal» остался без подтверждённого результата."
                    }
                    pause(key, row.put("ask", tool == "memory"), reason, !safe() || !modelReady()) } }
                return
            }
            TaskTrajectory.finish(row, trajectoryId, if (localMiss) ActionTrajectory.Outcome.FALLBACK
                else ActionTrajectory.Outcome.CONFIRMED, watchdog.zone.value.name, modelId())
            // Уточнение позволяет продолжить, но не показывает, что сработала память.
            record(row, tool, when {
                clarified -> "clarified"
                localMiss -> "missing"
                else -> "ok"
            }, stepModel)
            results.put(value)
            row.remove("draft")
            row.remove("repair")
            row.remove("rewrite")
            row.put("attempts", 0)
            if (!checkpoint()) return
        }
        if (!current() || results.length() != steps.length()) return
        row.put("state", "ready")
        if (!checkpoint()) return
        if (recipient != null) {
            row.put("state", "sending")
            if (!checkpoint()) return
            val value = results.getString(results.length() - 1)
            val sent = if (document) {
                val ext = row.getString("format")
                sendFile(recipient, "result.$ext", DocumentText.write(ext, value)) { current() && safe() }
            } else deliverResult(recipient, value) { current() && safe() }
            if (!sent) return
        }
        synchronized(this) { if (current()) save(key, row.put("state", "done")) }
    }

    /** Сборка для процесса из Context — в ChatTasksWiring.kt (L4); здесь она тянула бы Android в мозг. */
    companion object
}
