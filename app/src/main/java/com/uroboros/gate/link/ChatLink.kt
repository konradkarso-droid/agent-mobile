package com.uroboros.gate.link

import com.uroboros.llm.LlmEngine
import android.content.Context
import android.net.Uri
import android.os.PowerManager
import android.os.SystemClock
import com.dark.gguf_lib.models.GenerationEvent
import com.uroboros.AgentService
import com.uroboros.ModelPrefs
import com.uroboros.ProcessObjects
import com.uroboros.audio.AudioGate
import com.uroboros.audio.Heard as AudioHeard
import com.uroboros.documents.ChatDocumentStore
import com.uroboros.documents.ChatDocuments
import com.uroboros.audio.android.AgentVoice
import com.uroboros.audio.android.MicRecorder
import com.uroboros.audio.Ogg
import com.uroboros.audio.OpusEncoder
import com.uroboros.audio.Resample
import com.uroboros.audio.Speech
import com.uroboros.audio.android.OpusMediaCodecEncoder
import com.uroboros.gate.ChatFeed
import com.uroboros.gate.GroupSpeakers
import com.uroboros.gate.DialogueProgress
import com.uroboros.memory.nav.ChoiceTrace
import com.uroboros.gate.CrossChannel
import com.uroboros.gate.ChatOwnSpeech
import com.uroboros.gate.ChatPortrait
import com.uroboros.gate.ChatPromises
import com.uroboros.gate.ChatQuiet
import com.uroboros.gate.ChatRecall
import com.uroboros.gate.ChatAddress
import com.uroboros.gate.ChatPrivacy
import com.uroboros.gate.DialogueChoice
import com.uroboros.gate.SpeechMonitor
import com.uroboros.gate.ChatReply
import com.uroboros.gate.GroupDiscussion
import com.uroboros.gate.GroupRoute
import com.uroboros.gate.OwnerFirst
import com.uroboros.gate.ChatRevive
import com.uroboros.gate.ChatThread
import com.uroboros.gate.TaskConversation
import com.uroboros.gate.ChatTurnMeter
import com.uroboros.gate.GateBotApi
import com.uroboros.gate.GateTelegram
import com.uroboros.gate.TgWords
import com.uroboros.llm.AnswerLadder
import com.uroboros.llm.ChatDatabase
import com.uroboros.llm.ChatLine
import com.uroboros.llm.EvalCores
import com.uroboros.llm.ConversationJournal
import com.uroboros.llm.ReplyBudget
import com.uroboros.llm.EchoCheck
import com.uroboros.llm.ForeignSelf
import com.uroboros.llm.GenerationEnd
import com.uroboros.llm.Glance
import com.uroboros.llm.BuildSelfDescription
import com.uroboros.llm.GlanceDesk
import com.uroboros.llm.Silence
import com.uroboros.llm.WordDamageHolder
import com.uroboros.memory.ActionProvenance
import com.uroboros.memory.ActionRequest
import com.uroboros.memory.ActionType
import com.uroboros.memory.ConfidenceLevel
import com.uroboros.memory.DolmenCircle
import com.uroboros.memory.EmergencyStop
import com.uroboros.memory.GateResult
import com.uroboros.memory.GatedAction
import com.uroboros.memory.evaluate
import com.uroboros.memory.desk.Promises
import com.uroboros.memory.dream.CuriosityAsk
import com.uroboros.memory.dream.CuriosityFollowUp
import com.uroboros.memory.dream.CuriosityFollowUpStore
import com.uroboros.memory.dream.Gaps
import com.uroboros.memory.dream.DreamTopic
import com.uroboros.memory.dream.SelfClaim
import com.uroboros.memory.dream.SelfClaimReader
import com.uroboros.memory.dream.checker
import com.uroboros.memory.dream.FactsReader
import com.uroboros.memory.Heard
import com.uroboros.memory.MemoryDatabase
import com.uroboros.memory.ProvenanceLabels
import com.uroboros.memory.RecallLines
import com.uroboros.memory.RetrievalPurpose
import com.uroboros.memory.SourceKind
import com.uroboros.memory.nav.AddressSorter
import com.uroboros.memory.nav.Coordinates
import com.uroboros.memory.nav.LemmaDictionary
import com.uroboros.memory.nav.LemmaHolder
import com.uroboros.memory.nav.MeaningHolder
import com.uroboros.memory.nav.NameClaim
import com.uroboros.memory.nav.OwnSpeech
import com.uroboros.memory.nav.PersonKey
import com.uroboros.memory.nav.Place
import com.uroboros.memory.nav.Portrait
import com.uroboros.memory.nav.RecallRequest
import com.uroboros.memory.nav.RetellHolder
import com.uroboros.safety.BodyLine
import com.uroboros.search.CrawlSources
import com.uroboros.search.DeferredSearchTelegram
import com.uroboros.search.LinkOrigin
import com.uroboros.search.SearchCommand
import com.uroboros.project.ProjectInquiry
import com.uroboros.project.ProbeClient
import com.uroboros.will.forge.ProbePlan
import com.uroboros.search.GitHubTarget
import com.uroboros.search.LinkAdmission
import com.uroboros.search.SearchIntent
import com.uroboros.search.SearchReply
import com.uroboros.llm.resultPreview
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Слова в телеграме: обычные сообщения людей и ботов боту агента — лента
 * чата, кольцо обращения, память, ответ. Живёт в службе агента рядом с
 * каналом врат ([GateLink]): тот опрашивает и шлёт, этот решает, что делать
 * со словами.
 *
 * ПУТЬ СООБЩЕНИЯ ([heard]): слова ([TgWords]) → «сообщение прямо перед этим»
 * из ленты чата → кольцо ([AddressSorter.sort]) → строка ленты чата
 * ([ChatDatabase]) → память, если велит кольцо (AddressSorter.memory) → в
 * очередь ответа, если кольцо велит ответить или переспросить.
 *
 * ПАМЯТЬ — общая, через дверь записи (TrustedMediator.saveEvent) со словом
 * канала: кто сказал, где, в каком чате, кольцо (memory.Heard). Чужие слова —
 * «Подпись: текст» ([TgWords.memoryText]): отбор, портрет и судья читают их
 * чужой речью, как реплики других, переданные владельцем. Слова владельца,
 * отмеченного «это я» ([ChatPrefs.owner]), — без подписи: они его. Адрес
 * присланой ссылки репликой в память не ложится (LinkFollow.withoutLinks):
 * вырезается до записи — иначе суд памяти разбирал бы адрес как слова
 * человека, а не адрес.
 *
 * ОТВЕТ ([work]) — по одному, в очереди, под замком хода
 * (ConversationTurns.aside), с решением [ChatReply.decide] до хода и
 * повторной проверкой после замка. Модель читает стену, ленту чата окном
 * скачками ([ChatFeed.window]), нить — выжимку того, что окна не видно
 * ([ChatThread]), — и записи памяти, дозволенные этому чату: владельцу в
 * личке — вся память тем же отбором, что на экране, остальным — только своё
 * (граница и её цена — у [ChatRecall]). Ответ идёт той же
 * лестницей, что на экране (AnswerLadder): взгляд на приборы (доска этого
 * чата, GlanceDesk; на слово о приборах в вопросе доску показывает код —
 * Glance.asksInstruments), перехват повтора, зеркала и порчи. Ушло — только через ворота
 * действий с согласием владельца, без срока ([ChatPrefs.consent]); каждое
 * отправленное — в журнале действий.
 *
 * СУД И НОЧЬ. Пока в телеграме идёт разговор, сами они не начинаются
 * (gate.ChatQuiet). Начатые самим агентом — уступают: сообщение, на которое
 * агент ответит, обрывает их так же, как реплика на экране ([heard]), и ответ
 * ждёт, пока они отпустят модель ([awaitYield]).
 *
 * ЧЕГО НЕ УМЕЕТ:
 *  - разбор, начатый кнопкой «Разбор памяти», телеграму не уступает: ответ
 *    молчит со строкой «идёт ночная работа» — кнопку нажал владелец, и обрывать
 *    его работу чужим сообщением нельзя;
 *  - очередь и счёт обращения — в памяти процесса. Ждавшие ответа после комы
 *    подхватываются по ленте чатов и отметкам на диске (ChatRevive) — свежие,
 *    и ответ, на котором служба умерла, только один раз сверх первого; счёт
 *    обращения начинается заново;
 *  - отвечает ровно на то сообщение, что его позвало: несколько подряд — несколько ответов.
 */
object ChatLink {

    /** Компонент для ворот действий и согласия: одно имя в одном месте. */
    const val REQUESTED_BY = "ChatLink: ответ в телеграме"

    /**
     * Объявленные числа, не подобранные: предел ответа; сколько последних строк
     * ленты, всех колец, читать на ход (текущая строка, счёт ответов ботам, фон
     * группы для хвоста нити); сколько читаемых строк — для окна модели (их
     * должно хватать на окно ChatFeed.BUDGET_CHARS и при коротких репликах).
     */
    const val ANSWER_TOKENS = ReplyBudget.TELEGRAM
    private val replyMeter = ReplyBudget.Meter(ANSWER_TOKENS)
    private const val RIBBON_READ = 300
    private const val WINDOW_READ = 400

    /** Между двумя отправками в один чат: правило телеграма — около раза в секунду (помню). */
    private const val SEND_GAP_MS = 1_100L

    /** Срок блокировки сна на ход — страховка, если finally не отработает. Объявленное. */
    private const val WAKE_MS = 10 * 60_000L

    /**
     * Сколько ответ ждёт, пока уступивший суд или шаги ночи отпустят модель:
     * после обрыва служба возвращает дневную загрузку модели. Объявленное число,
     * то же, что у экрана.
     */
    private const val YIELD_WAIT_MS = 5 * 60_000L

    private val _status = MutableStateFlow(listOf("Слова: сообщений не было"))

    /** Строки слов для экрана врат: счёт, согласие, владелец, имена, кольца, ответы. */
    val status: StateFlow<List<String>> get() = _status

    // В ленту попадёт только нейтральная отметка для защиты от повторов.
    // Данные вопроса живут в очереди до ответа и не восстанавливаются.
    private const val PROJECT_REASON = "одноразовый разбор исходника"
    private class ProjectPost(
        val bot: Long, val grant: String, val inquiry: ProjectInquiry? = null,
        val url: String? = null, val question: String = "", val linksGrant: String? = null,
    )

    private class Job(
        val chatId: Long,
        val chat: String,
        val thread: Long?,
        val lineId: Long,
        val messageId: Long,
        val sender: PersonKey,
        val answer: AddressSorter.Answer,
        val senderIsBot: Boolean,
        val atMs: Long,
        val place: Place,
        val chatTitle: String?,
        val tallyKey: String,
        val taskTarget: DeferredSearchTelegram? = null,
        val taskText: String? = null,
        val documentKey: String? = null,
        val voiceInput: Boolean = false,
        val project: ProjectPost? = null,
    )

    private val queue = Channel<Job>(Channel.UNLIMITED)
    private val waiting = ConcurrentHashMap<String, AtomicInteger>()
    private val tallies = ConcurrentHashMap<String, Pair<String, AddressSorter.Tally>>()
    private val answers = ConcurrentHashMap<String, String>()
    private val voiceOutcomes = ConcurrentHashMap<String, String>()
    private val evals = ConcurrentHashMap<String, String>()
    private val threads = ConcurrentHashMap<String, String>()
    private val points = ConcurrentHashMap<String, String>()

    /** Ответов и строк молчания в каждом чате с запуска службы — для строки «Ответ». */
    private val decisions = ConcurrentHashMap<String, IntArray>()

    /** Последняя запись снимка каждого чата перед чужой работой — по отчёту движка, узнаётся на ходе чата. */
    private val saves = ConcurrentHashMap<String, String>()

    /** Строка «Выдумки (чат):» последнего хода каждого чата (dream.SelfClaim.meter). */
    private val claimLines = ConcurrentHashMap<String, String>()

    /** Скорость выдачи прошлого ответа в каждом чате, ток/с, — для доски чата (GlanceDesk). */
    private val speeds = ConcurrentHashMap<String, String>()

    /** Строка «Записи (…)» каждого чата: что память дала последнему ходу и по какой границе (ChatRecall). */
    private val recalls = ConcurrentHashMap<String, String>()

    /** Начало окна прошлого ответа в чате — для «на месте / сдвинулось» на экране врат. */
    private val windowStarts = ConcurrentHashMap<String, Long>()
    private val lastSent = ConcurrentHashMap<Long, Long>()
    private val direct = AtomicInteger(0)
    private val group = AtomicInteger(0)

    /** Ссылки в телеграме с запуска службы — для строки прибора «Ссылки». */
    private val linkOpened = AtomicInteger(0)
    private val linkDenied = AtomicInteger(0)
    private val linkFailed = AtomicInteger(0)

    @Volatile
    private var lastAt: Long? = null

    /** Отметки подхвата после комы (ChatRevive); пишет только очередь ответов. */
    @Volatile
    private var marks: ChatRevive.Marks? = null

    /** Строка подхвата для экрана врат; null — очередь ещё не смотрела. */
    @Volatile
    private var reviveLine: String? = null

    /** Строки ленты, подхваченные после комы: пришедшие ещё и очередью второй раз не отвечаются. */
    private val revived = ConcurrentHashMap.newKeySet<Long>()

    /**
     * Кто я в телеграме (`getMe`). Ставит его открытие канала ([knowMe]), а не
     * первое услышанное сообщение: прибор приватности в группах должен
     * говорить и тогда, когда сообщений нет, — как раз тогда его и смотрят.
     */
    @Volatile
    private var me: GateBotApi.Me? = null

    /** Канал открыт: кто я — для прибора и для чтения слов. Зовёт GateLink после `getMe`. */
    private val connectedBot = MutableStateFlow<Long?>(null)

    fun knowMe(context: Context, me: GateBotApi.Me) {
        connectedBot.value = me.id
        this.me = me
        refresh(context.applicationContext)
    }

    /** Строка прибора приватности в группах; [me] null — канал телеграма ещё не открыт. */
    fun privacyLine(me: GateBotApi.Me?): String = when {
        me == null -> "Приватность в группах: не знаю — канал телеграма не открыт (почему — в строке «Телеграм:»)"
        me.readsAllGroupMessages == true -> "Приватность в группах: выключена — вижу общий разговор"
        me.readsAllGroupMessages == false ->
            "Приватность в группах: включена · в группе с правами администратора вижу и общий разговор"
        else -> "Приватность в группах: телеграм не сказал"
    }

    @Volatile
    private var failedUri: String? = null

    private var worker: kotlinx.coroutines.Job? = null
    @Volatile private var linkScope: CoroutineScope? = null
    private val searchReplies = Semaphore(2)
    private val searchQuotedEntities = setOf("blockquote", "expandable_blockquote", "pre", "code")
    private val seenGroups = linkedMapOf<GroupRoute, String>()
    private val discussion = ConcurrentHashMap<GroupRoute, List<GroupDiscussion.Signal>>()
    @Volatile private var groupNote = "жду новое обсуждение"

    internal fun groupChoices(app: Context): Map<GroupRoute, String> = synchronized(seenGroups) {
        val bot = GateLink.activeBotId()
        (ChatPrefs.selected(app) + seenGroups.keys.filter { it.bot == bot }).distinct().associateWith { r ->
            listOfNotNull(seenGroups[r], "группа ${r.chat}", r.thread?.let { "ветка $it" }, "бот ${r.bot}")
                .joinToString(" · ")
        }
    }

    // getMe сообщает общий режим приватности. Администратор конкретной группы
    // видит обсуждение и при включённом режиме. Основание — реально полученные строки.
    private fun observedGroup(app: Context, m: GateBotApi.Message, bot: GateBotApi.Me, row: Long,
                              general: Boolean) {
        val route = GroupRoute(bot.id, m.chatId, m.threadId.takeIf { m.topicMessage })
        if (!route.valid || m.topicMessage && route.thread == null || m.privateChat ||
            m.chatType !in setOf("group","supergroup")) return
        synchronized(seenGroups) {
            seenGroups[route] = m.chatTitle.orEmpty().filterNot(Char::isISOControl).take(48)
            if (seenGroups.size > 48) seenGroups.remove(seenGroups.keys.first())
        }
        val grant = ChatPrefs.discussion(app, route)
        if (grant != null) ChatPrefs.acknowledge(app, route, m)
        val signal = if (grant != null && general)
            GroupDiscussion.signal(route, m, row, grant.grantedAt, System.currentTimeMillis()) else null
        if (signal == null) {
            discussion.remove(route)
            return
        }
        val prev = discussion[route]?.lastOrNull()
        discussion[route] = listOfNotNull(prev?.takeIf { it.grant == signal.grant }, signal)
        groupNote = "проверяю, осталась ли общая проблема"
    }

    // Короткое наблюдение на обычном пробуждении службы. Не грузит модель,
    // не берёт личные записи и не переносит слова между ветками.
    internal suspend fun discuss(app: Context) {
        if (discussion.isEmpty()) return
        withContext(Dispatchers.IO) {
            for ((r, pair) in discussion.entries.sortedBy { it.value.last().at }) {
                val b = pair.last()
                val now = System.currentTimeMillis()
                val grant = ChatPrefs.discussion(app, r)
                if (grant == null || grant.grantedAt != b.grant || now - b.at > GroupDiscussion.FRESH) {
                    discussion.remove(r, pair)
                    continue
                }
                if (pair.size < 2) continue
                val a = pair.first()
                val why = GroupDiscussion.reason(a, b, now, ChatPrefs.lastQuestion(app, r), ChatPrefs.waitingFor(app, r))
                if (why != null) {
                    groupNote = why
                    continue
                }
                val dao = ChatDatabase.getInstance(app).chatLineDao()
                val chat = GateTelegram.chatKey(r.chat)
                val key = TgWords.chatRefOf(chat, r.thread)
                suspend fun current(): Boolean {
                    if (dao.recent(chat.id, r.thread, 1).firstOrNull()?.id != b.row) return false
                    return discussion[r] == pair && me?.id == r.bot &&
                        ChatPrefs.discussion(app, r)?.grantedAt == b.grant &&
                        System.currentTimeMillis() - a.at in 0..GroupDiscussion.FRESH &&
                        !EmergencyStop.isActive() && com.uroboros.move.MoveState.holdReason(app) == null &&
                        watchdogRefusal(app) == null && !nightRunning() &&
                        (waiting[key]?.get() ?: 0) == 0 &&
                        System.currentTimeMillis() - (lastSent[r.chat] ?: 0L) >= SEND_GAP_MS
                }
                groupNote = sendLock.withLock {
                    if (!current()) return@withLock "ветка изменилась или телефон занят"
                    val verdict = GatedAction.evaluate(app, ActionRequest(
                        type = ActionType.SEND_MESSAGE, requestedBy = r.component, confirmedBy = grant.id,
                        provenance = ActionProvenance.CODE, crossesDeviceBoundary = true, isReversible = false,
                    ), grant)
                    if (verdict.result != GateResult.ALLOW) return@withLock verdict.reason
                    if (!current() || !ChatPrefs.reserveQuestion(app, a, b) || !current())
                        return@withLock "обстановка изменилась, отправка остановлена"
                    discussion.remove(r, pair)
                    val text = b.topic.question
                    val sent = GateLink.sendText(r.chat, text, null, r.thread, disablePreview = true, botId = r.bot)
                    val id = sent.messageId?.takeIf { it > 0 && sent.failure == null }
                        ?: return@withLock "доставка неизвестна, повтор запрещён"
                    val at = System.currentTimeMillis()
                    lastSent[r.chat] = at
                    ChatPrefs.sentQuestion(app, r, id)
                    dao.insert(ChatLine(chat = chat.id, thread = r.thread, messageId = id,
                        sender = GateTelegram.userKey(r.bot).id, name = "агент", signature = "",
                        isBot = true, isAgent = true, text = text, ring = null, replyTo = null,
                        at = at, place = Place.GROUP.name, reason = "вопрос по обсуждению"))
                    "задал вопрос в ${r.chat} · жду прямого ответа"
                }
                break
            }
            refresh(app)
        }
    }

    private val sendLock = Mutex()
    // Снятие реплики ждёт конца текущего ответа, чтобы тот не вернул цитату
    // в ленту уже после удаления. Следующий ход читает ленту под тем же замком.
    private val chatTurn = Mutex()
    private val privacy = ChatPrivacy()
    @Volatile private var lastWebReply: SearchIntent.RecentReply? = null

    /** Запустить очередь ответов в области службы; уже идёт — ничего. */
    @Synchronized
    fun start(context: Context, scope: CoroutineScope) {
        if (worker?.isActive == true) return
        val app = context.applicationContext
        // Объекты процесса — здесь, на потоке службы, а не первым сообщением на
        // потоке опроса: сторож и движок заводятся там, где их ждут.
        ProcessObjects.get(app)
        refresh(app)
        linkScope = scope
        worker = scope.launch(Dispatchers.IO) { work(app) }
    }

    private fun clock(ms: Long) = SimpleDateFormat("HH:mm", Locale.ROOT).format(Date(ms))

    private fun moment(ms: Long) = SimpleDateFormat("dd.MM HH:mm", Locale.ROOT).format(Date(ms))

    /** День для модели: «30 октября» — как у доски экрана. */
    private fun day(ms: Long) = SimpleDateFormat("d MMMM", Locale("ru")).format(Date(ms))

    /**
     * Когда установлена нынешняя сборка — граница разговора чата
     * (ChatFeed.conversations). Не меняется, пока жив процесс: установка
     * сборки процесс убивает. null — система не ответила, делит только тишина.
     */
    @Volatile private var installedAtCache: Long? = null
    private fun installedAt(app: Context): Long? = installedAtCache ?: runCatching {
        @Suppress("DEPRECATION")
        app.packageManager.getPackageInfo(app.packageName, 0).lastUpdateTime
    }.getOrNull()?.also { installedAtCache = it }

    /** Сообщение без файла из канала. Зовёт опрос [GateLink] на своём потоке. */
    internal suspend fun projectQuestion(
        app: Context, m: GateBotApi.Message, me: GateBotApi.Me, inquiry: ProjectInquiry, grant: String,
    ) {
        val question = GateBotApi.questionHeader(m, inquiry.header)
        receive(app, question, me, ProjectPost(me.id, grant, inquiry))
    }

    suspend fun heard(app: Context, m: GateBotApi.Message, me: GateBotApi.Me, originalText: Boolean) {
        // После распознавания звука или разбора вложения тип сообщения мог
        // измениться. Подтверждение принимается только из Telegram text.
        if (originalText && privacyTurn(app, m, me)) {
            refresh(app)
            return
        }
        val url = LinkFollow.telegramUrl(m)
        val target = url?.let { LinkAdmission.admit(it) }?.let { GitHubTarget.parse(it, null) }
        if (target != null && !m.privateChat) {
            val text = m.text.orEmpty()
            if (m.chatType !in setOf("group", "supergroup") || m.documentCaption ||
                m.voice != null || m.audio != null || SearchIntent.forbidsSearch(text)) return
            val grant = ChatPrefs.consent(app)?.id ?: return
            val links = ChatPrefs.groupLinks(app)?.id ?: return GateLink.note("Для разбора проекта нужны ссылки в группах")
            receive(app, m, me, ProjectPost(me.id, grant, url = url, linksGrant = links,
                question = LinkFollow.question(text, requireNotNull(url))))
            return
        }
        receive(app, m, me, null)
    }

    /** Вход раньше поиска, поручений и сохранения фраз. Подтверждение и цель
     * получены из разных обновлений Telegram. Модель здесь ничего не разрешает. */
    private suspend fun privacyTurn(app: Context, m: GateBotApi.Message, bot: GateBotApi.Me): Boolean {
        val intent = ChatPrivacy.intent(m, bot)
        val denial = m.replyToFromId == bot.id && ChatAddress.explicitDenial(m.text.orEmpty())
        if (intent == null && !denial) return false
        val route = ChatPrivacy.route(m, bot.id) ?: return false
        val w = (TgWords.of(m, bot) as? TgWords.Read.Of)?.words ?: return false
        val withdrawal = if (denial) {
            val rows = ChatDatabase.getInstance(app).chatLineDao().recent(w.chat.id, w.thread, ChatAddress.WINDOW)
            ChatAddress.withdrawal(w, self(app, bot), m.replyToMessageId, rows)
        } else null
        if (withdrawal == null && intent == null) return false
        val grant = ChatPrefs.consent(app)?.id ?: return (intent != null && intent != ChatPrivacy.Intent.CANCEL)
        fun allowed() = GateLink.activeBotId() == bot.id && ChatPrefs.consent(app)?.id == grant &&
            !EmergencyStop.isActive() && com.uroboros.move.MoveState.holdReason(app) == null &&
            watchdogRefusal(app) == null && !nightRunning() &&
            System.currentTimeMillis() - w.atMs in -999L..ChatReply.STALE_MS
        suspend fun say(text: String): Long? {
            if (!allowed()) return null
            val result = sendReply(app, m.chatId, text, m.messageId, w.thread, ActionProvenance.CODE,
                stillAllowed = ::allowed, botId = bot.id)
            result.failure?.let { GateLink.note("Память: ответ не доставлен — $it") }
            return result.messageId
        }
        if (intent == ChatPrivacy.Intent.REQUEST) {
            val id = say(ChatPrivacy.ASK)
            if (id != null) privacy.offer(ChatPrivacy.Ticket(route, id, System.currentTimeMillis(), grant))
            GateLink.note(if (id == null) "Память: переспрос не отправлен" else "Память: жду подтверждения автора")
            return true
        }
        val ticket = privacy.take(m, bot, grant, System.currentTimeMillis())
        if (intent == ChatPrivacy.Intent.CANCEL) {
            if (ticket == null) return false
            say("Удаление отменено.")
            return true
        }
        if (ticket == null && withdrawal == null) {
            say(ChatPrivacy.EXPIRED)
            return true
        }
        val done = try {
            chatTurn.withLock {
                // Единица полномочий — одна персона либо одна её реплика.
                val request = ActionRequest(ActionType.WRITE_MEMORY,
                    if (ticket == null) "ChatLink: поправка адресата" else "ChatLink: забывание одной персоны",
                    confirmedBy = "telegram-" + w.messageId, provenance = ActionProvenance.USER,
                    crossesDeviceBoundary = false, isReversible = false)
                check(allowed() && GatedAction.evaluate(app, request).result == GateResult.ALLOW)
                ChatErase.apply(app, w, withdrawal, ::allowed)
                true
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            GateLink.note("Память: обработка не завершена (" + e.javaClass.simpleName + ")")
            false
        }
        if (!done) say("Не удалось завершить обработку. Повторите просьбу позже.")
        else if (withdrawal == null) {
            GateLink.note("Память: обработана подтверждённая просьба о забывании")
            say(ChatPrivacy.DONE)
        } else GateLink.note("Память: автор исправил адресата, прежний ход снят")
        return true
    }

    private suspend fun receive(app: Context, m: GateBotApi.Message, me: GateBotApi.Me, post: ProjectPost?) {
        if (post != null) {
            val owner = ChatPrefs.owner(app)?.key?.let { GateTelegram.userId(it) }
            if (m.messageId <= 0 || m.forwarded || GateBotApi.attachmentRefusal(m, me, owner) != null ||
                GateLink.activeBotId() != post.bot || ChatPrefs.consent(app)?.id != post.grant ||
                com.uroboros.move.MoveState.holdReason(app) != null) return
        }
        this.me = me
        val taskTarget = if (post == null && isOwnerMessage(app, m, m.chatType in setOf("group", "supergroup") || (m.privateChat && m.chatId == m.fromId)) && m.messageId > 0) ChatPrefs.consent(app)?.let {
            DeferredSearchTelegram(me.id, m.chatId, m.messageId, it.id, requireNotNull(m.fromId), m.threadId?.takeIf { m.topicMessage })
        } else null
        val tasks = ProcessObjects.get(app).tasks
        // Просьбы разбираются по словам человека, а не по строке приборов о записи
        // (AudioHeard.ownerWords): иначе слова из причины молчания движка слов шли за просьбу.
        val ownerRaw = m.text?.let(AudioHeard::ownerWords)
        val ownerText = ownerRaw.orEmpty()
        val taskText = ownerText.trimStart().let { text ->
            val first = text.takeWhile { !it.isWhitespace() }
            if (first.trimEnd(',', ':').equals("@${me.username}", true)) text.drop(first.length).trimStart() else text
        }
        val documentScope = taskTarget?.let { ChatDocuments.scope(me.id, m.chatId, it.threadId) }
        // Последний приложенный документ диалога: без него сообщение без слов
        // нечем дополнить, с ним — текст вложения входит в ход (ниже).
        val document = documentScope?.let { ChatDocumentStore.latest(app, it) }
        val attached = document != null
        // Даже после перезапуска без открытого экрана распознаём составное поручение.
        if (attached || taskTarget != null && taskText.isNotBlank())
            withContext(Dispatchers.IO) { LemmaHolder.load { app.assets.open(LemmaHolder.ASSET) } }
        if (attached) loadCuriosityLexicon(app)
        val replyToDocument = m.replyToMessageId?.takeIf { m.replyToDocument }
        val documentRequest = m.documentCaption || replyToDocument != null ||
            (attached && ChatDocuments.requested(taskText, attached = true))
        val repositoryScope = "tg:${me.id}:${m.chatId}:${m.threadId ?: 0}"
        val repositoryUrl = if (taskTarget != null && m.privateChat && !documentRequest && !SearchIntent.forbidsSearch(taskText))
            ProcessObjects.get(app).search.repositoryFile(repositoryScope, taskText) else null
        val taskWords = repositoryUrl == null && taskTarget != null && taskText.isNotBlank() && tasks.accepts(taskText, taskTarget)
        val command = if (post != null) null else SearchCommand.parse(ownerRaw, me.username)
            ?: if (post == null && !taskWords && isSearchOwner(app, m)) {
                val prior = lastWebReply?.topicFor(me.id, m.chatId, m.messageId, m.replyToMessageId, System.nanoTime())
                if (prior?.query != null) loadCuriosityLexicon(app)
                SearchCommand.fromOwnerWords(ownerRaw, prior?.query, refreshOffered = prior != null && prior.query == null)
            } else null
        if (command != null && repositoryUrl == null) {
            searchCommand(app, m, me, command)
            return
        }
        // Сообщение без текста, но с приложенным документом, не должно
        // выпадать из хода: вместо пустого текста в сортировщик идёт текст
        // документа срезом (ARCHITECTURE.md §5: тихих потерь не бывает).
        // Врата зовут heard с синтетическим текстом сами (GateLink, «Документ
        // принят»); эта ветка держит сообщение, пришедшее без текста напрямую.
        val documentText = document?.optString("text")
        val effectiveMessage = if (m.text.isNullOrBlank() && !documentText.isNullOrBlank()) {
            val documentName = document.optString("name").ifBlank { "вложение" }
            m.copy(text = "[документ «$documentName»]:\n${TgWords.cut(documentText, 1500)}")
        } else m
        val w = when (val read = TgWords.of(effectiveMessage, me)) {
            is TgWords.Read.NotWords -> {
                GateLink.note("Слова: ${read.why}")
                refresh(app)
                return
            }
            is TgWords.Read.Of -> read.words
        }
        val dao = ChatDatabase.getInstance(app).chatLineDao()
        if (w.messageId > 0 && dao.heardId(w.chat.id, w.messageId) != null) {
            GateLink.note("Слова (${w.name}): сообщение ${w.messageId} уже в ленте — телеграм прислал его снова, второй раз не беру")
            refresh(app)
            return
        }
        val conversation = post == null && !taskWords && !documentRequest && m.doc == null &&
            m.entities.none { it.type in searchQuotedEntities } && LinkFollow.telegramUrl(m) == null
        val agent = self(app, me)
        var prior = emptyList<ChatLine>()
        val route = ChatAddress.resolve(w, agent, m.replyToMessageId, conversation) { limit ->
            dao.recent(w.chat.id, w.thread, limit).also { prior = it }
        }
        if (post != null && AddressSorter.answer(route.ring) != AddressSorter.Answer.ANSWER) return
        val acceptedTarget = taskTarget.takeIf {
            taskWords && route.ring == AddressSorter.Ring.TO_AGENT && !ChatAddress.isConfirmation(route.reason)
        }
        val documentKey = documentScope?.takeIf { acceptedTarget != null }?.let { scope ->
            val sourceId = if (m.documentCaption) m.messageId else replyToDocument
                ?: ChatDocumentStore.latest(app, scope)?.optLong("message")
            sourceId?.let { "$scope:msg:$it" } ?: "$scope:empty"
        }
        val plain = LinkFollow.withoutLinks(m)
        val incoming = ChatAddress.pending(
            ChatLine(
                chat = w.chat.id, thread = w.thread, messageId = w.messageId, sender = w.message.sender.id,
                name = w.name, signature = w.signature, isBot = w.senderIsBot, isAgent = false,
                text = if (post == null) w.message.text else "Вопрос о коде",
                ring = route.ring.name, reason = if (post == null) route.reason else PROJECT_REASON,
                replyTo = w.message.replyTo?.id, at = w.atMs, place = w.place.name,
                taskBot = acceptedTarget?.botId, taskOwner = acceptedTarget?.ownerId,
                taskGrant = acceptedTarget?.consentId, taskText = taskText.takeIf { acceptedTarget != null },
                taskDocumentKey = documentKey,
            ), plain
        )
        val lineId = dao.insert(incoming)
        val line = incoming.copy(id = lineId)
        if (w.place == Place.GROUP) observedGroup(app, m, me, lineId,
            post == null && route.ring == AddressSorter.Ring.GENERAL && !documentRequest && !taskWords)
        if (w.place == Place.DIRECT) direct.incrementAndGet() else group.incrementAndGet()
        lastAt = System.currentTimeMillis()
        val tallyKey = w.chatRef
        val chatName = if (w.place == Place.DIRECT) w.name else (w.chatTitle ?: w.chat.id) + (w.thread?.let { ", ветка $it" } ?: "")
        tallies.compute(tallyKey) { _, old -> chatName to ((old?.second ?: AddressSorter.Tally()) + route) }

        val owner = ChatPrefs.owner(app)?.key == w.message.sender
        if (owner && w.place == Place.DIRECT && post == null) ChatPrefs.answerFirst(app, m, me.id)
        val memo = when {
            post != null -> "исходники в память не идут"
            route.ring == AddressSorter.Ring.DOUBTFUL -> "до уточнения только в ленте"
            AddressSorter.memory(route.ring) == AddressSorter.Memory.NONE -> "в память не идёт"
            ChatAddress.isConfirmation(line.reason) -> {
                val original = ChatAddress.confirmedSource(line, prior)
                if (original == null) "связь с исходной репликой потеряна, в память не идёт"
                else "исходная реплика — " + remember(app, original, owner, agent.key, line.messageId)
            }
            else -> remember(app, line.copy(text = plain), owner, agent.key)
        }
        GateLink.note("Слова (${w.name}, ${placeWord(w.place)}): ${ringWord(route.ring)} — ${route.reason}; $memo")

        // Ссылка из сообщения: матрица разрешений решает до всякой сети, отказ
        // виден строкой события. Сработавшее открытие заменяет разговорный
        // ответ: иначе на одно сообщение приходило бы два, и разговорный
        // отвечал бы о странице, которой не читал.
        var linkOwnsReply = false
        if (post == null) (LinkFollow.telegramUrl(m) ?: repositoryUrl)?.takeUnless { SearchIntent.forbidsSearch(ownerText) }?.let { sentLink ->
            val where = when {
                w.place == Place.DIRECT && owner -> LinkFollow.Where.OWNER_DIRECT
                w.place == Place.DIRECT -> LinkFollow.Where.STRANGER_DIRECT
                w.place == Place.GROUP && AddressSorter.answer(route.ring) == AddressSorter.Answer.ANSWER ->
                    LinkFollow.Where.GROUP
                else -> null // группа без обращения к агенту: ссылка не «ему»
            }
            if (where != null) {
                when (val verdict = LinkFollow.decide(where, ChatPrefs.groupLinks(app) != null)) {
                    is LinkFollow.Verdict.Allow -> {
                        val origin = if (where == LinkFollow.Where.GROUP) LinkOrigin.GROUP else LinkOrigin.OWNER_DIRECT
                        linkOwnsReply = linkCommand(app, m, w, sentLink, origin, me.id, ownerText)
                    }
                    is LinkFollow.Verdict.Deny -> {
                        linkDenied.incrementAndGet()
                        GateLink.note("Ссылка (${w.name}, ${placeWord(w.place)}): не открываю — ${verdict.why}")
                    }
                }
            }
        }

        val answer = AddressSorter.answer(route.ring)
        if (!linkOwnsReply && answer != AddressSorter.Answer.SILENT) {
            // Начатые самим агентом суд и шаги ночи уступают, как реплике на экране.
            if (selfRunning()) AgentService.yieldToConversation(app)
            val counter = waiting.getOrPut(tallyKey) { AtomicInteger(0) }
            if (counter.get() >= ChatReply.MAX_QUEUE) {
                answers[tallyKey] = "Ответ ($chatName): не отвечаю — очередь полна (${ChatReply.MAX_QUEUE})"
            } else {
                counter.incrementAndGet()
                queue.trySend(
                    Job(
                        chatId = m.chatId, chat = w.chat.id, thread = w.thread, lineId = lineId, messageId = w.messageId,
                        sender = w.message.sender, answer = answer, senderIsBot = w.senderIsBot, atMs = w.atMs,
                        place = w.place, chatTitle = w.chatTitle, tallyKey = tallyKey,
                        documentKey = documentKey,
                        taskTarget = acceptedTarget, taskText = taskText.takeIf { acceptedTarget != null },
                        voiceInput = m.voice != null, project = post,
                    )
                )
            }
        }
        refresh(app)
    }

    private fun isSearchOwner(app: Context, m: GateBotApi.Message) =
        isOwnerMessage(app, m, m.chatType == "private" && m.chatId == m.fromId)

    private fun isOwnerMessage(app: Context, m: GateBotApi.Message, placeAllowed: Boolean): Boolean = placeAllowed && SearchCommand.isOriginalOwner(
        owner = ChatPrefs.owner(app)?.key?.id,
        sender = m.fromId?.let { GateTelegram.userKey(it).id },
        bot = m.fromIsBot,
        forwarded = m.forwarded,
        edited = m.edited,
        senderChat = m.senderChatId != null,
        quoted = m.entities.any { it.type in searchQuotedEntities },
    )

    /** Поисковая команда и выдача лежат вне ленты и памяти разговора. */
    private suspend fun searchCommand(app: Context, m: GateBotApi.Message, bot: GateBotApi.Me, command: SearchCommand) {
        fun ownerAllowed() = isSearchOwner(app, m)
        if (!ownerAllowed() || m.messageId <= 0) return
        val scope = linkScope ?: return
        if (!searchReplies.tryAcquire()) {
            GateLink.note("Веб-поиск: очередь ответов занята")
            return
        }
        val accepted = CompletableDeferred<Unit>()
        scope.launch(Dispatchers.IO) {
            try {
                val consent = ChatPrefs.consent(app)
                if (consent == null) {
                    GateLink.note("Веб-поиск: нужно разрешить ответы в личке")
                    return@launch
                }
                val search = ProcessObjects.get(app).search
                val reply = when (command) {
                    is SearchCommand.Find, SearchCommand.Refresh -> search.fromTelegram(
                        command,
                        DeferredSearchTelegram(bot.id, m.chatId, m.messageId, consent.id),
                        stillOwner = { ownerAllowed() && ChatPrefs.consent(app)?.id == consent.id },
                        onAccepted = { accepted.complete(Unit) },
                    )
                    SearchCommand.Last -> search.snapshot().latestReply()
                    SearchCommand.History -> SearchReply(search.snapshot().historyText())
                    is SearchCommand.AutoRefresh -> search.autoRefreshCommand(command, stillAllowed = ::ownerAllowed)
                    is SearchCommand.Deferred -> search.scheduleDeferred(
                        command, DeferredSearchTelegram(bot.id, m.chatId, m.messageId, consent.id),
                        stillAllowed = { ownerAllowed() && ChatPrefs.consent(app)?.id == consent.id },
                    )
                }
                if (!reply.duplicate && ownerAllowed()) {
                    val message = reply.forTelegram()
                    val sent = sendReply(
                        app, m.chatId, message.text, m.messageId, null, ActionProvenance.CODE,
                        disablePreview = true, quoteStart = message.quoteStart,
                        stillAllowed = { ownerAllowed() && ChatPrefs.consent(app)?.id == consent.id },
                    )
                    sent.failure?.let { GateLink.note("Веб-поиск: ответ не отправлен — $it") }
                    val replyId = sent.messageId
                    if (sent.failure == null && replyId != null) {
                        val query = (command as? SearchCommand.Find)?.query
                        lastWebReply = if (query != null || reply.offersRefresh) {
                            SearchIntent.RecentReply(bot.id, m.chatId, replyId, query, System.nanoTime())
                        } else null
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                GateLink.note("Веб-поиск: " + error.javaClass.simpleName)
            }
        }.invokeOnCompletion {
            searchReplies.release()
            accepted.complete(Unit)
        }
        // Сдвигаем offset лишь после записи поручения или явного отказа.
        accepted.await()
    }

    internal fun deferredSearchAllowed(app: Context, target: DeferredSearchTelegram): Boolean =
        ChatPrefs.owner(app)?.key?.id == GateTelegram.userKey(target.ownerId).id &&
            ChatPrefs.consent(app)?.id == target.consentId

    private fun SearchReply.forTelegram(): GateBotApi.ResultText {
        val lead = if (offersRefresh) null else resultPreview(chatText, screenLead)
        return GateBotApi.resultText(text, lead, sourceUrls)
    }

    internal suspend fun sendTaskReply(
        app: Context, target: DeferredSearchTelegram, text: String, finished: Boolean = false, allowed: () -> Boolean,
    ): GateLink.TextSent {
        val result = GateBotApi.resultText(text, if (finished) resultPreview(text, text) else null)
        return sendReply(app, target.chatId, result.text, target.messageId, target.threadId,
            ActionProvenance.MODEL_OUTPUT, disablePreview = true, quoteStart = result.quoteStart,
            stillAllowed = { allowed() && deferredSearchAllowed(app, target) }, botId = target.botId)
    }

    internal suspend fun sendTaskFile(app: Context, target: DeferredSearchTelegram, name: String, bytes: ByteArray, allowed: () -> Boolean) =
        sendReply(app, target.chatId, "", target.messageId, target.threadId, ActionProvenance.MODEL_OUTPUT,
            stillAllowed = { allowed() && deferredSearchAllowed(app, target) }, botId = target.botId, file = name to bytes)

    internal suspend fun sendDeferredSearch(
        app: Context, target: DeferredSearchTelegram, result: String, stillAllowed: () -> Boolean,
    ): GateLink.TextSent {
        val text = ("Отложенный поиск\n$result").take(GateBotApi.TEXT_LIMIT)
            .trimEnd { it.isWhitespace() || it.isHighSurrogate() }
        return sendReply(
            app, target.chatId, text, target.messageId, null, ActionProvenance.CODE,
            disablePreview = true,
            stillAllowed = { stillAllowed() && deferredSearchAllowed(app, target) },
            botId = target.botId,
        )
    }

    /**
     * Открытие присланной ссылки из телеграма — отдельным потоком, как
     * веб-поиск: строка сообщения уже в ленте, ответ придёт своим
     * сообщением. Возвращает true, если ответ взят на себя (разговорный ответ
     * этого сообщения подавлен), false — не взял (нет области, очередь занята).
     *
     * Отказ по матрице сюда не попадает: он решается раньше, в [heard].
     * Согласие отвечать нужно заранее — иначе страница читалась бы впустую.
     */
    private fun linkCommand(
        app: Context, m: GateBotApi.Message, w: TgWords.Words, url: String, origin: LinkOrigin, botIdForScope: Long,
        ownerText: String,
    ): Boolean {
        val scope = linkScope ?: return false
        if (!searchReplies.tryAcquire()) {
            GateLink.note("Ссылка (${w.name}): очередь ответов занята")
            return false
        }
        val group = origin == LinkOrigin.GROUP

        // Разрешения пересматриваются и после открытия: владелец мог снять
        // «Отвечать» или разрешение групп, пока страница грузилась.
        fun stillAllowed() = ChatPrefs.consent(app) != null && if (group) {
            ChatPrefs.groupLinks(app) != null
        } else {
            ChatPrefs.owner(app)?.key == w.message.sender
        }
        scope.launch(Dispatchers.IO) {
            try {
                if (!stillAllowed()) {
                    GateLink.note("Ссылка (${w.name}): нужно разрешить ответы в телеграме${if (group) " и ссылки в группах" else ""}")
                    return@launch
                }
                val reply = ProcessObjects.get(app).search.followLink(
                    origin, url,
                    question = LinkFollow.question(ownerText, url),
                    repositoryScope = "tg:${botIdForScope}:${m.chatId}:${m.threadId ?: 0}",
                    consent = if (group) ChatPrefs.groupLinks(app) else null,
                    stillAllowed = ::stillAllowed,
                )
                if (reply.sourceUrls.isEmpty()) linkFailed.incrementAndGet() else linkOpened.incrementAndGet()
                if (stillAllowed()) {
                    val message = reply.forTelegram()
                    val sent = sendReply(
                        app, m.chatId, message.text, m.messageId, m.threadId, ActionProvenance.CODE,
                        disablePreview = true, quoteStart = message.quoteStart, stillAllowed = ::stillAllowed,
                    )
                    sent.failure?.let { GateLink.note("Ссылка (${w.name}): ответ не отправлен — $it") }
                } else {
                    GateLink.note("Ссылка (${w.name}): разрешение сняли, пока открывал — не отвечаю")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (broken: Exception) {
                linkFailed.incrementAndGet()
                GateLink.note("Ссылка (${w.name}): открытие сорвалось — ${broken.javaClass.simpleName}")
            }
        }.invokeOnCompletion { searchReplies.release() }
        return true
    }

    /**
     * Положить в память по кольцу; итог словами для строки события.
     *
     * [plain] — текст сообщения без адресов ссылок (LinkFollow.withoutLinks):
     * адрес — не реплика, в памяти он лёг бы словами владельца, и суд памяти
     * разбирал бы его как обычную фразу — основы из домена и слагов сводили
     * бы в пары записи, которых человек не говорил. Пустой [plain] —
     * сообщение из одних ссылок: в память не идёт вовсе.
     */
    private suspend fun remember(
        app: Context, line: ChatLine, owner: Boolean, agent: PersonKey, confirmationMessageId: Long? = null,
    ): String {
        if (line.text.isBlank()) return "в память не идёт — одни ссылки, реплики нет"
        val text = TgWords.memoryText(line.text, line.signature, owner)
            ?: return "в память не легло: подпись «${line.signature}» не читается чужой речью"
        return try {
            val saved = ProcessObjects.get(app).mediator.saveEvent(
                content = text,
                source = SourceKind.USER_STATED,
                confidence = ConfidenceLevel.OBSERVED,
                heard = Heard(
                    speaker = line.sender, place = line.place, chat = TgWords.chatRefOf(PersonKey(line.chat), line.thread),
                    addressRing = if (confirmationMessageId == null) requireNotNull(line.ring) else AddressSorter.Ring.TO_AGENT.name,
                    replyTo = Coordinates.personOf(line.replyTo, null, agent.id)?.id,
                    messageId = line.messageId.takeIf { it > 0 }, confirmationMessageId = confirmationMessageId, speakerIsBot = line.isBot, at = line.at,
                ),
            )
            when {
                !saved.stored -> "в памяти уже есть"
                owner -> "в память — ваши слова"
                else -> "в память — с подписью «${line.signature}»"
            }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            "в память не легло: ${t.javaClass.simpleName}"
        }
    }

    private fun self(app: Context, me: GateBotApi.Me) = AddressSorter.Self(
        key = GateTelegram.userKey(me.id),
        usernames = setOfNotNull(me.username),
        names = ChatPrefs.names(app),
    )

    private fun placeWord(p: Place) = if (p == Place.DIRECT) "личка" else "группа"

    private fun ringWord(r: AddressSorter.Ring) = when (r) {
        AddressSorter.Ring.TO_AGENT -> "к агенту"
        AddressSorter.Ring.ABOUT_AGENT -> "про агента"
        AddressSorter.Ring.DOUBTFUL -> "сомнительно"
        AddressSorter.Ring.GENERAL -> "общее"
    }

    // --- Очередь ответов ---

    private suspend fun work(app: Context) {
        connectedBot.first { it != null }
        // Подхваченные после комы — раньше всех новых: они пришли раньше.
        for (job in revive(app)) process(app, job)
        for (job in queue) {
            waiting[job.tallyKey]?.decrementAndGet()
            if (job.lineId in revived) continue
            process(app, job)
        }
    }

    /** Один ответ из очереди с отметками подхвата до и после (ChatRevive). */
    private suspend fun process(app: Context, job: Job) {
        mark(app) { ChatRevive.taking(it, job.lineId) }
        val name = tallies[job.tallyKey]?.first ?: job.chat
        val line = try {
            chatTurn.withLock { reply(app, job) }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            "не ответил — сбой: ${t.javaClass.simpleName}: ${t.message ?: "без пояснения"}"
        }
        mark(app) { ChatRevive.decided(it, job.lineId) }
        answers[job.tallyKey] = "Ответ ($name): $line"
        // И событием: строка «Ответ» держит только последний исход чата, а следующее сообщение её затирает.
        GateLink.note("Ответ ($name): $line")
        refresh(app)
    }

    // --- Подхват после комы ---

    private const val REVIVE_PREFS = "uroboros_chat_revive"
    private const val DECIDED_UP_TO = "decided_up_to"
    private const val TAKEN = "taken"
    private const val TRIES = "tries"

    private fun revivePrefs(app: Context) = app.getSharedPreferences(REVIVE_PREFS, Context.MODE_PRIVATE)

    private fun storedMarks(app: Context): ChatRevive.Marks? {
        val p = revivePrefs(app)
        if (!p.contains(DECIDED_UP_TO)) return null
        return ChatRevive.Marks(p.getLong(DECIDED_UP_TO, 0L), p.getLong(TAKEN, 0L), p.getInt(TRIES, 0))
    }

    /**
     * Сменить отметки и записать сразу, не откладывая: смерть службы через миг
     * после отметки «взялся» — ровно тот случай, ради которого она пишется.
     */
    private fun mark(app: Context, change: (ChatRevive.Marks) -> ChatRevive.Marks) {
        val m = change(marks ?: storedMarks(app) ?: ChatRevive.startMarks(0L))
        marks = m
        revivePrefs(app).edit().putLong(DECIDED_UP_TO, m.decidedUpTo).putLong(TAKEN, m.taken).putInt(TRIES, m.tries).commit()
    }

    /** Ждавшие ответа после комы — задания по порядку; строка экрана — в [reviveLine]. */
    private suspend fun revive(app: Context): List<Job> {
        val at = clock(System.currentTimeMillis())
        return try {
            val dao = ChatDatabase.getInstance(app).chatLineDao()
            val stored = storedMarks(app)
            if (stored == null) {
                val maxId = dao.maxId()
                mark(app) { ChatRevive.startMarks(maxId) }
                reviveLine = ChatRevive.line(ChatRevive.plan(emptyList(), null, System.currentTimeMillis())) + " (подъём $at)"
                return emptyList()
            }
            marks = stored
            val lines = dao.waitingAfter(stored.decidedUpTo, ChatQuiet.dialogRings)
            val plan = ChatRevive.plan(lines.map { ChatRevive.Waiting(it.id, it.at, it.text) }, stored, System.currentTimeMillis())
            val byId = lines.associateBy { it.id }
            val jobs = plan.again.mapNotNull { id -> byId[id]?.let(::jobOf) }
            revived += jobs.map { it.lineId }
            val lost = plan.again.size - jobs.size
            reviveLine = ChatRevive.line(plan) + (if (lost > 0) " · не разобрал строку ленты: $lost" else "") + " (подъём $at)"
            jobs
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            reviveLine = "После комы: лента чатов не прочиталась — ${t.javaClass.simpleName} (подъём $at)"
            emptyList()
        }
    }

    /** Задание ответа из строки ленты; null — строка не того вида (ключ чата, кольцо, место). */
    private fun jobOf(l: ChatLine): Job? {
        if (l.reason == PROJECT_REASON) return null
        val chat = PersonKey(l.chat)
        val chatId = GateTelegram.chatId(chat) ?: return null
        val ring = AddressSorter.Ring.entries.firstOrNull { it.name == l.ring } ?: return null
        val place = Place.entries.firstOrNull { it.name == l.place } ?: return null
        val tallyKey = TgWords.chatRefOf(chat, l.thread)
        // Название группы в ленте не хранится: после комы группа названа ключом.
        tallies.putIfAbsent(tallyKey, (if (place == Place.DIRECT) l.name else l.chat) to AddressSorter.Tally())
        return Job(
            chatId = chatId, chat = l.chat, thread = l.thread, lineId = l.id, messageId = l.messageId,
            sender = PersonKey(l.sender), answer = AddressSorter.answer(ring), senderIsBot = l.isBot, atMs = l.at,
            place = place, chatTitle = null, tallyKey = tallyKey,
            taskTarget = if (l.taskBot != null && l.taskOwner != null && l.taskGrant != null)
                DeferredSearchTelegram(l.taskBot, chatId, l.messageId, l.taskGrant, l.taskOwner, l.thread) else null,
            taskText = l.taskText,
            documentKey = l.taskDocumentKey,
        )
    }

    /** Отказ сторожа — общее правило для всех путей (safety.SafetyZone), своего порога зоны у телеграма нет. */
    private fun watchdogRefusal(app: Context): String? {
        val watchdog = ProcessObjects.get(app).watchdog
        return when {
            watchdog.zoneObservation().powerLastAtMs == null -> "нет показаний батареи"
            else -> watchdog.longRunBlockReason()
        }
    }

    private fun nightRunning() = AgentService.state.value is AgentService.RunState.Running

    /**
     * Почему модель сейчас не зовётся на ответ; null — можно. Одно место для
     * проверки за замком хода и перед каждым следующим проходом (AnswerLadder).
     */
    private fun haltReason(app: Context): String? = when {
        EmergencyStop.isActive() -> "аварийный стоп"
        nightRunning() -> "началась ночная работа"
        watchdogRefusal(app) != null -> "сторож: ${watchdogRefusal(app)}"
        !ProcessObjects.get(app).llmEngine.isLoaded -> "модель выгружена"
        else -> null
    }

    /** Идёт суд или шаги ночи, начатые самим агентом: они уступают телеграму. */
    private fun selfRunning() = (AgentService.state.value as? AgentService.RunState.Running)?.self == true

    /**
     * Дождаться, пока уступивший самостоятельный прогон кончится. Разбор по
     * кнопке не ждётся: он не уступает, и [ChatReply.decide] назовёт его.
     */
    private suspend fun awaitYield() {
        if (!selfRunning()) return
        withTimeoutOrNull(YIELD_WAIT_MS) { AgentService.state.first { it !is AgentService.RunState.Running } }
    }

    /** Один ответ; итог словами. */
    private suspend fun reply(app: Context, job: Job): String {
        awaitYield()
        if (job.lineId in revived && ProcessObjects.get(app).tasks.ownsTelegramMessage(job.lineId)) {
            ProcessObjects.get(app).tasks.recover()
            return "Состояние принятого поручения проверено после перезапуска"
        }
        val dao = ChatDatabase.getInstance(app).chatLineDao()
        val recent = dao.recent(job.chat, job.thread, RIBBON_READ).asReversed()
        val at = recent.indexOfLast { it.id == job.lineId }
        if (at < 0) return "не ответил — строки нет в ленте чата"
        if (recent[at].ring == AddressSorter.Ring.GENERAL.name) return "адресат исправлен"
        val upTo = recent.subList(0, at + 1)
        val now = System.currentTimeMillis()
        val inputs = ChatReply.Inputs(
            answer = job.answer,
            emergencyStop = EmergencyStop.isActive(),
            watchdogRefusal = watchdogRefusal(app),
            consentValid = ChatPrefs.consent(app, now) != null,
            nightRunning = nightRunning(),
            ageMs = now - job.atMs,
            newer = dao.countAfter(job.chat, job.thread, job.lineId),
            senderIsBot = job.senderIsBot,
            answersSinceHuman = ChatReply.answersSinceHuman(upTo.dropLast(1).map { ChatReply.Turn(it.isAgent, it.isBot) }),
        )
        val pick = DialogueChoice.pick(ChatReply.decide(inputs), job.taskTarget != null || job.project != null,
            upTo.takeLast(3).map(::feedLine))
        val status = when (pick.move) {
            DialogueChoice.Move.QUIET -> "не отвечаю"
            DialogueChoice.Move.ASK -> {
                val failure = send(app, job, ChatReply.ASK_TEXT, ActionProvenance.CODE)
                if (failure != null) "не переспросил — $failure" else {
                    tallies.computeIfPresent(job.tallyKey) { _, v -> v.first to v.second.asked() }
                    "переспросил ${clock(System.currentTimeMillis())}"
                }
            }
            DialogueChoice.Move.ACTION -> answer(app, job, upTo)
            DialogueChoice.Move.ANSWER -> if (job.taskTarget == null && job.project == null)
                answer(app, job, upTo) else "действие не выбрано"
        }
        return status + " · " + pick.meter()
    }

    /** Только в рамках уже допущенного ответа. Никакого отдельного исходящего сообщения. */
    private suspend fun checkedText(
        app: Context, text: String, plan: ProbePlan?, origin: ActionProvenance, allowed: () -> Boolean,
    ): String {
        if (plan == null) return text
        val objects = ProcessObjects.get(app)
        fun ready() = allowed() && !nightRunning() && watchdogRefusal(app) == null &&
            objects.watchdog.zone.value == com.uroboros.safety.SafetyZone.COMFORT &&
            objects.forge.observation.value.phase != com.uroboros.will.tasks.ForgeTask.Phase.RUNNING
        val result = ProbeClient.check(app, plan, origin, ::ready)
        val combined = "$text\n\nКузница · $result"
        return if (combined.length <= 4000) combined else text
    }

    private suspend fun answer(app: Context, job: Job, upTo: List<ChatLine>): String {
        val objects = ProcessObjects.get(app)
        job.project?.let { post ->
            val links = if (post.url != null) ChatPrefs.groupLinks(app) else null
            fun allowed() = GateLink.activeBotId() == post.bot && ChatPrefs.consent(app)?.id == post.grant &&
                !EmergencyStop.isActive() && com.uroboros.move.MoveState.holdReason(app) == null &&
                watchdogRefusal(app) == null &&
                (job.place == Place.GROUP || ChatPrefs.owner(app)?.key == job.sender) &&
                (post.url == null || (job.place == Place.GROUP && links != null &&
                    links.id == post.linksGrant && ChatPrefs.groupLinks(app)?.id == post.linksGrant))
            if (!allowed()) return "доступ к проекту изменился"
            val message = if (post.url != null) {
                val report = objects.search.followLink(LinkOrigin.GROUP, post.url, post.question,
                    consent = links, stillAllowed = ::allowed, groupProject = true)
                if (report.sourceUrls.isEmpty()) linkFailed.incrementAndGet() else linkOpened.incrementAndGet()
                report.forTelegram()
            } else {
                val inquiry = post.inquiry ?: return "разбор остановлен"
                val summary = inquiry.answer(::allowed) ?: return "разбор остановлен"
                val origin = if (job.place == Place.GROUP) ActionProvenance.GROUP_MESSAGE else ActionProvenance.CODE
                val report = checkedText(app, summary, inquiry.probe(), origin, ::allowed)
                GateBotApi.resultText(report, resultPreview(report, ProjectInquiry.lead(report)))
            }
            if (!allowed()) return "ответ о проекте отменён"
            val sent = sendReply(app, job.chatId, message.text,
                job.messageId, job.thread, ActionProvenance.CODE, disablePreview = true, quoteStart = message.quoteStart,
                stillAllowed = ::allowed, botId = post.bot, replyJob = job)
            return sent.failure ?: "отправил разбор проекта"
        }
        job.taskTarget?.let { target ->
            if (GateLink.activeBotId() != target.botId || !deferredSearchAllowed(app, target)) return "поручение остановлено: разрешение изменилось"
            val docTask = ChatDocuments.requested(job.taskText.orEmpty(), job.documentKey?.endsWith(":empty") == false)
            // При постановке в очередь и управлении не загружаем модель для разбора обещаний.
            val prepare = !docTask && !objects.tasks.managing(job.taskText.orEmpty(), target)
            if (prepare) ensureModel(app, objects)
            val ownerKey = ChatPrefs.owner(app)?.key?.id
            val speakers = groupSpeakers(job, ownerKey)
            val context = upTo.map { feedLine(it, speakers) }
            val promises = if (!prepare) null else promisesFor(app, job, System.currentTimeMillis(), LemmaHolder.loaded, ownerKey,
                objects.llmEngine, runCatching { SelfClaimReader.checker(app) }.getOrNull(), speakers)
            val history = TaskConversation.telegram(context,
                conditionAuthor(job), installedAt(app),
                promises?.let { ChatPromises.chatText(it, ::day) })
            val status = objects.tasks.submit(job.taskText ?: upTo.last().text, history, target, job.lineId, job.documentKey)
            val sent = sendTaskReply(app, target, status) { deferredSearchAllowed(app, target) }
            return sent.failure ?: "Поручение: $status"
        }
        ensureModel(app, objects)?.let { return "не отвечаю — $it" }
        val pm = app.getSystemService(Context.POWER_SERVICE) as PowerManager
        val wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "uroboros:chat").apply { setReferenceCounted(false) }
        wake.acquire(WAKE_MS)
        val generated = try {
            objects.turns.aside("телеграм") {
                // За замком — заново: пока ждали, мог начаться суд, сработать стоп,
                // нагреться телефон или выгрузиться модель по сигналу памяти (safety.MemoryWatch).
                haltReason(app)?.let { Generated(null, it) }
                    ?: staleReason(app, job)?.let { Generated(null, it) }
                    ?: ensureModel(app, objects)?.let { Generated(null, it) }
                    ?: generate(app, job, upTo)
            }
        } finally {
            if (wake.isHeld) wake.release()
        }
        generated.why?.let { return "не отвечаю — $it" + (generated.ladder?.let { l -> " · $l" } ?: "") }
        val text = generated.text ?: return "не отвечаю — ответа нет"
        if (generated.stub) {
            val sent = sendReply(app, job.chatId, text, job.messageId, job.thread, ActionProvenance.CODE,
                stillAllowed = { ChatPrefs.consent(app) != null }, replyJob = job)
            val status = sent.failure?.let { "заглушка не ушла — $it" } ?: "отправил заглушку"
            return status + (generated.ladder?.let { " · $it" } ?: "")
        }
        tallies.computeIfPresent(job.tallyKey) { _, v -> v.first to v.second.read() }
        val count = decisions.getOrPut(job.tallyKey) { IntArray(2) }
        // Право промолчать (Silence): решила модель — в телеграм не уходит.
        Silence.reasonOf(text)?.let { why ->
            keepSilence(app, job, text.trimStart().lineSequence().first().trim(), why)
            count[1]++
            return "промолчал сам ${clock(System.currentTimeMillis())} — $why · промолчал ${count[1]} из ${count[0] + count[1]} за запуск службы"
        }
        val task = upTo.lastOrNull { it.id == job.lineId }?.text
        val plan = if (task != null && !job.senderIsBot && job.documentKey == null)
            ProbePlan.answer(task, text) else null
        val reply = if (plan == null) text else {
            val grant = ChatPrefs.consent(app)?.id ?: return "разрешение на ответ отозвано"
            val bot = GateLink.activeBotId() ?: return "бот недоступен"
            fun current() = ChatPrefs.consent(app)?.id == grant && GateLink.activeBotId() == bot &&
                !EmergencyStop.isActive() && com.uroboros.move.MoveState.holdReason(app) == null
            val result = checkedText(app, text, plan, ActionProvenance.MODEL_OUTPUT, ::current)
            if (!current()) return "доступ изменился"
            result
        }
        send(app, job, reply, ActionProvenance.MODEL_OUTPUT, generated.records, generated.dreamNote)?.let { return "ответ не ушёл — $it" }
        generated.promiseFollowUp?.let { promise ->
            runCatching { CuriosityFollowUpStore(app).note(job.tallyKey, promise) }
        }
        count[0]++
        return ChatTurnMeter.answered(clock(System.currentTimeMillis()), generated.tookMs ?: 0L, text.length, generated.ladder)
    }

    /**
     * Строка молчания — в ленту чата своей строкой с кольцом [Silence.RING],
     * без отправки: на следующем ходе модель видит, что промолчала и почему
     * (Silence). Ответам ботам подряд (ChatReply.answersSinceHuman) она
     * считается ответом — в сторону молчания, где предел безопасен.
     */
    private suspend fun keepSilence(app: Context, job: Job, line: String, why: String) {
        val meId = me?.id ?: return
        ChatDatabase.getInstance(app).chatLineDao().insert(
            ChatLine(
                chat = job.chat, thread = job.thread, messageId = 0L,
                sender = GateTelegram.userKey(meId).id, name = "агент", signature = "", isBot = true, isAgent = true,
                text = line, ring = Silence.RING, reason = why, replyTo = job.sender.id,
                at = System.currentTimeMillis(), place = job.place.name,
            )
        )
    }

    /**
     * Итог генерации: текст или причина, сколько шла генерация (null — до неё
     * не дошло) и что было на лестнице ответа словами (ChatTurnMeter.ladderNote).
     */
    private class Generated(
        val text: String?,
        val why: String?,
        val tookMs: Long? = null,
        val ladder: String? = null,
        /** Тексты записей памяти, поданных модели в этот ход (см. [Recall]). */
        val records: List<String> = emptyList(),
        /** Описание ночи, поданное модели в этот ход (см. [NightNote]). */
        val dreamNote: String? = null,
        val promiseFollowUp: Promises.Promise? = null,
        val stub: Boolean = false,
    )

    /** Имена колец, строки которых модель читает (AddressSorter.modelReads), — для запросов к ленте чата. */
    private val readRings: List<String> = AddressSorter.Ring.entries.filter(AddressSorter::modelReads).map { it.name }

    private fun conditionAuthor(job: Job): String? = job.sender.id.takeIf {
        it.isNotBlank() && !job.senderIsBot && (job.place == Place.DIRECT || job.place == Place.GROUP)
    }

    private fun groupSpeakers(job: Job, ownerKey: String?): GroupSpeakers? =
        if (job.place == Place.GROUP) GroupSpeakers(ownerKey, GateLink.activeBotId()?.let { GateTelegram.userKey(it).id })
        else null

    private fun feedLine(l: ChatLine, speakers: GroupSpeakers?): ChatFeed.Line {
        val line = feedLine(l)
        return speakers?.label(line) ?: line
    }

    private fun feedLine(l: ChatLine) = ChatFeed.Line(
        isAgent = l.isAgent,
        signature = l.signature,
        text = l.text,
        modelReads = l.isAgent || l.ring?.let { r ->
            AddressSorter.Ring.entries.firstOrNull { it.name == r }?.let(AddressSorter::modelReads)
        } == true,
        id = l.id,
        at = l.at,
        sender = l.sender,
        addressed = !l.isBot && l.ring == AddressSorter.Ring.TO_AGENT.name,
        replyTo = l.replyTo,
        confirmed = ChatAddress.isConfirmation(l.reason),
        isBot = l.isBot,
    )

    private suspend fun loadCuriosityLexicon(app: Context) = withContext(Dispatchers.IO) {
        LemmaHolder.load { app.assets.open(LemmaHolder.ASSET) }
        MeaningHolder.load { app.assets.open(MeaningHolder.ASSET) }
    }

    private suspend fun promisesFor(app: Context, job: Job, now: Long, dictionary: LemmaDictionary?,
                                    owner: String?, engine: LlmEngine, checker: SelfClaim.Checker?,
                                    speakers: GroupSpeakers?) = runCatching {
        val lines = ChatDatabase.getInstance(app).chatLineDao().readSinceIn(
            job.chat, job.thread, now - Promises.TERM_MS, readRings,
        ).map(ChatPromises::lineOf)
        ChatPromises.ofChat(ChatPromises.find(lines, now, dictionary, owner, ChatFeed.selfLines(engine.wallFor()), checker, speakers), job.tallyKey)
    }.getOrNull()

    private suspend fun generate(app: Context, job: Job, upTo: List<ChatLine>): Generated {
        val engine = ProcessObjects.get(app).llmEngine
        val owner = ChatPrefs.owner(app)
        val dao = ChatDatabase.getInstance(app).chatLineDao()
        val chatName = tallies[job.tallyKey]?.first ?: job.chat
        val hhmm: (Long) -> String = { clock(it) }

        // Словарь и векторы нужны и при запуске чата без открытого экрана.
        loadCuriosityLexicon(app)
        val dictionary = LemmaHolder.loaded

        // Окно — из читаемых строк до текущей; сетка — от начала чата (ChatFeed, «ГДЕ ВСТАЁТ НАЧАЛО»).
        val rows = dao.readBefore(job.chat, job.thread, job.lineId + 1, readRings, WINDOW_READ).asReversed()
        if (rows.lastOrNull()?.id != job.lineId) return Generated(null, "строки нет среди читаемых моделью")
        val current = rows.last()
        val readRaw = if (ChatAddress.isConfirmation(current.reason)) {
            val original = ChatAddress.confirmedSource(current, upTo.asReversed().drop(1))
                ?: return Generated(null, "нет исходной реплики для подтверждения")
            rows.dropLast(1) + current.copy(text = original.text, signature = original.signature, replyTo = original.replyTo)
        } else rows
        val offset = dao.readCostBefore(job.chat, job.thread, readRaw.first().id, readRings)
        // Разговор — окно не заходит за его начало (ChatFeed, «РАЗГОВОР»).
        val installedAt = installedAt(app)
        val raw = ChatFeed.window(readRaw.map(::feedLine), offset, installedAt = installedAt)
        val speakers = groupSpeakers(job, owner?.key?.id)
        val window = speakers?.window(raw) ?: raw
        val recent = upTo.map { feedLine(it, speakers) }

        // Голова нити — из строк перед началом окна, хвост — из последних строк всех колец.
        val before = dao.readBefore(job.chat, job.thread, window.startId, readRings, ChatThread.HEAD_READ)
            .asReversed().map { feedLine(it, speakers) }
        val agentNames = ChatPrefs.names(app)
        val head = ChatThread.head(before, window.lines.first().at, dictionary, agentNames, installedAt)
        val conditionAuthor = conditionAuthor(job)?.takeIf {
            window.lines.last().sender == it && window.lines.last().addressed
        }
        val conditions = ChatThread.conditions(before, window.lines.first().at, conditionAuthor, installedAt)
        val related = if (conditionAuthor == null) emptyList() else
            ChatThread.related(before, window.lines.first().at, installedAt, window.lines.last(), conditions, dictionary, window.lines)
        val previous = if (window.startsConversation) ChatThread.previous(before, dictionary, agentNames, installedAt) else null
        val tail = ChatThread.tail(recent, dictionary, agentNames, installedAt)
        val moved = windowStarts.put(job.tallyKey, window.startId)?.let { it != window.startId }

        // Сверка заявок о себе с памятью (dream.SelfClaim) — для прошлого ответа в
        // этом чате, своей речи и обещаний. Не прочиталась — хода не роняет.
        val now = System.currentTimeMillis()
        val claimRead = runCatching { SelfClaimReader.checker(app) }
        val claimChecker = claimRead.getOrNull()
        val shownLines = readRaw.filter { it.id >= window.startId }
        val claims = claimsFor(claimRead, shownLines, job.lineId)
        claimLines[job.tallyKey] = SelfClaim.meter(claims.found, claims.why, chatName)

        // Конец нити — ещё что я обещал в этом чате. Тела здесь нет: о нём
        // агент узнаёт, глянув на приборы (GlanceDesk).
        val promised = promisesFor(app, job, now, dictionary, owner?.key?.id, engine, claimChecker, speakers)
        val promisedText = promised?.let { ChatPromises.chatText(it, ::day) }
        val watchdog = ProcessObjects.get(app).watchdog
        val body = BodyLine.of(watchdog.power.value, watchdog.zone.value)
        val insist = ChatThread.insistence(recent)
        // Где ещё я говорил с прошлой реплики здесь — только личке владельца (CrossChannel).
        val cross = crossFor(app, job, owner, upTo.last().at, dictionary, agentNames, installedAt)
        // Заявки прошлого ответа без опоры — последней строкой хвоста, ближе к реплике.
        val claimNote = claims.found?.let { SelfClaim.note(it) }
        val speech = GateLink.activeBotId()?.let {
            runCatching { SpeechMonitor.meter(upTo, GateTelegram.userKey(it).id, installedAt, dictionary) }
                .getOrElse { "Своя речь · не посчиталась" }
        }
        threads[job.tallyKey] = ChatThread.meterLine(chatName, window, moved, head, tail, dictionary != null, hhmm, previous = previous) +
            " · по теме из истории: ${related.size} · ${conditions.meter()} · обещаний этого чата: ${promised?.size ?: "не прочитались"} · $body · ${cross.second}" + (speech?.let { "\n$it" } ?: "")

        // В группе нет общей подсказки вида «Имя — владелец». Роль у каждой строки своя.
        val ownerSignature = if (job.place == Place.DIRECT && owner?.key == job.sender)
            window.lines.last().signature else null
        val place = ChatFeed.placeLine(job.place == Place.DIRECT, job.chatTitle, ownerSignature)
        val selfLines = ChatFeed.selfLines(engine.wallFor())
        val note = ChatFeed.prochnostNote(readRaw.last().text, upTo.filter { it.isAgent }.map { it.text }, selfLines)
        val headText = head?.let { ChatThread.headText(it, hhmm) } ?: previous?.let { ChatThread.previousText(it, hhmm, ::day) }

        // Детектор порчи грузит и экран, но служба после комы поднимается без
        // экрана — без этой строки порча в чате молча не проверялась бы.
        // Загружен — второй раз не грузится.
        withContext(Dispatchers.IO) { WordDamageHolder.load { app.assets.open(WordDamageHolder.ASSET) } }
        if (WordDamageHolder.damage == null) return Generated(null, WordDamageHolder.meterLine())

        // Записи памяти этого хода — по границе чата (ChatRecall). Не прочитались —
        // ход идёт без них, строка экрана говорит почему.
        val question = ChatFeed.question(window)
        val turnsOfWindow = ChatFeed.history(window)
        val requestedCopy = ChatFeed.requestedAnswer(window, conditionAuthor, job.place == Place.DIRECT)
        var progress = DialogueProgress.chat(window, conditionAuthor, job.place == Place.GROUP, turnsOfWindow)
        val earlier = ChatThread.contextNote(related, conditions)
        val previousForCuriosity = turnsOfWindow.lastOrNull()?.agentContent
        // Тема и обещания берутся из одного диалога. Сны и пробелы экрана сюда не передаются.
        val ownsDialog = job.place == Place.DIRECT && owner?.key == job.sender && !job.senderIsBot
        val canAsk = ownsDialog && note == null && CuriosityFollowUp.mayAsk(question, previousForCuriosity)
        if (canAsk && !promised.isNullOrEmpty()) loadCuriosityLexicon(app)
        val gap = if (!canAsk) null else CuriosityAsk.decideGap(
            Gaps.of(turnsOfWindow.map { Gaps.Turn(it.question, it.agentContent, -1) }),
            question, previousForCuriosity, awaitingDream = false,
        )
        val gapAsk = (gap as? CuriosityAsk.GapDecision.Ask)?.gap
        val promiseFollowUp = if (!canAsk || gapAsk != null || claimChecker == null) null else {
            val store = CuriosityFollowUpStore(app)
            CuriosityFollowUp.promise(question, previousForCuriosity, promised.orEmpty(), now) {
                store.offered(job.tallyKey, it)
            }
        }
        val curiosityLine = gapAsk?.let(CuriosityAsk::gapLine) ?: promiseFollowUp?.let(CuriosityFollowUp::promiseLine)
        val forgePlace = when {
            job.place == Place.GROUP -> BuildSelfDescription.ForgePlace.GROUP
            owner?.key == job.sender -> BuildSelfDescription.ForgePlace.OWNER
            else -> BuildSelfDescription.ForgePlace.DIRECT
        }
        val forgeHint = BuildSelfDescription.chatForgeHint(question, forgePlace,
            groupLinks = job.place == Place.GROUP && ChatPrefs.groupLinks(app) != null)
        val tailBlock = listOfNotNull(cross.first, tail?.let(ChatThread::tailText), insist, promisedText, claimNote,
            curiosityLine, forgeHint).joinToString("\n")
        val recall = recallFor(app, job, window, question, owner, dictionary, chatName, now, claimChecker, speakers)
        // Описание ночи — первым в том же сообщении агента, что записи хода, как
        // на экране строка о ночи стоит перед записями (ConversationJournal.messagesFor).
        val night = nightFor(
            app, ChatRecall.scope(job.place == Place.DIRECT, owner?.key == job.sender),
            addressOf(window, question, now), readRaw.filter { it.id >= window.startId }, chatName, now,
        )
        recalls[job.tallyKey] = buildString {
            append(recall.meter).append('\n').append(night.meter)
            if (ownsDialog) {
                val reason = when {
                    gapAsk != null -> "предложено уточнить пробел этого чата"
                    promiseFollowUp != null -> "предложена сверка обещания"
                    !canAsk -> "реплика не даёт повода для вопроса"
                    else -> (gap as? CuriosityAsk.GapDecision.Refuse)?.reason ?: "нет повода"
                }
                append("\nЛюбопытство: ").append(reason)
            }
        }
        val remembered = listOfNotNull(night.line, recall.message).joinToString("\n\n").ifEmpty { null }

        // Лента чата для лестницы ответа (AnswerLadder): запрос — окно чата,
        // ходы для мер перехвата — ответы агента в окне. Первый ответ можно
        // оставить запасным, пока в нём не обнаружена порча или подмена лиц.
        var chosen: String? = null
        var sentFirst = false
        val ribbon = object : AnswerLadder.Ribbon {
            override fun history() = turnsOfWindow
            override fun requestedAnswer() = requestedCopy
            override fun prefer(current: String, other: String) = progress?.prefer(current, other) == true
            override fun theirWords() = ForeignSelf.theirWords(recall.message)
            override fun currentText(question: String) = ChatFeed.currentText(window, job.lineId, job.sender.id)
            override fun speakerText(question: String) = readRaw.asSequence()
                .filter { it.id >= window.startId && !it.isAgent && it.sender == job.sender.id }
                .filter { it.id == job.lineId || it.ring == AddressSorter.Ring.TO_AGENT.name }
                .toList().takeLast(4).joinToString("\n") { it.text }
            override fun messages(without: Set<Int>): List<Pair<String, String>> {
                val visible = ChatFeed.without(window, without)
                if (progress == null && without.isNotEmpty())
                    progress = DialogueProgress.chat(window, conditionAuthor, job.place == Place.GROUP, turnsOfWindow, without)
                val context = progress?.chatNote(earlier, without, visible.chars) ?: earlier
                return ChatFeed.messages(visible, place, headText, tailBlock, note, remembered,
                    earlierConditions = context)
            }
            override fun stableMessages(without: Set<Int>) =
                if (without.isEmpty()) ChatFeed.stableMessages(messages(without), recall = remembered != null) else null
            override fun close(answer: String, rejected: String?) {
                chosen = answer
            }
            override fun hide(reason: String, first: String, rejected: List<ConversationJournal.Rejected>) {
                chosen = first.substringBefore(Glance.CALL_OPEN).trimEnd()
                sentFirst = true
            }
        }

        // Числа обсчёта — первого прохода: в нём обсчитан сам чат, а следующие
        // проходы (доска, перехват) берут почти всё готовым. Читаются, когда
        // первый проход уже кончился — перед вторым или после хода, — под замком
        // хода, пока их не сменил чужой запрос (ChatTurnMeter).
        var metered = false
        var firstReached = false
        fun meterFirst() {
            if (metered) return
            metered = true
            val at = hhmm(System.currentTimeMillis())
            evals[job.tallyKey] = if (firstReached) {
                val b = runCatching { engine.getLastDecodeBreakdown() }.getOrNull()
                ChatTurnMeter.evalLine(chatName, at, b?.promptTokens ?: 0L, b?.promptUs ?: 0L, engine.promptReuseReport(), b?.let(EvalCores::of))
            } else ChatTurnMeter.noEvalLine(chatName, at)
            points[job.tallyKey] = "Снимок чата ($chatName, $at): перед ответом — ${engine.chatLiftReport ?: "не поднимался"}"
            engine.chatSaveReport?.let { (key, line) -> saves[key] = line }
        }
        val limitMs = com.uroboros.safety.DeviceSafetyWatchdog.HARD_TIMEOUT_MS
        val turn = ReplyBudget.TelegramTurn(limitMs, SystemClock::elapsedRealtime)
        val ladder = AnswerLadder(
            object : AnswerLadder.Engine {
                override fun generate(messages: List<Pair<String, String>>, dryAgainst: String?, stableMessages: Int?, first: Boolean): Flow<GenerationEvent> {
                    if (!first) meterFirst()
                    return engine.generateChatFlow(messages, ANSWER_TOKENS, job.tallyKey, stableMessages,
                        dryAgainst, turn::expired).onEach { e ->
                        if (first && (e is GenerationEvent.Token || e is GenerationEvent.Metrics)) firstReached = true
                    }
                }
                override val lastEnd: GenerationEnd get() = engine.lastGenerationEnd
                override val lastDryFed: Int get() = engine.lastDryFed
                override val wallText: String? get() = engine.wallText
            },
            ANSWER_TOKENS,
        )

        // Доска чата — на момент взгляда; что на ней и почему — у GlanceDesk.
        val desk: suspend () -> String = {
            val records = runCatching {
                withContext(Dispatchers.IO) { MemoryDatabase.getInstance(app).stickerDao().count() }
            }.getOrNull()
            val w = ProcessObjects.get(app).watchdog
            GlanceDesk.of(
                GlanceDesk.Readings(
                    body = BodyLine.of(w.power.value, w.zone.value),
                    records = records,
                    speed = speeds[job.tallyKey],
                    promises = ChatPromises.deskLines(promised, ::day),
                ),
                GlanceDesk.Trust.OUTSIDE,
            )
        }

        // Слово о приборах в вопросе — доска сразу (Glance, «ДОСКА ПО СЛОВУ
        // ВОПРОСА»), но слово — просьба, а не приказ: перед показом код
        // спрашивает gate — сторож, как у долгой работы, и занятость уха и
        // голоса. Отказ назван строкой в хвосте ответа (ChatTurnMeter),
        // не молчанием.
        val ran = ladder.run(
            ribbon, question, desk,
            halt = { haltReason(app) },
            deskFirst = Glance.asksInstruments(ribbon.currentText(question)),
            deskGate = {
                Glance.deskByWordRefusal(
                    watchdogRefusal = watchdogRefusal(app),
                    generationRunning = engine.activity.busy,
                    voiceSpeaking = AgentVoice.speaking,
                    micRecording = MicRecorder.isRecording,
                )
            },
        )
        meterFirst()
        val tookMs = turn.elapsedMs
        // Только в местную диагностику Врат. В текст для отправки не входит.
        val sample = ReplyBudget.sample(ANSWER_TOKENS, ran.metrics?.tokensEvaluated,
            ran.metrics?.tokensPredicted, ran.firstTokenAtMs, tookMs,
            limitMs, if (turn.exhausted) GenerationEnd.WATCHDOG_TIMEOUT else ran.generationEnd,
            ran.glanced || ran.intercept != null)
        val timeout = "исчерпано общее время ответа с повторами"
        val said = ChatTurnMeter.ladderNote(ran, sentFirst && ran.rejectedFirstCanBeSent) +
            (if (turn.exhausted) " · $timeout" else "") +
            "\n" + replyMeter.record(engine.loadFingerprint, sample)
        ran.haltedBy?.let { return Generated(null, "лестница остановлена — $it", tookMs, said) }
        ran.failure?.let { return Generated(null, "движок: ${it.message ?: it.javaClass.simpleName}", tookMs, said) }
        // Первая попытка оборвана (сторож, сбой) — ответа нет: оборванный текст
        // показывает не то, что модель хотела сказать.
        if (ran.generationEnd != GenerationEnd.COMPLETED) return Generated(null,
            if (turn.exhausted) "проход прерван" else engine.getGenerationEndReport(), tookMs, said)
        if (ran.hidden && !ran.rejectedFirstCanBeSent) {
            if (turn.exhausted) return Generated(null, "нет проверенного ответа", tookMs, said)
            return Generated(com.uroboros.llm.ReplyLanguage.stub(ribbon.currentText(question)), null, tookMs, said, stub = true)
        }
        ran.metrics?.let { speeds[job.tallyKey] = String.format(Locale.ROOT, "%.1f", it.tokensPerSecond) }
        val text = TgWords.cut(chosen.orEmpty())
        if (text.isEmpty()) {
            return Generated(null, if (ran.glanced) "глянул на приборы, после доски ответа нет" else "модель не выдала ни знака", tookMs, said)
        }
        if (!ran.hidden && !ran.glanced && conditionAuthor != null && text == ran.kept) {
            val repeat = ran.intercept?.takeIf { it.replaced }?.cause as? AnswerLadder.Cause.Repeat
            com.uroboros.llm.ChoiceMeter.telegram.record(conditionAuthor, window.lines.last().text,
                text, job.place == Place.GROUP, repeat?.without.orEmpty(),
                progress?.applied ?: ChoiceTrace.Support.PLAIN) {
                ChatFeed.choiceHistory(window, conditionAuthor)
            }
        }
        return Generated(text, null, tookMs, said, recall.records, night.line, promiseFollowUp)
    }

    /**
     * Записи памяти хода: сообщение агента для модели (null — подавать
     * нечего), строка экрана врат и тексты поданных записей — они ложатся в
     * ленту чатов рядом с ответом (llm.ChatLine.recall).
     */
    private class Recall(val message: String?, val meter: String, val records: List<String> = emptyList())

    /** Своя речь хода: найденное к вопросу, лучшее первым, и часть строки экрана врат о ней. */
    private class OwnFound(val said: List<OwnSpeech.Said>, val serviceDropped: Int, val asked: Boolean, val meter: (fed: Int) -> String)

    /**
     * Своя речь агента для этого хода — по той же границе чата, что записи
     * (gate.ChatOwnSpeech): ответы в чатах, а владельцу в личке ещё и
     * сказанное на экране (архив ленты и открытая лента — в окне чата модель
     * их не видит). Ищется на вопрос к агенту или просьбу вспомнить, как на
     * экране. Не прочиталась — ход идёт без неё, строка говорит почему.
     * Поправки на дрейф показаний (nav.Drift) здесь нет.
     */
    private suspend fun ownSpeechFor(
        app: Context,
        job: Job,
        window: ChatFeed.Window,
        scope: ChatRecall.Scope,
        topic: String,
        asked: Boolean,
        owner: ChatPrefs.Owner?,
        claims: SelfClaim.Checker?,
        speakers: GroupSpeakers?,
    ): OwnFound {
        if (!asked) return OwnFound(emptyList(), 0, false) { ChatOwnSpeech.meter(false, null, 0, 0, 0, 0) }
        return try {
            val objects = ProcessObjects.get(app)
            val lines = ChatDatabase.getInstance(app).chatLineDao().readLast(readRings, ChatOwnSpeech.READ_LINES)
                .asReversed().map(ChatPromises::lineOf)
            val viewer = ChatOwnSpeech.Viewer(
                scope, job.tallyKey, job.sender.id, window.lines.filter { it.isAgent }.map { it.text }.toSet(),
            )
            val inChats = ChatOwnSpeech.turns(lines, viewer, owner?.key?.id, ChatFeed.selfLines(objects.llmEngine.wallFor()), speakers)
            val onScreen = if (scope != ChatRecall.Scope.OWNER) emptyList() else {
                val store = objects.turns.store
                val archive = store.readArchive().orEmpty().map { row ->
                    OwnSpeech.Turn(
                        answer = row.agentContent,
                        question = row.question,
                        records = store.recordTexts(row),
                        at = Coordinates.turnTime(row.at, row.question, row.archivedAt) { null }.at,
                        serviceBlocks = store.serviceBlocks(row),
                        dreamNote = row.dreamNote,
                    )
                }
                val open = objects.turns.journal.history().map { turn ->
                    OwnSpeech.Turn(
                        answer = turn.agentContent,
                        question = turn.question,
                        records = turn.records.map { it.text },
                        at = turn.at,
                        serviceBlocks = EchoCheck.serviceBlocks(turn),
                        dreamNote = turn.dreamNote,
                    )
                }
                ChatOwnSpeech.screenTurns(archive + open)
            }
            // Ход с выдумкой о себе своей речью не читается (dream.SelfClaim).
            val sifted = OwnSpeech.sift((onScreen + inChats).let { claims?.mark(it) ?: it })
            val found = OwnSpeech.search(sifted.said, topic)
            val fromChats = sifted.said.count { it.where != ChatOwnSpeech.ON_SCREEN }
            OwnFound(found, sifted.serviceDropped, true) { fed ->
                ChatOwnSpeech.meter(true, null, sifted.said.size, fromChats, found.size, fed)
            }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            OwnFound(emptyList(), 0, true) { ChatOwnSpeech.meter(true, t.javaClass.simpleName, 0, 0, 0, 0) }
        }
    }

    /**
     * Строка между каналами для этого хода (CrossChannel): текст модели (null —
     * нечего или не положено) и строка прибора. Чужому чату ленты не читаются
     * вовсе. Сбой чтения ход не роняет: ход идёт без строки, прибор говорит почему.
     */
    private suspend fun crossFor(
        app: Context,
        job: Job,
        owner: ChatPrefs.Owner?,
        now: Long,
        dictionary: LemmaDictionary?,
        agentNames: List<String>,
        installedAt: Long?,
    ): Pair<String?, String> {
        val viewer = if (ChatRecall.scope(job.place == Place.DIRECT, owner?.key == job.sender) == ChatRecall.Scope.OWNER)
            CrossChannel.Viewer.OWNER_DM else CrossChannel.Viewer.OTHER
        if (viewer == CrossChannel.Viewer.OTHER) return null to CrossChannel.meter(CrossChannel.Result.NotAllowed, null, ::clock)
        return try {
            val objects = ProcessObjects.get(app)
            val rows = ChatDatabase.getInstance(app).chatLineDao().readLast(readRings, ChatOwnSpeech.READ_LINES).asReversed()
            val chats = CrossChannel.chatPlaces(rows, owner?.key?.id)
            val store = objects.turns.store
            val screen = CrossChannel.screenPlace(
                store.readArchive().orEmpty().map { Triple(it.question, it.agentContent, it.at) } +
                    objects.turns.journal.history().map { Triple(it.question, it.agentContent, it.at) },
            )
            val hereLastAt = chats.firstOrNull { it.key == job.tallyKey }?.lines
                ?.lastOrNull { !it.isAgent && it.id < job.lineId }?.at
            val result = CrossChannel.find(viewer, job.tallyKey, hereLastAt, now, chats + screen, dictionary, agentNames, installedAt)
            val text = (result as? CrossChannel.Result.Fed)?.let { CrossChannel.text(viewer, it.seen, now) }
            text to CrossChannel.meter(result, null, ::clock)
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            null to CrossChannel.meter(null, t.javaClass.simpleName, ::clock)
        }
    }

    /** Слова людей в окне до текущей реплики — для адреса вопроса и просьбы вспомнить. */
    private fun earlierWords(window: ChatFeed.Window): List<ChatFeed.Line> {
        val asked = window.lines.takeLastWhile { !it.isAgent }
        return window.lines.dropLast(asked.size).filter { !it.isAgent }
    }

    /**
     * Адрес вопроса этого хода (Coordinates.addressInRibbon) — одно место для
     * записей и описания ночи. Порог тишины — разговорный (ChatFeed.
     * CONVERSATION_SILENCE_MS): пока разговор чата жив, наследование адреса
     * живёт с ним, а не с часом экранного эпизода — час обрывал его раньше
     * самого разговора, и безличное «А про чай?» после паузы в пару часов
     * теряло адрес «владелец» и записи о себе с ним.
     */
    private fun addressOf(window: ChatFeed.Window, question: String, now: Long): Coordinates.Address =
        Coordinates.addressInRibbon(
            earlierWords(window).map { it.text to it.at }, question, now,
            silenceMs = ChatFeed.CONVERSATION_SILENCE_MS,
        )

    /** Сверка прошлого ответа в чате: заявки без опоры (null — не сверялось) и почему не сверялось. */
    private class Claims(val found: List<SelfClaim.Unsupported>?, val why: String?)

    /**
     * Заявки о себе в прошлом ответе агента в этом чате (dream.SelfClaim). [shown]
     * — строки окна, [current] — номер строки, на которую отвечаем. Окно — строки
     * людей до ответа и записи ответа (почему так — SelfClaim.Turn); слова
     * собеседника — того, кому был ответ; описание ночи — поданное до него в окне.
     */
    private fun claimsFor(read: Result<SelfClaim.Checker?>, shown: List<ChatLine>, current: Long): Claims {
        val checker = read.getOrElse { return Claims(null, "память не прочиталась (${it.javaClass.simpleName})") }
            ?: return Claims(null, SelfClaimReader.NO_DICTIONARY)
        // Строка молчания (Silence.RING) в телеграм не уходила — это не ответ.
        val previous = shown.lastOrNull { it.isAgent && it.id < current && it.ring == null }
            ?: return Claims(null, "прошлого ответа в окне чата нет")
        return try {
            Claims(
                checker.unsupported(
                    SelfClaim.Turn(
                        answer = previous.text,
                        at = previous.at,
                        theirWords = shown.filter { !it.isAgent && it.id < previous.id && it.sender == previous.replyTo }.map { it.text },
                        window = shown.filter { !it.isAgent && it.id < previous.id }.map { it.text } + ChatOwnSpeech.unpack(previous.recall),
                        dreamNote = shown.lastOrNull { it.isAgent && it.id <= previous.id && it.dreamNote != null }?.dreamNote,
                        person = previous.replyTo,
                    )
                ),
                null,
            )
        } catch (t: Throwable) {
            Claims(null, "сверка сорвалась (${t.javaClass.simpleName})")
        }
    }

    /** Описание ночи этого хода: строка модели (null — не подаётся) и строка экрана врат. */
    private class NightNote(val line: String?, val meter: String)

    /**
     * Описание последней ночи — по правилу dream.DreamTopic.chatRefusal: только
     * в личке владельца и на вопрос к агенту, раз на окно чата. Поданное
     * ложится в строку ответа (llm.ChatLine.dreamNote), по ней же счёт за
     * сутки. [shown] — строки окна этого чата. Ночь не прочиталась — ход идёт
     * без описания, строка экрана говорит почему.
     */
    private suspend fun nightFor(
        app: Context,
        scope: ChatRecall.Scope,
        address: Coordinates.Address,
        shown: List<ChatLine>,
        chatName: String,
        now: Long,
    ): NightNote {
        val told = shown.filter { it.isAgent && it.dreamNote != null }
        val toldToday = DreamTopic.toldWithinDay(told.map { it.at }, now)
        val ownerDirect = scope == ChatRecall.Scope.OWNER
        if (!ownerDirect) {
            return NightNote(null, DreamTopic.meter(toldToday, DreamTopic.NOT_OWNER_DIRECT, chatName))
        }
        return try {
            val db = MemoryDatabase.getInstance(app)
            val night = withContext(Dispatchers.IO) { db.dreamDao().lastNight() }
            val thought = night?.let { withContext(Dispatchers.IO) { db.conclusionDao().lastAcceptedText(it.nightAt) } }
            val candidate = DreamTopic.line(DreamTopic.load(night?.dreamTopics), thought)
            val refusal = DreamTopic.chatRefusal(
                candidate,
                ownerDirect = true,
                toAgent = address == Coordinates.Address.AGENT,
                alreadyInChat = told.any { it.dreamNote == candidate },
                stored = night?.dreamTopics,
            )
            val fed = if (refusal == null) candidate else null
            NightNote(fed, DreamTopic.meter(toldToday + (if (fed != null) 1 else 0), refusal, chatName))
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            NightNote(null, DreamTopic.meter(toldToday, "последняя ночь не прочиталась (${t.javaClass.simpleName})", chatName))
        }
    }

    /**
     * Что память даёт этому ходу — по границе чата ([ChatRecall]): владельцу
     * в личке — круг, как на экране (тот же вызов и те же подписи,
     * memory.RecallLines); остальным — узкий отбор из дозволенного. Сбой
     * чтения ход не роняет: ответ идёт без записей.
     *
     * Запись из прошлого разговора чата подписывается так (номера разговоров
     * для подписи: 0 — до начала нынешнего, 1 — нынешний): начало разговора —
     * как у окна (ChatFeed, «РАЗГОВОР»).
     *
     * Ход владельца считается обращением к памяти, как ход на экране: записи
     * получают касание и прогрев (HourglassMemory.getContextWithSummary), и
     * строка «Касания:» экрана показывает этот ход, если он был последним.
     */
    private suspend fun recallFor(
        app: Context,
        job: Job,
        window: ChatFeed.Window,
        question: String,
        owner: ChatPrefs.Owner?,
        dictionary: LemmaDictionary?,
        chatName: String,
        now: Long,
        claims: SelfClaim.Checker?,
        speakers: GroupSpeakers?,
    ): Recall = try {
        val scope = ChatRecall.scope(job.place == Place.DIRECT, owner?.key == job.sender)
        val conversationStart = window.opened?.at ?: window.lines.first().at
        val shown = if (scope == ChatRecall.Scope.GROUP) emptyList() else ChatRecall.shownTexts(window.lines, owner?.key?.id)
        val earlier = earlierWords(window)
        val address = addressOf(window, question, now)
        // Своя речь — на вопрос к агенту или просьбу вспомнить (gate.ChatOwnSpeech).
        val recallPlan = RecallRequest.plan(question, earlier.map { it.text }, dictionary, address)
        val own = ownSpeechFor(
            app, job, window, scope, RecallRequest.topicText(question, recallPlan),
            address == Coordinates.Address.AGENT || recallPlan != null, owner, claims, speakers,
        )
        fun ownLines(seated: Int) = own.said.take(seated).map {
            ProvenanceLabels.ownSpeechForModel(it.sentence, it.at, now, where = it.where)
        }
        // Портрет собеседника — первым из записей хода, как на экране (gate.ChatPortrait).
        val portrait = portraitFor(app, scope, job, question, owner, dictionary, now, conversationStart, chatName)
        if (scope == ChatRecall.Scope.OWNER) {
            val found = ProcessObjects.get(app).mediator.getContextWithSummary(
                purpose = RetrievalPurpose.ANSWERING_USER,
                query = question,
                limit = DolmenCircle.circleSeats(portrait.lines.size),
                recentQuestions = earlier.map { it.text },
                excludedTexts = shown + portrait.records,
                previousAnswer = window.lines.lastOrNull { it.isAgent }?.text,
                address = address,
                seats = DolmenCircle.circleSeats(portrait.lines.size),
                ownSpeechFound = if (own.asked) own.said.size else null,
                ownSpeechServiceDropped = own.serviceDropped,
            )
            val lines = found.stickers.mapNotNull {
                RecallLines.of(
                    it, address, RetellHolder.table, now, if (it.createdAt < conversationStart) 0 else 1, 1,
                    ownerKey = owner?.key?.id,
                )?.text
            }
            val mine = ownLines(found.ownSpeechSeated)
            Recall(
                ChatPortrait.message(portrait, lines + mine),
                ChatRecall.ownerMeter(chatName, lines.size, found.circle) + " · " + own.meter(mine.size) + "\n" + portrait.meter,
                portrait.texts + found.stickers.map { it.content },
            )
        } else {
            val dao = MemoryDatabase.getInstance(app).stickerDao()
            val pool = withContext(Dispatchers.IO) {
                if (scope == ChatRecall.Scope.PERSON) dao.saidBy(job.sender.id, ChatRecall.POOL) else dao.saidIn(job.tallyKey, ChatRecall.POOL)
            }.filter { ChatRecall.visible(scope, it, job.sender.id, job.tallyKey) && it.content !in portrait.records }
            val mine = ownLines(ChatOwnSpeech.NARROW_SEATS)
            val seats = ChatRecall.NARROW_SEATS - mine.size
            val picked = if (scope == ChatRecall.Scope.GROUP)
                ChatRecall.pickInGroup(question, pool, dictionary, window.lines, owner?.key?.id, seats)
            else ChatRecall.pick(question, pool, dictionary, shown, seats)
            val lines = picked.map {
                ChatRecall.narrowLine(it, scope, now, it.createdAt < conversationStart, owner?.key?.id, owner?.name, speakers = speakers)
            }
            Recall(
                ChatPortrait.message(portrait, lines + mine),
                ChatRecall.narrowMeter(chatName, scope, pool.size, lines.size) + " · " + own.meter(mine.size) + "\n" + portrait.meter,
                portrait.texts + picked.map { it.content },
            )
        }
    } catch (c: CancellationException) {
        throw c
    } catch (t: Throwable) {
        Recall(null, ChatRecall.failedMeter(chatName, t.javaClass.simpleName))
    }

    /**
     * Портрет собеседника этого хода (gate.ChatPortrait) — по границе чата.
     * Сбой чтения памяти ход не роняет: ход идёт без портрета, строка экрана
     * врат говорит почему.
     */
    private suspend fun portraitFor(
        app: Context,
        scope: ChatRecall.Scope,
        job: Job,
        question: String,
        owner: ChatPrefs.Owner?,
        dictionary: LemmaDictionary?,
        now: Long,
        conversationStart: Long,
        chatName: String,
    ): ChatPortrait.Fed {
        if (ChatPortrait.personOf(scope, job.sender.id) == null) {
            return ChatPortrait.of(scope, job.sender.id, emptyList(), null, null, question, null, null, emptyMap(), now, conversationStart, chatName)
        }
        return try {
            // Таблица разворота — её грузит экран; служба после комы поднимается без экрана.
            withContext(Dispatchers.IO) { RetellHolder.load { app.assets.open(RetellHolder.ASSET) } }
            val db = MemoryDatabase.getInstance(app)
            val (records, night) = withContext(Dispatchers.IO) {
                val all = db.stickerDao().getAll()
                all to FactsReader.read(db, all)
            }
            val ownerKey = owner?.key?.id
            val ownerName = if (scope == ChatRecall.Scope.OWNER) NameClaim.of(records, ownerKey = ownerKey).found?.name else null
            ChatPortrait.of(
                scope, job.sender.id, records, ownerKey, ownerName, question, dictionary, RetellHolder.loaded, night.marks,
                now, conversationStart, chatName, night.outdated,
            )
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            ChatPortrait.Fed(emptyList(), emptyList(), emptyList(), Portrait.Reason.NONE, false, null, "Портрет ($chatName): не посчитался — ${t.javaClass.simpleName}")
        }
    }

    /** Загрузить последнюю выбранную модель, если её нет; null — готово, иначе причина. */
    private suspend fun ensureModel(app: Context, objects: ProcessObjects.Held): String? {
        val engine = objects.llmEngine
        if (engine.isLoaded) return null
        val uri = ModelPrefs.lastModelUri(app) ?: return "модель не выбрана"
        if (uri == failedUri) return "модель не загрузилась — снова попробую после выбора модели или комы"
        val parsed = Uri.parse(uri)
        if (!engine.loadModelFromUri(parsed)) {
            failedUri = uri
            return "модель не загрузилась"
        }
        return null
    }

    /**
     * Отправить [text] ответом на сообщение задания: ворота с согласием, пауза
     * чата, канал, строка ленты. null — ушло; иначе причина. [records] —
     * тексты записей памяти, поданных модели в этот ход; [dreamNote] — поданное
     * описание ночи.
     */
    private suspend fun send(
        app: Context,
        job: Job,
        text: String,
        provenance: ActionProvenance,
        records: List<String> = emptyList(),
        dreamNote: String? = null,
    ): String? {
        val sent = sendReply(app, job.chatId, text, job.messageId, job.thread, provenance, replyJob = job)
        sent.failure?.let { return it }
        val now = System.currentTimeMillis()
        me?.id?.let { meId ->
            ChatDatabase.getInstance(app).chatLineDao().insert(
                ChatLine(
                    chat = job.chat, thread = job.thread, messageId = sent.messageId ?: 0L,
                    sender = GateTelegram.userKey(meId).id, name = "агент", signature = "", isBot = true, isAgent = true,
                    text = text, ring = null, replyTo = job.sender.id, at = now, place = job.place.name,
                    reason = if (provenance == ActionProvenance.CODE && text == ChatReply.ASK_TEXT)
                        ChatAddress.askReason(job.messageId) else ChatAddress.responseReason(job.messageId),
                    recall = ChatOwnSpeech.pack(records),
                    dreamNote = dreamNote,
                )
            )
        }
        if (job.voiceInput) {
            val voiceStatus = when {
                !ChatPrefs.voiceReplies(app) -> "не отправлен — голосовые ответы выключены"
                sent.messageId == null || sent.messageId <= 0 -> "не отправлен — Telegram не подтвердил отправку текста"
                else -> voiceReply(app, job, text, sent.messageId)
            }
            voiceOutcomes[job.tallyKey] = "Голос: $voiceStatus"
            GateLink.note("Голос (${job.chatTitle ?: job.chat}): $voiceStatus")
            if (voiceStatus.startsWith("не отправлен — ") && sent.messageId != null && sent.messageId > 0) {
                val reason = voiceStatus.removePrefix("не отправлен — ").let {
                    if (it.length > 1000) it.take(1000) + "…" else it
                }
                val notice = sendReply(
                    app = app,
                    chatId = job.chatId,
                    text = "Голосовой ответ не отправлен — $reason",
                    messageId = sent.messageId,
                    thread = job.thread,
                    provenance = ActionProvenance.CODE,
                    botId = job.taskTarget?.botId,
                    replyJob = job,
                )
                notice.failure?.let { GateLink.note("Причина отказа голосового ответа не отправлена: $it") }
            }
        }
        return null
    }

    /** Голосовой выход — только после подтверждённой отправки текста. */
    private suspend fun voiceReply(app: Context, job: Job, kept: String, textMessageId: Long): String {
        val zone = ProcessObjects.get(app).watchdog.zone.value
        when (val decision = AudioGate.of(zone, speaking = true)) {
            AudioGate.Decision.Allow -> Unit
            is AudioGate.Decision.Refuse -> return "молчу — ${decision.reason}"
        }
        val (ogg, refusal) = voiceOgg(app, kept)
        if (ogg == null) return "не отправлен — ${refusal ?: "кодек не вернул Ogg"}"
        val sent = sendReply(
            app = app,
            chatId = job.chatId,
            text = "",
            messageId = textMessageId,
            thread = job.thread,
            provenance = ActionProvenance.MODEL_OUTPUT,
            stillAllowed = { ChatPrefs.consent(app) != null && ChatPrefs.voiceReplies(app) },
            botId = job.taskTarget?.botId,
            voiceBytes = ogg,
            replyJob = job,
        )
        sent.failure?.let { return "не отправлен — $it" }
        return if (sent.messageId != null && sent.messageId > 0) "отправлен" else "не отправлен — Telegram не подтвердил отправку голосового"
    }

    /** TTS, ресемплинг, Opus и Ogg; каждый отказ становится видимой причиной. */
    private fun voiceOgg(app: Context, kept: String): Pair<ByteArray?, String?> {
        val phrases = Speech.phrases(kept)
        if (phrases.isEmpty()) return null to "в ответе нет фраз для синтеза"
        val engine = try {
            AgentVoice.engine(app)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return null to "движок речи отказал: ${e.javaClass.simpleName}"
        } ?: return null to "движок речи не готов"

        val chunks = ArrayList<FloatArray>(phrases.size)
        var sampleCount = 0L
        for (phrase in phrases) {
            val spoken = try {
                engine.speak(phrase) { Thread.currentThread().isInterrupted }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return null to "синтез ${engine.name} отказал: ${e.javaClass.simpleName}"
            }
            spoken.reason?.let { return null to "синтез ${engine.name}: $it" }
            if (spoken.samples.isEmpty()) return null to "синтез ${engine.name} не вернул PCM"
            if (spoken.sampleRate != Resample.SOURCE_RATE) {
                return null to "синтез ${engine.name} вернул ${spoken.sampleRate} Гц вместо ${Resample.SOURCE_RATE} Гц"
            }
            val chunk = try {
                Resample.to48k(spoken.samples)
            } catch (e: IllegalArgumentException) {
                return null to "ресемплер отказал: ${e.message ?: "неверный PCM"}"
            }
            sampleCount += chunk.size
            if (sampleCount > Int.MAX_VALUE) return null to "голосовой ответ слишком длинный"
            chunks += chunk
        }

        val pcm = FloatArray(sampleCount.toInt())
        var offset = 0
        for (chunk in chunks) {
            chunk.copyInto(pcm, offset)
            offset += chunk.size
        }
        return when (val encoded = OpusMediaCodecEncoder.encode(pcm)) {
            is OpusEncoder.Result.Refused -> null to encoded.why
            is OpusEncoder.Result.Encoded -> try {
                Ogg.writeOpus(encoded.head, encoded.tags, encoded.frames, OpusEncoder.FRAME_SAMPLES) to null
            } catch (e: IllegalArgumentException) {
                null to "сборка Ogg отказала: ${e.message ?: "неверные пакеты"}"
            }
        }
    }

    /** Один уже сохранённый ход. Обычное разрешение отвечать не покрывает этот запрос. */
    internal suspend fun sendFirst(
        app: Context, route: OwnerFirst, turn: Long, text: String, pending: suspend () -> Boolean,
    ): String = withContext(Dispatchers.IO) {
        route.refusal(ChatPrefs.first(app), turn, text)?.let { return@withContext "не отправил — $it" }
        val sent = sendLock.withLock {
            val grant = ChatPrefs.firstConsent(app, route)
                ?: return@withContext "разрешение снято"
            val verdict = GatedAction.evaluate(app, ActionRequest(
                type = ActionType.SEND_MESSAGE, requestedBy = route.component, confirmedBy = grant.id,
                provenance = ActionProvenance.MODEL_OUTPUT, crossesDeviceBoundary = true, isReversible = false,
            ), grant)
            if (verdict.result != GateResult.ALLOW) return@withContext "ворота — ${verdict.reason}"
            val since = System.currentTimeMillis() - (lastSent[route.owner] ?: 0L)
            if (since < SEND_GAP_MS) delay(SEND_GAP_MS - since)
            if (!pending()) return@withContext "ход уже сменился или получен ответ"
            if (EmergencyStop.isActive() || com.uroboros.move.MoveState.holdReason(app) != null ||
                watchdogRefusal(app) != null || ChatPrefs.first(app) != route)
                return@withContext "отправка остановлена или разрешение изменилось"
            GateLink.sendText(route.owner, text, null, null, disablePreview = true, botId = route.bot)
                .also { if (it.failure == null) lastSent[route.owner] = System.currentTimeMillis() }
        }
        // После обрыва неизвестно, принял ли сервер сообщение. Повторять нельзя.
        val id = sent.messageId?.takeIf { it > 0 } ?: return@withContext "отправка не подтверждена, без повтора"
        try {
            val tracked = ChatPrefs.rememberFirst(app, route, turn, id)
            ChatDatabase.getInstance(app).chatLineDao().insert(ChatLine(
                chat = GateTelegram.chatKey(route.owner).id, thread = null, messageId = id,
                sender = GateTelegram.userKey(route.bot).id, name = "агент", signature = "",
                isBot = true, isAgent = true, text = text, ring = null, reason = "написал первым",
                replyTo = null, at = System.currentTimeMillis(), place = Place.DIRECT.name,
            ))
            if (tracked) "отправил в личку владельца" else "отправил, ответ отслеживать не удалось"
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            "отправил, ошибка записи в ленту телеграма"
        }
    }

    private suspend fun staleReason(app: Context, job: Job): String? {
        val dao = ChatDatabase.getInstance(app).chatLineDao()
        val newer = dao.countAfter(job.chat, job.thread, job.lineId)
        return ChatReply.staleReason(System.currentTimeMillis() - job.atMs, newer)
    }

    private suspend fun sendReply(
        app: Context, chatId: Long, text: String, messageId: Long, thread: Long?,
        provenance: ActionProvenance, disablePreview: Boolean = false, stillAllowed: () -> Boolean = { true },
        botId: Long? = null, file: Pair<String, ByteArray>? = null, voiceBytes: ByteArray? = null,
        quoteStart: Int? = null,
        replyJob: Job? = null,
    ): GateLink.TextSent = sendLock.withLock {
        val consent = ChatPrefs.consent(app)
        val verdict = GatedAction.evaluate(
            app,
            ActionRequest(
                type = ActionType.SEND_MESSAGE,
                requestedBy = REQUESTED_BY,
                confirmedBy = consent?.id,
                provenance = provenance,
                crossesDeviceBoundary = true,
                isReversible = false,
            ),
            consent,
        )
        if (verdict.result != GateResult.ALLOW) return@withLock GateLink.TextSent(null, "ворота: " + verdict.reason)
        val since = System.currentTimeMillis() - (lastSent[chatId] ?: 0L)
        if (since < SEND_GAP_MS) delay(SEND_GAP_MS - since)
        // За время генерации, озвучки или паузы перед отправкой ветка могла уйти.
        if (replyJob != null) {
            staleReason(app, replyJob)?.let { return@withLock GateLink.TextSent(null, it) }
            if (EmergencyStop.isActive() || ChatPrefs.consent(app)?.id != consent?.id)
                return@withLock GateLink.TextSent(null, "отправка остановлена или разрешение изменилось")
        }
        if (!stillAllowed()) return@withLock GateLink.TextSent(null, "разрешение изменилось")
        require(file == null || voiceBytes == null) { "document and voice cannot share one send" }
        val sent = when {
            voiceBytes != null -> GateLink.sendVoice(chatId, voiceBytes, messageId, thread, botId)
            else -> GateLink.sendText(chatId, text, messageId, thread, disablePreview, botId, file, quoteStart)
        }
        if (sent.failure == null) lastSent[chatId] = System.currentTimeMillis()
        sent
    }

    // --- Прибор ---

    /** Собрать строки экрана заново. Зовётся после каждого события. */
    fun refresh(context: Context) {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        val out = ArrayList<String>()
        val d = direct.get()
        val g = group.get()
        out += if (d + g == 0) "Слова: сообщений не было (с запуска службы)"
        else "Слова: личка $d · группы $g · последнее ${lastAt?.let(::clock) ?: "?"}"
        reviveLine?.let { out += it }
        out += ChatPrefs.consent(app, now)?.let { "Отвечать в телеграме: разрешено без срока (снять — кнопка «Отвечать»)" }
            ?: "Отвечать в телеграме: не разрешено (кнопка «Отвечать» вверху справа)"
        out += ChatPrefs.owner(app)?.let { "Владелец в телеграме: ${it.name} (${it.key.id})" }
            ?: "Владелец в телеграме: не отмечен (кнопка «Мой тг» вверху справа)"
        out += "Писать первым в телеграме — ${ChatPrefs.firstStatus(app)} (кнопка «Первым»)"
        val names = ChatPrefs.names(app)
        out += if (names.isEmpty()) "Имена агента: не объявлены — в группах по имени не сортирую (кнопка «Имена»)"
        else "Имена агента: ${names.joinToString(", ")}"
        out += "Ссылки (телеграм): открыто ${linkOpened.get()} · не открылось ${linkFailed.get()} · запрещено правилами ${linkDenied.get()}"
        out += ChatPrefs.groupLinks(app, now)?.let { "Ссылки в группах: разрешено без срока (снять — кнопка «Ссылки» вверху справа)" }
            ?: "Ссылки в группах: не разрешено (кнопка «Ссылки» вверху справа)"
        // Прибор выученного белого списка (CrawlSources): ноль отличает «ссылок не
        // было» от «механизм молчит» — растущее число видно и без открытия поиска.
        out += "Источники из ссылок: ${CrawlSources.learned().size} сайтов (обход идёт и по ним)"
        out += privacyLine(me)
        val groups = ChatPrefs.selected(app)
        out += "Вопросы группам · " + when {
            groups.isEmpty() -> "выключены"
            else -> "веток ${groups.size} · $groupNote"
        }
        // Перехват порчи в ответах чата (AnswerLadder) стоит на этом детекторе:
        // не загружен — порча не проверяется, и это видно здесь, а не молчит.
        out += WordDamageHolder.meterLine()
        for ((key, v) in tallies.entries.sortedBy { it.key }) {
            out += v.second.meterLine(v.first, names)
            answers[key]?.let { out += it }
            voiceOutcomes[key]?.let { out += it }
            evals[key]?.let { out += it }
            threads[key]?.let { out += it }
            recalls[key]?.let { out += it }
            claimLines[key]?.let { out += it }
            points[key]?.let { out += it }
            saves[key]?.let { out += "Снимок чата (${v.first}): последняя запись — $it" }
        }
        _status.value = out
    }
}
