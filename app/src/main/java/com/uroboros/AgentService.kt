package com.uroboros

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.uroboros.gate.ChatQuiet
import com.uroboros.gate.link.ChatLink
import com.uroboros.gate.link.ChatPrefs
import com.uroboros.gate.link.GateLink
import com.uroboros.initiative.CuriositySource
import com.uroboros.initiative.FirstOfSources
import com.uroboros.initiative.GapCuriosity
import com.uroboros.initiative.GapSource
import com.uroboros.initiative.SelfGapSource
import com.uroboros.initiative.TellSource
import com.uroboros.initiative.NightSource
import com.uroboros.initiative.InitiativeDecision
import com.uroboros.initiative.InitiativeSource
import com.uroboros.initiative.InitiativeTally
import com.uroboros.initiative.InitiativeTallyStore
import com.uroboros.llm.AdapterFile
import com.uroboros.llm.ChatDatabase
import com.uroboros.llm.ConversationTimes
import com.uroboros.llm.ConversationTurns
import com.uroboros.llm.GenerationEnd
import com.uroboros.memory.ActionProvenance
import com.uroboros.memory.ActionRequest
import com.uroboros.memory.ActionType
import com.uroboros.initiative.StudySession
import com.uroboros.memory.EmergencyStop
import com.uroboros.memory.GateResult
import com.uroboros.memory.GatedAction
import com.uroboros.memory.evaluate
import com.uroboros.memory.MemoryDatabase
import com.uroboros.memory.dream.DreamPlot
import com.uroboros.memory.dream.DreamRunner
import com.uroboros.memory.dream.RoomTransactor
import com.uroboros.memory.dream.Conclusion
import com.uroboros.memory.dream.ConclusionStep
import com.uroboros.memory.nav.LemmaHolder
import com.uroboros.memory.dream.DreamTopicStep
import com.uroboros.memory.dream.FactAgingStep
import com.uroboros.memory.dream.FactMarkStep
import com.uroboros.memory.dream.RecordChunkStep
import com.uroboros.llm.RecordChunkStore
import com.uroboros.memory.dream.DreamWeaver
import com.uroboros.memory.dream.Mirror
import com.uroboros.memory.dream.MirrorStep
import com.uroboros.memory.dream.MirrorPending
import com.uroboros.memory.dream.NightStart
import com.uroboros.memory.dream.NightSteps
import com.uroboros.memory.dream.SelfLine
import com.uroboros.memory.dream.SelfLineStep
import com.uroboros.memory.dream.SelfGapReader
import com.uroboros.memory.dream.SleepDecision
import com.uroboros.memory.dream.SleepPressure
import com.uroboros.memory.judge.JudgeLauncher
import com.uroboros.memory.judge.JudgeRunStatus
import com.uroboros.memory.judge.CourtScreen
import com.uroboros.memory.judge.SelfJudgeDecision
import com.uroboros.safety.MemoryWatch
import com.uroboros.safety.StallWatch
import com.uroboros.safety.SafetyZone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Тело агента: служба переднего плана, в которой агент живёт постоянно, и в ней
 * же долгие прогоны. Пока она работает, Android не выгружает процесс.
 *
 * ЖИВЁТ ВСЕГДА. Служба поднимается экраном при каждом его показе, после
 * загрузки телефона и после установки новой сборки ([BootReceiver]), а убитая
 * системой — поднимается снова сама (START_STICKY). Смерть службы — кома
 * агента; сколько раз она прерывалась, считает [AgentLife].
 *
 * САМА СЛУЖБА НАЧИНАЕТ СОН И СУД. Раз в минуту бодрствования она спрашивает,
 * пора ли спать (правила и пороги — в [SleepDecision]), и если пора — проходит
 * ночь сама, с отметкой «уснул сам». Сон не проходит через ворота действий и
 * аварийным стопом не останавливается: он только читает записи и считает.
 *
 * Сразу за сном, той же минутой, — шаги ночи: строка о себе, зеркало и выводы
 * для последней ночи, у которой их ещё нет (повод и условия — в [NightSteps]).
 * Им нужна модель, но не зарядка: заход короткий. Так ночь без кнопки
 * получает всё то же, что ночь по кнопке, — сон дешёвый и идёт при любом
 * заряде, а шаги доделываются, когда модели можно.
 *
 * Следом — пора ли судить (условия — в [SelfJudgeDecision]).
 * Суд начинается строго: на зарядке, в тишине, когда есть что судить. Модели
 * нет — служба загружает последнюю выбранную сама: после комы экран может не
 * открыться до утра, а суд нужен именно ночью. Сняли с зарядки — суд
 * останавливается; человек написал — суд уступает разговору ([yield]).
 * Разговор в телеграме держит сон, шаги ночи и суд той же меркой тишины, что
 * разговор на экране (gate.ChatQuiet); начатые самим агентом суд и шаги ночи
 * ему уступают, разбор по кнопке — нет (gate.link.ChatLink).
 * Разобранное не теряется: прогон продолжаемый, пара без вердикта достанется
 * следующему. Отчёт самостоятельного прогона — строка в уведомлении, а не
 * итог на экране: экран в это время показывает разговор.
 *
 * САМА СЛУЖБА ЗАГОВАРИВАЕТ ПЕРВОЙ. Третьей проверкой той же минуты — пора ли
 * написать владельцу самой (условия — в [InitiativeDecision], что сказать —
 * у источника, [InitiativeSource]). Модель грузится так же, как для суда;
 * следом поднимается лента ([ConversationTurns.resumeSaved]). Ход — тот же
 * [ConversationTurns.run], что у экрана; сообщение уходит уведомлением в
 * отдельный канал через ворота действий. Итог — строка «Первым:» в шторке
 * экрана ([initiativeLine]).
 *
 * Выключить тело может только человек: «Остановить» в настройках приложения
 * Android.
 *
 * ДВЕ ЗАЩИТЫ, И ОНИ НЕ ЗАМЕНЯЮТ ДРУГ ДРУГА. Служба с уведомлением не даёт
 * системе убить процесс. Блокировка сна (WakeLock) не даёт уснуть процессору:
 * без неё процесс жив, уведомление висит, а вычисление стоит, потому что
 * телефон с погасшим экраном ушёл в глубокий сон. Каждая закрывает свою
 * смерть, и по отдельности они выглядят исправными.
 *
 * WakeLock берётся на время прогона, а не на жизнь службы, и отпускается в
 * finally. Держать процессор без работы значит сжигать заряд впустую: живая
 * служба при погасшем экране спит вместе с процессором, и это верно.
 *
 * ДВЕ РАБОТЫ ЗА ОДИН ЗАПУСК, И УСЛОВИЯ У НИХ РАЗНЫЕ. Сначала ночной проход сна
 * (см. [DreamRunner]), потом разбор памяти судьёй. Сну не нужны ни модель, ни
 * сторож, ни отсутствие аварийного стопа: он только читает записи и считает.
 * Поэтому [whyCannotStart] спрашивается ПОСЛЕ сна и решает только судьбу
 * судьи — иначе незагруженная модель отменяла бы и сон, которому она не нужна.
 *
 * С кнопки за судьёй идёт третий шаг — строка о себе ([SelfLineStep]). Условия
 * у него те же, что у судьи, кроме «разбор уже идёт» ([whyModelCannotRun]); не
 * стартовал судья — нет и шага. Итог шага дописывается в строку ночи. Следом
 * за ним, при тех же условиях, — зеркало ([MirrorStep]), за зеркалом — выводы
 * из снов ([ConclusionStep]).
 *
 * Отказ судьи не теряется: он приходит на экран итогом прогона вместе с тем,
 * что приснилось. Экран поэтому сам условия судьи не спрашивает — иначе ночь
 * без судьи проходила бы вовсе без сна.
 *
 * Повторный запуск поверх идущего прогона ничего не меняет.
 *
 * Ход виден в уведомлении: сколько пар разобрано и когда была последняя. Если
 * время последней пары перестало двигаться, прогон стоит, хотя уведомление
 * висит; различить это по одному факту «уведомление есть» нельзя.
 *
 * ЧЕГО НЕ УМЕЕТ.
 *  - Не запускается по расписанию и не будит процессор: всё, что служба
 *    делает сама, случается, когда телефон проснулся по своей причине. Минута
 *    между проверками сна — минута бодрствования процессора, а не часов на
 *    стене: при погасшем экране проверка может ждать долго, и агент уснёт
 *    позже, чем мог бы. Это промах в безвредную сторону.
 *  - Не спасает от прошивки, которая убивает фоновые приложения сама: на MIUI
 *    приложению нужны «Автозапуск» и батарея «Без ограничений».
 *  - На Android 13 и новее без разрешения на уведомления работает, но в шторке
 *    не видна. Разрешение здесь не спрашивается.
 *  - Цикл TOTE по-прежнему живёт на экране и обрывается вместе с ним.
 *  - Суд, уступивший разговору, начнётся снова только после новой тишины —
 *    на паузе живого разговора он не начинается.
 *  - Остановка во время сна (первые миллисекунды прогона) не даёт отчёта: сон
 *    так короток, что попасть в него нажатием почти нельзя.
 *  - Пока идёт ход первым, проверки сна, шагов ночи и суда ждут: все идут
 *    одним циклом, одна за другой.
 */
class AgentService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    /** Текст уведомления сейчас; им же служба отвечает на каждый повторный запуск. */
    private var currentText = LIVING_TEXT

    /** Идёт разбор — от него зависит заголовок уведомления. */
    private var working = false

    /** Когда поднялось это тело: от него считается тишина, если генераций не было. */
    private var bodyStartedAt = 0L

    /** Итог последней проверки сна словами — для уведомления. */
    private var sleepLine = "Сон: первая проверка через минуту."

    /**
     * Последний сон, начатый самим агентом, словами. Живёт в памяти процесса;
     * после комы его здесь нет, но ночь с отметкой «уснул сам» видна в «Снах».
     */
    private var lastSelfSleep: String? = null

    /**
     * Одна ночь за раз. Ручной разбор и самостоятельный сон идут в одной
     * службе, и два прохода разом записали бы две ночи над одной памятью.
     */
    private val nightLock = Mutex()

    /** Итог последней проверки суда словами — для уведомления. */
    private var judgeLine = "Суд: первая проверка через минуту."

    /** Итог последнего самостоятельного прогона словами; после комы его нет. */
    private var lastSelfJudge: String? = null

    /** Итог последней проверки шагов ночи словами — для уведомления. */
    private var stepsLine = NightSteps.HEAD + "первая проверка через минуту."

    /** Итог последнего захода шагов ночи словами; после комы его нет. */
    private var lastNightSteps: String? = null

    /** Одна неисправная модель не должна поочерёдно запускать суд и шаги ночи. */
    private val nightRetry = NightSteps.Retry()

    /** Идущий прогон — заход шагов ночи; см. [startNightSteps]. */
    private var stepsRun = false

    /** Ночь идущего захода шагов и его итог одной строкой — для [end]. */
    private var stepsNightAt = 0L
    private var stepsSummary: String? = null

    /** До какого момента суд отдыхает после прошлого прогона, мс. */
    private var restUntil = 0L

    /**
     * Отпечаток памяти, при котором судить было нечего. Пока память та же,
     * проверка очереди не повторяется: она перебирает пары и не бесплатна.
     */
    private var nothingToJudgeAt: String? = null

    /** Идущий прогон начат самим агентом, а не кнопкой. */
    private var selfRun = false

    /** Идущий прогон обрывается, чтобы уступить разговору. */
    private var yielding = false

    /** Почему самостоятельный прогон оборван не по своим причинам; null — не оборван. */
    private var stopNote: String? = null

    /**
     * Когда начался идущий суд, мс. Пишется и сбрасывается теперь из прогона,
     * который идёт в [Dispatchers.Default], а читается на главном
     * ([onDestroy]), — оттого @Volatile.
     */
    @Volatile
    private var judgeStartedAt: Long? = null

    /** Отчёт судьи идущего прогона; null — до судьи не дошло. Для строки конца ([SelfJudgeDecision.endHeadline]). */
    @Volatile
    private var judgedReport: String? = null

    // На личной стороне готовая мысль по-прежнему предшествует сырой связи.
    // Общий вопрос после перерыва не вытесняет ни один конкретный повод.
    private val initiativeSource: FirstOfSources by lazy {
        val turns = ProcessObjects.get(applicationContext).turns
        FirstOfSources(
            sources = listOf(
                SelfGapSource(turns, SelfGapReader(applicationContext, turns.store)),
                TellSource(applicationContext),
                NightSource(applicationContext, turns),
                CuriositySource(applicationContext),
            ),
            study = study,
            // Та же оценка, что в ConversationTurns.gate. Проверка под замком остаётся обязательной.
            fits = { line -> turns.journal.shortage(line, null) == null },
        )
    }

    private val study by lazy { StudySession(applicationContext) }

    private val mirrorPending by lazy {
        val ledger = getSharedPreferences("mirror_pending", android.content.Context.MODE_PRIVATE)
        MirrorPending({ ledger.getString("receipt", null) }, { stamp ->
            ledger.edit().putString("receipt", stamp).apply()
        })
    }
    private val conversationTimes by lazy { ConversationTimes(applicationContext) }

    /**
     * Модель, которая не загрузилась, чтобы написать первым. Пока выбрана она
     * же, служба ради сообщения грузить её снова не пытается: загрузка —
     * гигабайты и десятки секунд, и повторять её раз в минуту значило бы греть
     * телефон впустую. Живёт в памяти процесса: выбор другой модели или кома
     * снимают запрет.
     */
    private var initiativeFailedUri: String? = null

    /**
     * Приписка о доставке последнего сообщения первым: когда написано и что не
     * так с уведомлением. Живёт в памяти процесса — после комы сообщение в
     * ленте, а судьба уведомления уже не важна.
     */
    private var deliveryNote: Pair<Long, String>? = null

    /** Блокировка сна на время хода первым; у разбора своя, см. [acquireWakeLock]. */
    private var turnWakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        // Отметка подъёма — до всего остального: если дальше что-то упадёт,
        // счёт комы всё равно покажет, что служба пыталась жить.
        AgentLife.recordStart(applicationContext)
        bodyStartedAt = System.currentTimeMillis()
        _alive.value = true
        lastSelfJudge = JudgeRunStatus.line(applicationContext, running = false, clock = ::clock)
        // Счёт за сутки — с диска сразу: до первой проверки (через минуту)
        // шторка показывает его, а не «не прочитан».
        runCatching {
            _initiativeTallyLines.value = InitiativeTally.meter(tallyStore.read(), System.currentTimeMillis())
        }
        scope.launch { sleepLoop() }
        // Память телефона: замер раз в 15 с и выгрузка модели по сигналу (safety.MemoryPressure).
        scope.launch { MemoryWatch.run(applicationContext) }
        // Простои процесса: свой поток отметок (safety.StallWatch).
        StallWatch.start(applicationContext)
        // Канал врат живёт, пока живо тело: опрос телеграма (gate.link.GateLink).
        GateLink.start(applicationContext, scope)
    }

    /**
     * Проверка сна раз в минуту бодрствования, пока живо тело. Сорвавшаяся
     * проверка — строка в уведомлении, а не смерть цикла: следующая попытка
     * через минуту.
     */
    private suspend fun sleepLoop() {
        while (true) {
            delay(SLEEP_CHECK_MS)
            // Переезд (move.MoveState): ни сна, ни ночи, ни суда, ни «пишу
            // первым» — память должна остаться той, что уехала или едет.
            val moveHold = com.uroboros.move.MoveState.holdReason(applicationContext)
            if (moveHold != null) {
                showSleepLine("Не сплю: $moveHold.")
                continue
            }
            try {
                checkSleep()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                showSleepLine("Проверка сна сорвалась: ${t.javaClass.simpleName}: ${t.message ?: "без пояснения"}.")
            }
            // Каждая проверка — отдельной попыткой: сорвавшаяся не должна
            // отменять следующие. Шаги ночи — сразу за сном: уснул сам — в эту
            // же минуту и доделывает ночь, если модели можно.
            try {
                checkNightSteps()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                showStepsLine(NightSteps.HEAD + "проверка сорвалась: ${t.javaClass.simpleName}: ${t.message ?: "без пояснения"}.")
            }
            try {
                checkJudge()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                showJudgeLine("Проверка суда сорвалась: ${t.javaClass.simpleName}: ${t.message ?: "без пояснения"}.")
            }
            val checked = try {
                checkInitiative()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                _initiativeLine.value = "Первым: не пишу — проверка сорвалась: " +
                    "${t.javaClass.simpleName}: ${t.message ?: "без пояснения"}"
                Checked(InitiativeTally.Outcome.CHECK_FAILED)
            }
            tallyInitiative(checked)
            try {
                ChatLink.discuss(applicationContext)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                _initiativeLine.value = "Проверка обсуждения прервана · ${failure.javaClass.simpleName}"
            }
            // Без собственного таймера и пробуждения. После обычных работ тела.
            try {
                if (study.enabled()) {
                    _studyLine.value = study.tick(ProcessObjects.get(applicationContext)) {
                        !working && job?.isActive != true && !nightLock.isLocked
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                _studyLine.value = "сбой проверки · ${e.javaClass.simpleName}"
            }
        }
    }

    /**
     * Итог одной проверки «пишу первым» для счёта за сутки ([InitiativeTally]).
     * [why] — причина «нечего сказать» словами источника.
     */
    private class Checked(val outcome: InitiativeTally.Outcome, val why: String? = null)

    private val tallyStore by lazy { InitiativeTallyStore(applicationContext) }

    /**
     * Добавить итог проверки в счёт за сутки. Сорвавшаяся запись счёта — не
     * повод ронять цикл: строка счёта просто не обновится.
     */
    private fun tallyInitiative(checked: Checked) {
        runCatching {
            val now = System.currentTimeMillis()
            val state = InitiativeTally.add(tallyStore.read(), now, checked.outcome, checked.why)
            tallyStore.write(state)
            _initiativeTallyLines.value = InitiativeTally.meter(state, now)
        }
    }

    /** Отказ проверки как итог для счёта. */
    private fun InitiativeCheck.checked(): Checked {
        val r = refusal ?: return Checked(InitiativeTally.Outcome.NOTHING_TO_SAY)
        return Checked(InitiativeTally.Outcome.of(r.kind), inputs.sourceRefusal)
    }

    /** Всё, из чего решается «написать первым»: входы, повод и прочитанные времена. */
    private class InitiativeCheck(
        val inputs: InitiativeDecision.Inputs,
        val offer: InitiativeSource.Offer?,
        val times: ConversationTimes.Snapshot?,
    ) {
        val refusal: InitiativeDecision.Refusal? = InitiativeDecision.check(inputs)
    }

    private suspend fun initiativeTimes(): ConversationTimes.Snapshot {
        val times = conversationTimes.read()
        return times.withReply(ChatPrefs.firstReply(applicationContext, times.initiative?.moment))
    }

    private suspend fun initiativeCheck(): InitiativeCheck {
        val objects = ProcessObjects.get(applicationContext)
        val engine = objects.llmEngine
        val watchdog = objects.watchdog
        val turns = objects.turns
        val times = runCatching { initiativeTimes() }
        val snapshot = times.getOrNull()
        val now = ConversationTimes.now(applicationContext)
        val inputs = InitiativeDecision.Inputs(
            running = working || job?.isActive == true || nightLock.isLocked,
            emergencyStop = EmergencyStop.isActive(),
            powerKnown = watchdog.zoneObservation().powerLastAtMs != null,
            watchdogRefusal = watchdog.longRunBlockReason(),
            // Замок хода — тоже занятость: экран может вести ход или
            // поднимать ленту, ещё не дойдя до движка.
            engineBusy = engine.activity.busy || turns.busy.value,
            timesUnreadable = times.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName },
            ownerReplyAt = snapshot?.ownerReplyAt,
            lastInitiativeAt = snapshot?.initiative?.at,
            now = now.at,
            measuredSilenceMs = snapshot?.owner?.silenceUntil(now),
            waitingForReply = snapshot?.waiting,
            sourceRefusal = null,
            modelChosen = ModelPrefs.lastModelUri(applicationContext) != null,
        )
        if (InitiativeDecision.check(inputs) != null) {
            return InitiativeCheck(inputs, null, snapshot)
        }
        val offer = runCatching { initiativeSource.offer(GapSource(turns, inputs.silenceMs)) }.getOrElse {
            InitiativeSource.Offer.Silent("не прочиталось, что сказать (${it.javaClass.simpleName})")
        }
        return InitiativeCheck(inputs.copy(sourceRefusal = (offer as? InitiativeSource.Offer.Silent)?.reason), offer, snapshot)
    }

    /** Показать строку «Первым:» по итогу проверки. */
    private fun showInitiative(refusal: String?, times: ConversationTimes.Snapshot?) {
        val last = times?.initiative
        _initiativeLine.value = InitiativeDecision.meter(
            refusal = refusal,
            lastInitiativeAt = last?.at,
            what = last?.what,
            ownerReplyAt = times?.ownerReplyAt,
            waitingForReply = times?.waiting == true,
            note = deliveryNote?.takeIf { it.first == last?.at }?.second,
        )
    }

    /**
     * Пора ли написать первым. Порядок — как у суда: условия, загрузка модели,
     * подъём ленты, и после них условия спрашиваются заново: загрузка шла
     * десятки секунд, и за это время владелец мог заговорить.
     */
    private suspend fun checkInitiative(): Checked {
        val first = initiativeCheck()
        first.refusal?.let {
            showInitiative(it.words, first.times)
            return first.checked()
        }
        val objects = ProcessObjects.get(applicationContext)
        val modelUri = ModelPrefs.lastModelUri(applicationContext) ?: return Checked(InitiativeTally.Outcome.NO_MODEL)
        val engine = objects.llmEngine

        if (!engine.isLoaded) {
            if (modelUri == initiativeFailedUri) {
                showInitiative("модель не загрузилась — снова попробую после выбора модели или комы", first.times)
                return Checked(InitiativeTally.Outcome.LOAD_FAILED)
            }
            _initiativeLine.value = "Первым: загружаю модель, чтобы написать"
            val uri = Uri.parse(modelUri)
            if (!engine.loadModelFromUri(uri)) {
                initiativeFailedUri = modelUri
                showInitiative("модель не загрузилась", first.times)
                return Checked(InitiativeTally.Outcome.LOAD_FAILED)
            }
        }

        // Лента поднимается следом за моделью: без загруженной модели
        // сохранённую ленту не с чем сверить (отпечаток загрузки).
        if (objects.turns.journal.isEmpty) {
            val resumed = objects.turns.resumeSaved()
            if (resumed is ConversationTurns.Resume.Refused) {
                showInitiative("разговор с диска не поднят: ${resumed.reason}", first.times)
                return Checked(InitiativeTally.Outcome.TURN_FAILED)
            }
        }

        val second = initiativeCheck()
        second.refusal?.let {
            showInitiative(it.words, second.times)
            return second.checked()
        }
        val say = second.offer as? InitiativeSource.Offer.Say ?: return second.checked()
        return Checked(if (speak(say, objects)) InitiativeTally.Outcome.WROTE else InitiativeTally.Outcome.TURN_FAILED)
    }

    /**
     * Ход первым: строка источника вместо реплики владельца, пустой вопрос,
     * ответ — сообщение агента. Ход — только через [ConversationTurns.run].
     *
     * Время реплики владельца здесь НЕ ставится: реплики владельца не было, и
     * отметка сняла бы ожидание ответа сразу после вопроса. Автозаписи в
     * память у служебной строки тоже нет: это не речь владельца.
     */
    private suspend fun speak(say: InitiativeSource.Offer.Say, objects: ProcessObjects.Held): Boolean {
        _initiativeLine.value = "Первым: пишу — ${say.what}"
        val telegram = runCatching { ChatPrefs.first(applicationContext) }.getOrNull()
        var sentAt: ConversationTimes.Moment? = null
        var sentFailure: String? = null
        var neutral = false
        acquireTurnWakeLock()
        val outcome = try {
            objects.turns.run(
                content = say.line,
                question = "",
                records = emptyList(),
                dreamNote = say.dreamNote,
                forPublication = { answer ->
                    GapCuriosity.forPublication(answer, say.gapQuestion).also { neutral = it != answer }
                },
                afterSend = {
                    val stamp = ConversationTimes.now(applicationContext)
                    sentAt = stamp
                    runCatching { say.onSent(stamp.at) }.onFailure { sentFailure = it.javaClass.simpleName }
                },
            )
        } finally {
            releaseTurnWakeLock()
        }

        val ran = when (outcome) {
            ConversationTurns.Outcome.JournalFull -> {
                showInitiative("лента заполнена — закрыть её может только владелец", null)
                return false
            }
            is ConversationTurns.Outcome.TooLong -> {
                showInitiative("строка не влезает в остаток ленты: ${outcome.contentChars} зн. из ${outcome.maxChars}", null)
                return false
            }
            is ConversationTurns.Outcome.Ran -> outcome
        }
        // Ход скрыт (ConversationJournal.Hidden): годного ответа нет, в ленту и в
        // уведомление не идёт ничего. Проверка раньше «ни знака»: токены были.
        if (ran.hidden) {
            showInitiative("не написал: годного ответа без повтора и порчи нет — ход скрыт", null)
            return false
        }
        if (!ran.appended) {
            showInitiative(
                "модель не выдала ни знака" + (ran.failure?.let { " (сбой: ${it.javaClass.simpleName})" } ?: ""),
                null,
            )
            return false
        }

        val stamp = sentAt ?: ConversationTimes.now(applicationContext)
        val at = stamp.at
        conversationTimes.noteInitiative(stamp, say.what + if (neutral) " · убран неподтверждённый срок" else "")
        val appendFailure = runCatching { say.onAppended() }.exceptionOrNull()?.javaClass?.simpleName
        // Оборванное сообщение в ленте остаётся, как у экрана, но уведомлением
        // не уходит: обрывок, присланный на телефон, читался бы как целое.
        val delivery = if (ran.failure == null && ran.generationEnd == GenerationEnd.COMPLETED) {
            // Уходит то, что легло в ленту, а не первая попытка (Outcome.Ran.kept).
            val text = checkNotNull(ran.kept)
            val local = deliver(text, ActionProvenance.MODEL_OUTPUT)
            val remote = if (telegram == null) null else try {
                ChatLink.sendFirst(applicationContext, telegram, at, text) {
                    val times = initiativeTimes()
                    times.initiative?.at == at && times.waiting
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                "не удалось подтвердить отправку (${error.javaClass.simpleName})"
            }
            listOfNotNull(local, remote?.let { "Telegram — $it" }).takeIf { it.isNotEmpty() }?.joinToString(" · ")
        } else {
            "уведомления нет: ${objects.llmEngine.getGenerationEndReport()} Сообщение в ленте"
        }
        deliveryNote = listOfNotNull(
            delivery,
            sentFailure?.let { "отметка «спрошен» не записана — $it" },
            appendFailure?.let { "подхват ответа не настроен — $it" },
        ).takeIf { it.isNotEmpty() }?.let { at to it.joinToString(" · ") }
        showInitiative(null, runCatching { initiativeTimes() }.getOrNull())
        return true
    }

    /**
     * Уведомление с сообщением агента — через ворота действий, чтобы в журнале
     * действий остался след: и разрешённого, и отказанного.
     *
     * Поля запроса задаёт код, а не текст модели: сообщение локальное (граница
     * устройства не пересекается), показанное уведомление не отменить
     * (необратимо), текст задан кодом или моделью. Аварийный стоп ворота проверяют
     * первыми.
     *
     * @return приписка для прибора, если уведомление не ушло; null — ушло.
     */
    private suspend fun deliver(text: String, origin: ActionProvenance): String? {
        val verdict = GatedAction.evaluate(
            applicationContext,
            ActionRequest(
                type = ActionType.SEND_MESSAGE,
                requestedBy = "AgentService: пишет первым",
                provenance = origin,
                crossesDeviceBoundary = false,
                isReversible = false,
            ),
        )
        if (verdict.result != GateResult.ALLOW) return "уведомление не отправлено: ${verdict.reason}"
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (!nm.areNotificationsEnabled()) return "уведомления приложения выключены в системе — сообщение в ленте"
        return runCatching { nm.notify(FIRST_NOTIFICATION_ID, firstNotification(text)) }
            .exceptionOrNull()?.let { "уведомление не отправлено: ${it.javaClass.simpleName}" }
    }

    /**
     * Своё уведомление в своём канале, а не строка в «Работе агента»: там
     * сообщение утонуло бы в строках о сне и суде. Нажатие открывает экран с
     * лентой, где сообщение уже лежит.
     */
    private fun firstNotification(text: String): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(FIRST_CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(FIRST_CHANNEL_ID, "Агент пишет первым", NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
        val open = PendingIntent.getActivity(
            this, FIRST_NOTIFICATION_ID,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, FIRST_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle("Агент")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
    }

    /**
     * Ход при погасшем экране без блокировки сна стоял бы: процессор уснул бы
     * посреди выдачи. Срок — страховка на случай, если finally не отработает.
     */
    private fun acquireTurnWakeLock() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        turnWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "uroboros:agent-first").apply {
            setReferenceCounted(false)
            acquire(WAKE_LOCK_MARGIN_MS)
        }
    }

    private fun releaseTurnWakeLock() {
        turnWakeLock?.let { if (it.isHeld) it.release() }
        turnWakeLock = null
    }

    /**
     * Отказ телеграма для проверок суда, шагов ночи и сна: лента чатов
     * читается один раз, порог подставляет решающий (см. gate.ChatQuiet).
     * Сбой чтения — тоже отказ: начинают они строго.
     */
    private suspend fun chatRefusalAt(now: Long): (Long) -> String? {
        val reading = try {
            ChatQuiet.reading(now, ChatDatabase.getInstance(applicationContext).chatLineDao().lastDialogAt(ChatQuiet.dialogRings))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            ChatQuiet.Reading.Failed(t.javaClass.simpleName)
        }
        return { needed -> ChatQuiet.refusal(reading, needed) }
    }

    /**
     * Пора ли судить самому. Порядок — от дешёвого к дорогому: условия без
     * чтения памяти ([SelfJudgeDecision]), затем «есть ли что судить» (чтение
     * базы и перебор пар), и только потом загрузка модели.
     */
    private suspend fun checkJudge() {
        val objects = ProcessObjects.get(applicationContext)
        val engine = objects.llmEngine
        val watchdog = objects.watchdog
        val now = System.currentTimeMillis()
        val quietSince = maxOf(engine.activity.lastEndedAtMs ?: 0L, bodyStartedAt)
        val modelUri = ModelPrefs.lastModelUri(applicationContext)

        SelfJudgeDecision.refusal(
            SelfJudgeDecision.Inputs(
                running = working || job?.isActive == true,
                emergencyStop = EmergencyStop.isActive(),
                powerKnown = watchdog.zoneObservation().powerLastAtMs != null,
                charging = watchdog.power.value.charging,
                watchdogRefusal = watchdog.longRunBlockReason(),
                engineBusy = engine.activity.busy || objects.turns.busy.value,
                quietMs = now - quietSince,
                restLeftMs = maxOf(restUntil - now, nightRetry.left(now)),
                modelChosen = modelUri != null,
                chatRefusal = chatRefusalAt(now),
            )
        )?.let {
            showJudgeLine("Не сужу: $it.")
            return
        }
        modelUri ?: return

        // Отпечаток состава очереди. Возврат пары из ручного суда снова
        // разрешает проверку очереди даже без изменений самих записей.
        val db = MemoryDatabase.getInstance(applicationContext)
        val records = db.stickerDao().getAll()
        val memoryPrint = "${records.size}:${records.maxOfOrNull { it.id }}:" +
            "${records.count { it.reviewPending }}:${records.count { it.rejectedAt != null }}:" +
            db.judgeTimeoutDao().held().joinToString { "${it.firstId}/${it.secondId}" }
        if (memoryPrint == nothingToJudgeAt) {
            showJudgeLine("Не сужу: судить нечего — память с прошлой проверки не менялась.")
            return
        }
        if (!JudgeLauncher(applicationContext, engine, watchdog) { ChatPrefs.owner(applicationContext)?.key?.id }.hasPending(modelUri)) {
            nothingToJudgeAt = memoryPrint
            showJudgeLine("Не сужу: в автоматической очереди новых пар нет.")
            return
        }

        // Пока читалась очередь, мог начаться разговор или другой прогон.
        if (chatRefusalAt(System.currentTimeMillis())(SelfJudgeDecision.QUIET_MS) != null ||
            working || job?.isActive == true || !watchdog.power.value.charging ||
            engine.activity.busy || objects.turns.busy.value || watchdog.longRunBlockReason() != null
        ) {
            showJudgeLine("Не сужу: пока проверялась очередь, условия изменились.")
            return
        }
        startNight(modelUri, SelfJudgeDecision.RUN_BUDGET_MS, dreamFirst = false, self = true)
    }

    /**
     * Пора ли доделать шаги последней ночи. Порядок — как у суда: условия без
     * модели ([NightSteps.refusal]), затем загрузка модели, затем переспрос
     * того, что могло измениться за загрузку.
     */
    private suspend fun checkNightSteps() {
        val objects = ProcessObjects.get(applicationContext)
        val engine = objects.llmEngine
        val watchdog = objects.watchdog
        val now = System.currentTimeMillis()

        val night = MemoryDatabase.getInstance(applicationContext).dreamDao().lastNight()
        if (night == null) {
            showStepsLine(NightSteps.HEAD + "ночей ещё не было.")
            return
        }
        val missing = NightSteps.missing(night)
        if (!missing.any) {
            showStepsLine(NightSteps.HEAD + "у ночи ${clock(night.nightAt)} сделаны.")
            return
        }
        val quietSince = maxOf(engine.activity.lastEndedAtMs ?: 0L, bodyStartedAt)
        val modelUri = ModelPrefs.lastModelUri(applicationContext)
        NightSteps.refusal(
            NightSteps.Inputs(
                running = working || job?.isActive == true || nightLock.isLocked,
                emergencyStop = EmergencyStop.isActive(),
                powerKnown = watchdog.zoneObservation().powerLastAtMs != null,
                watchdogRefusal = watchdog.longRunBlockReason(),
                engineBusy = engine.activity.busy || objects.turns.busy.value,
                quietMs = now - quietSince,
                restLeftMs = nightRetry.left(now, night.nightAt),
                modelChosen = modelUri != null,
                chatRefusal = chatRefusalAt(now),
            )
        )?.let {
            showStepsLine(NightSteps.HEAD + "у ночи ${clock(night.nightAt)} нет: ${missing.words()} — жду: $it.")
            return
        }
        modelUri ?: return

        // Загрузка принадлежит самому заходу. При отмене он же вернёт дневную роль.
        if (working || job?.isActive == true || nightLock.isLocked || engine.activity.busy ||
            objects.turns.busy.value || EmergencyStop.isActive() || watchdog.longRunBlockReason() != null) return
        startNightSteps(night.nightAt, missing)
    }

    /**
     * Заход шагов ночи [nightAt]: только недостающие ([missing]), в том же
     * порядке, что в ночи по кнопке ([startNight]). Идёт как самостоятельный
     * прогон: экран его ход не показывает, человек, написавший агенту,
     * заставляет его уступить ([yieldToConversation]), кнопка ночи в это время
     * отвечает «разбор уже идёт».
     *
     * Условия модели переспрашиваются перед каждым шагом — и порог заряда
     * сторожа вместе с ними: шаги идут без зарядки.
     */
    private fun startNightSteps(nightAt: Long, missing: NightSteps.Missing) {
        val objects = ProcessObjects.get(applicationContext)
        stepsRun = true
        selfRun = false
        yielding = false
        stopNote = null
        stepsNightAt = nightAt
        stepsSummary = null

        job = scope.launch {
            val db = MemoryDatabase.getInstance(applicationContext)
            val startedAt = System.currentTimeMillis()
            _state.value = RunState.Running(startedAt, done = 0, lastProgressAt = null, self = true)
            working = true
            val progress = "Доделываю ночь ${clock(nightAt)}: ${missing.words()}."
            currentText = progress
            updateNotificationText()

            val power = objects.watchdog.power.value
            val before = power.percent.takeIf { power.percentKnown }
            val why: () -> String? = {
                whyModelCannotRun(applicationContext) ?: objects.watchdog.longRunBlockReason()
            }
            val session = NightSteps.ModelSession()
            var restoreFailure: String? = null
            val report = try {
                acquireWakeLock(NightSteps.BUDGET_MS)
                val outcomes = arrayListOf(loadForNight(session, progress))
                recheckAutomaticNight(judge = false)
                if (missing.selfLine) {
                    outcomes += noteSelfLine(db, nightAt, SelfLineStep.run(db, objects.mediator::proposeSelfLine, objects.llmEngine) { why() })
                }
                if (missing.mirror) {
                    // Лента читается здесь, на главном потоке, как в ночи по кнопке.
                    val talk = objects.turns.lastTalk()
                    outcomes += noteMirror(db, nightAt, MirrorStep.run(db.mirrorDao(), objects.llmEngine, nightAt, talk, automatic = true, ledger = mirrorPending) { why() })
                }
                if (missing.conclusions) {
                    // Словарь для проверки выводов: экран мог не открываться с
                    // подъёма, а грузит его обычно он (LemmaHolder — один на процесс).
                    withContext(Dispatchers.IO) { LemmaHolder.load { assets.open(LemmaHolder.ASSET) } }
                    outcomes += noteConclusions(db, nightAt, ConclusionStep.run(db, objects.llmEngine, nightAt) { why() })
                }
                // Темы снов — после выводов (см. DreamTopicStep); шаг сам пишет
                // темы в строку ночи.
                if (missing.dreamTopics) {
                    outcomes += DreamTopicStep.run(db, objects.llmEngine, nightAt) { why() }
                }
                // Факты о собеседниках — после тем снов, на каждом заходе: шаг
                // размечает то, что ещё не размечено (см. FactMarkStep).
                outcomes += FactMarkStep.run(db, objects.llmEngine, ChatPrefs.owner(applicationContext)?.key?.id) { why() }
                // Устаревшее — сразу за разметкой: пары только из строк «факт» (см. FactAgingStep).
                withContext(Dispatchers.IO) { LemmaHolder.load { assets.open(LemmaHolder.ASSET) } }
                outcomes += FactAgingStep.run(db, objects.llmEngine, ChatPrefs.owner(applicationContext)?.key?.id, LemmaHolder.loaded) { why() }
                // Куски записей — последними и на дневной загрузке (см.
                // RecordChunkStep). Повторной подготовки в finally не будет.
                restoreFailure = backToDay(session)
                if (restoreFailure == null) outcomes += RecordChunkStep.run(RecordChunkStore.get(applicationContext), objects.llmEngine, System.currentTimeMillis()) { why() }
                // Шаг мог остановиться до первой пробы. Его итог в базе остался пустым.
                val last = db.dreamDao().lastNight()
                if (last != null && last.nightAt == nightAt && NightSteps.missing(last).any) {
                    nightRetry.unfinished(nightAt, System.currentTimeMillis())
                }
                stepsSummary = NightSteps.summary(outcomes)
                outcomes.joinToString("\n\n")
            } catch (failed: NightLoadFailed) {
                nightRetry.loadFailed(System.currentTimeMillis())
                NIGHT_LOAD_FAILED
            } catch (deferred: NightDeferred) {
                deferred.reason
            } catch (cancelled: CancellationException) {
                STOPPED_REPORT
            } catch (error: Exception) {
                nightRetry.unfinished(nightAt, System.currentTimeMillis())
                "Сбой шагов ночи: ${error.javaClass.simpleName}."
            } finally {
                try {
                    restoreFailure = restoreFailure ?: backToDay(session)
                } finally {
                    releaseWakeLock()
                }
            }
            if (restoreFailure != null) nightRetry.loadFailed(System.currentTimeMillis())
            val after = objects.watchdog.power.value.let { if (it.percentKnown) it.percent else null }
            stepsSummary = NightSteps.battery(before, after, power.charging) + ": " +
                listOfNotNull(stepsSummary ?: report, restoreFailure).joinToString(" · ")
            end(report)
        }
    }

    /** Показать итог проверки шагов ночи; во время разбора уведомление не трогается. */
    private fun showStepsLine(line: String) {
        stepsLine = line
        if (working) return
        val text = livingText()
        if (text == currentText) return
        currentText = text
        updateNotificationText()
    }

    private suspend fun checkSleep() {
        if (working || job?.isActive == true) {
            showSleepLine("Не сплю: идёт разбор памяти.")
            return
        }
        val activity = ProcessObjects.get(applicationContext).llmEngine.activity
        val now = System.currentTimeMillis()
        val quietSince = maxOf(activity.lastEndedAtMs ?: 0L, bodyStartedAt)
        val chat = chatRefusalAt(now)
        SleepDecision.gate(now, activity.busy, quietSince, chat)?.let {
            showSleepLine(it)
            return
        }

        val db = MemoryDatabase.getInstance(applicationContext)
        val records = db.stickerDao().getAll()
        val night = db.dreamDao().lastNight()
        val rows = night?.let { db.dreamDao().ofNight(it.nightAt) } ?: emptyList()
        // Ночи перед последней — см. SleepPressure.measure.
        val earlier = night?.let { db.dreamDao().ofRecentNights(DreamWeaver.FRESH_NIGHTS, 1) } ?: emptyList()
        val queue = night?.let { db.dreamDao().ofRecentNights(DreamWeaver.QUEUE_NIGHTS, 1) } ?: emptyList()
        // Словарь — до пробы: проба и ночь плетут сюжеты одним словарём (см.
        // SleepPressure.measure, «ЧЕГО НЕ УМЕЕТ»).
        val plotWords = plotWords()
        // Пробное плетение — вне главного потока: при большой памяти это
        // заметный счёт, а на главном он подвешивал бы экран.
        val pressure = withContext(Dispatchers.Default) { SleepPressure.measure(records, night, rows, earlier, queue, plotWords) }
        SleepDecision.decide(pressure.changed)?.let {
            showSleepLine(it)
            return
        }
        SleepDecision.waitReason(pressure.changed, now - quietSince, chat)?.let {
            showSleepLine(it)
            return
        }

        val report = nightLock.withLock { DreamRunner.run(db.stickerDao(), db.dreamDao(), RoomTransactor(db), NightStart.SELF, plotWords) }
        lastSelfSleep = "Уснул сам в ${clock(now)}: " + report.lineSequence().first()
        showSleepLine("Выспался.")
    }

    /**
     * Слова-темы сюжетов сна (dream.DreamPlot.Words): словарь грузится здесь, а
     * не полагается на экран — ночь в службе идёт и тогда, когда экран в этом
     * процессе не открывался. Не загрузился — null, и отчёт ночи скажет почему
     * сюжетов нет.
     */
    private suspend fun plotWords(): DreamPlot.Words? {
        withContext(Dispatchers.IO) { LemmaHolder.load { assets.open(LemmaHolder.ASSET) } }
        return DreamPlot.Words.of(LemmaHolder.loaded, ChatPrefs.names(applicationContext))
    }

    /** Показать итог проверки сна; во время разбора уведомление не трогается. */
    private fun showSleepLine(line: String) {
        sleepLine = line
        if (working) return
        val text = livingText()
        if (text == currentText) return
        currentText = text
        updateNotificationText()
    }

    /** Показать итог проверки суда; во время разбора уведомление не трогается. */
    private fun showJudgeLine(line: String) {
        judgeLine = line
        if (working) return
        val text = livingText()
        if (text == currentText) return
        currentText = text
        updateNotificationText()
    }

    /** Текст уведомления, пока разбор не идёт: жизнь, сон и суд, последние сами. */
    private fun livingText(): String =
        LIVING_TEXT + "\n" + sleepLine + (lastSelfSleep?.let { "\n$it" } ?: "") +
            "\n" + stepsLine + (lastNightSteps?.let { "\n$it" } ?: "") +
            "\n" + judgeLine + (lastSelfJudge?.let { "\n$it" } ?: "") +
            (_courtScreen.value?.let { "\n" + CourtScreen.line(it, ::clock) } ?: "")

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // startForeground обязан прозвучать сразу после каждого запуска службы,
        // иначе система считает её зависшей и роняет приложение, — поэтому
        // раньше любых проверок, в том числе раньше отказа.
        startForeground(NOTIFICATION_ID, notification(currentText))

        val running = job?.isActive == true
        when {
            intent?.action == ACTION_STOP ->
                if (running && stopNote == null) {
                    stopNote = "поступила команда остановки"
                    currentText = "Останавливаю разбор"
                    updateNotificationText()
                    job?.cancel()
                }
            intent?.action == ACTION_YIELD ->
                if (running && stopNote == null) {
                    stopNote = "суд уступил разговору"
                    yielding = true
                    currentText = "Уступаю разговору"
                    updateNotificationText()
                    job?.cancel()
                }
            // Второй запуск поверх идущего прогона идущий не трогает: ни его
            // состояние, ни уведомление.
            running -> Unit
            intent?.action == ACTION_JUDGE -> startNight(
                modelIdentity = intent.getStringExtra(EXTRA_MODEL) ?: "модель неизвестна",
                budgetMs = intent.getLongExtra(EXTRA_BUDGET_MS, 0L),
                dreamFirst = true,
                self = false,
            )
            // Команда «жить», пустая команда подъёма после комы и любая
            // незнакомая: служба просто живёт, ничего не начиная.
            else -> Unit
        }
        return START_STICKY
    }

    /**
     * Прогон судьи в службе. С кнопки ([dreamFirst]) — ночь целиком: сначала
     * сон, потом судья, если условия позволяют. Сам ([self]) — только судья:
     * сон у агента свой, по давлению (см. шапку класса).
     *
     * ТЯЖЁЛАЯ РАБОТА — НЕ НА ГЛАВНОМ ПОТОКЕ. Ночь и суд уезжают в
     * [Dispatchers.Default] одним куском: очередь суда строится разбором
     * словаря по каждой записи, и на главном потоке она держала экран
     * минуту до падения ANR (стек LemmaDictionary.collect ← analyze ←
     * JudgeRun.run). На главном остаются только его дела: уведомления,
     * экран суда ([startCourtScreen]) и чтение ленты разговора ([lastTalk]),
     * которая пишется на нём же и без замка читаться должна с него же.
     */
    private fun startNight(modelIdentity: String, budgetMs: Long, dreamFirst: Boolean, self: Boolean) {
        val objects = ProcessObjects.get(applicationContext)
        selfRun = self
        stepsRun = false
        yielding = false
        stopNote = null
        judgedReport = null

        job = scope.launch {
            val db = MemoryDatabase.getInstance(applicationContext)
            // Начало ночи задаётся здесь, а не внутри сна: по нему шаг «строка
            // о себе» дописывает свой итог в строку этой ночи.
            val nightAt = System.currentTimeMillis()
            // Сон идёт без блокировки сна и без пометки "идёт разбор": это
            // счёт без модели, а не прогон, который надо сторожить. С главного
            // потока проход уходит сам (DreamRunner, «НЕ НА ГЛАВНОМ ПОТОКЕ»).
            val dreamed = if (dreamFirst) {
                nightLock.withLock { DreamRunner.run(db.stickerDao(), db.dreamDao(), RoomTransactor(db), NightStart.BUTTON, plotWords(), nightAt) }
            } else {
                null
            }

            // Самостоятельный суд загружает выбранную модель внутри прогона.
            val refusal = if (self) modelRefusal(applicationContext, requireLoaded = false)
                else whyCannotStart(applicationContext)
            if (refusal != null) {
                // Судья не стартовал — строки о себе тоже нет, по той же причине.
                val selfLine = if (dreamFirst) {
                    noteSelfLine(db, nightAt, SelfLine.notOfferedOutcome(refusal))
                } else {
                    null
                }
                // И зеркала нет — по той же причине.
                val mirror = if (dreamFirst) {
                    noteMirror(db, nightAt, Mirror.silentOutcome(refusal))
                } else {
                    null
                }
                // И выводов нет — по той же причине.
                val conclusions = if (dreamFirst) {
                    noteConclusions(db, nightAt, Conclusion.silentOutcome(refusal))
                } else {
                    null
                }
                end(listOfNotNull(dreamed, refusal, selfLine, mirror, conclusions).joinToString("\n\n"))
                return@launch
            }

            val startedAt = System.currentTimeMillis()
            judgeStartedAt = startedAt
            JudgeRunStatus.start(applicationContext, startedAt)
            _state.value = RunState.Running(startedAt, done = 0, lastProgressAt = null, self = self)
            working = true
            // Экран суда — и самому суду, и ночи по кнопке (memory.judge.CourtScreen).
            startCourtScreen()
            showProgress(startedAt, done = 0, lastAt = null)

            // Самостоятельный суд — только на зарядке, и не только на старте:
            // сняли с зарядки посреди прогона — прогон останавливается.
            val runner = coroutineContext[Job]
            val unplugWatch = if (self) {
                scope.launch {
                    objects.watchdog.power.first { !it.charging }
                    if (runner?.isActive == true && stopNote == null) {
                        stopNote = "Android перестал сообщать о внешнем питании"
                        runner.cancel()
                    }
                }
            } else {
                null
            }

            val session = NightSteps.ModelSession()
            var restoreFailure: String? = null
            val report = try {
                acquireWakeLock(budgetMs)
                // Ночь и суд — вне главного потока: очередь суда строится разбором
                // словаря на каждую запись, и на главном она держала экран до
                // ANR. Словарь лемм грузится до суда одним грузом, как перед
                // ночными шагами ниже: без него «слова разных людей о себе» в
                // очереди решались бы правилами окончаний — не теми, что днём
                // при сохранении, и ночной суд расходился бы с дневной проверкой.
                withContext(Dispatchers.Default) {
                    val nightLine = loadForNight(session, "Готовлю пары для разбора памяти")
                    withContext(Dispatchers.IO) { LemmaHolder.load { assets.open(LemmaHolder.ASSET) } }
                    if (self) recheckAutomaticNight(judge = true)
                    val judged = JudgeLauncher(applicationContext, objects.llmEngine, objects.watchdog) { ChatPrefs.owner(applicationContext)?.key?.id }
                        .runAndReport(modelIdentity, budgetMs, automatic = self) { done ->
                            val now = System.currentTimeMillis()
                            _state.value = RunState.Running(startedAt, done, now, self)
                            withContext(Dispatchers.Main) { showProgress(startedAt, done, now) }
                        }
                    judgedReport = judged
                    finishJudgeStatus(SelfJudgeDecision.endHeadline(judged, judged))
                    // Строка о себе — в ночи по кнопке после судьи (см. SelfLineStep);
                    // ночь без кнопки получает её заходом шагов (startNightSteps).
                    // Условия модели переспрашиваются перед вызовом: судья шёл
                    // долго. «Разбор уже идёт» не в счёт — идёт наш.
                    val selfLine = if (dreamFirst) {
                        val outcome = SelfLineStep.run(db, objects.mediator::proposeSelfLine, objects.llmEngine) {
                            whyModelCannotRun(applicationContext)
                        }
                        noteSelfLine(db, nightAt, outcome)
                    } else {
                        null
                    }
                    // Зеркало — там же и при тех же условиях, после строки о себе
                    // (см. MirrorStep). Лента читается на главном потоке точечным
                    // перескоком: ход ложится в неё на нём же (ConversationTurns.run),
                    // так что копия снимается без замка хода и без ожидания; пустая — архив
                    // (ConversationTurns.lastTalk).
                    val mirror = if (dreamFirst) {
                        val talk = withContext(Dispatchers.Main) { objects.turns.lastTalk() }
                        val outcome = MirrorStep.run(db.mirrorDao(), objects.llmEngine, nightAt, talk, automatic = false, ledger = mirrorPending) {
                            whyModelCannotRun(applicationContext)
                        }
                        noteMirror(db, nightAt, outcome)
                    } else {
                        null
                    }
                    // Выводы из снов — там же и при тех же условиях, после зеркала
                    // (см. ConclusionStep). Условия модели переспрашиваются перед
                    // каждым вызовом внутри шага.
                    val conclusions = if (dreamFirst) {
                        // Словарь для проверки выводов — как в ночи без кнопки.
                        withContext(Dispatchers.IO) { LemmaHolder.load { assets.open(LemmaHolder.ASSET) } }
                        val outcome = ConclusionStep.run(db, objects.llmEngine, nightAt) {
                            whyModelCannotRun(applicationContext)
                        }
                        noteConclusions(db, nightAt, outcome)
                    } else {
                        null
                    }
                    // Темы снов — после выводов и при тех же условиях (см. DreamTopicStep).
                    val dreamTopics = if (dreamFirst) {
                        DreamTopicStep.run(db, objects.llmEngine, nightAt) {
                            whyModelCannotRun(applicationContext)
                        }
                    } else {
                        null
                    }
                    // Факты о собеседниках — после тем снов и при тех же условиях (см. FactMarkStep).
                    val facts = if (dreamFirst) {
                        FactMarkStep.run(db, objects.llmEngine, ChatPrefs.owner(applicationContext)?.key?.id) {
                            whyModelCannotRun(applicationContext)
                        }
                    } else {
                        null
                    }
                    // Устаревшее — сразу за разметкой и при тех же условиях (см. FactAgingStep).
                    val aging = if (dreamFirst) {
                        withContext(Dispatchers.IO) { LemmaHolder.load { assets.open(LemmaHolder.ASSET) } }
                        FactAgingStep.run(db, objects.llmEngine, ChatPrefs.owner(applicationContext)?.key?.id, LemmaHolder.loaded) {
                            whyModelCannotRun(applicationContext)
                        }
                    } else {
                        null
                    }
                    // Куски записей — последними и на дневной загрузке (см.
                    // RecordChunkStep). Если возврат не удался, кусков на ночной роли не делаем.
                    if (dreamFirst) restoreFailure = backToDay(session)
                    val chunks = if (dreamFirst && restoreFailure == null) {
                        RecordChunkStep.run(RecordChunkStore.get(applicationContext), objects.llmEngine, System.currentTimeMillis()) {
                            whyModelCannotRun(applicationContext)
                        }
                    } else {
                        null
                    }
                    listOfNotNull(nightLine, judged, selfLine, mirror, conclusions, dreamTopics, facts, aging, chunks).joinToString("\n\n")
                }
            } catch (deferred: NightDeferred) {
                finishJudgeStatus(deferred.reason)
                deferred.reason
            } catch (failed: NightLoadFailed) {
                nightRetry.loadFailed(System.currentTimeMillis())
                finishJudgeStatus(NIGHT_LOAD_FAILED)
                NIGHT_LOAD_FAILED
            } catch (cancelled: CancellationException) {
                val reason = stopNote ?: "работа отменена"
                val stopped = "Разбор остановлен: $reason. Разобранные пары сохранены."
                finishJudgeStatus(stopped)
                stopped
            } catch (error: Exception) {
                val detail = error.message?.take(160)?.let { " · $it" }.orEmpty()
                val broken = "Сбой разбора: ${error.javaClass.simpleName}$detail"
                finishJudgeStatus(broken)
                broken
            } finally {
                unplugWatch?.cancel()
                stopCourtScreen()
                try {
                    restoreFailure = restoreFailure ?: backToDay(session)
                    if (restoreFailure != null) nightRetry.loadFailed(System.currentTimeMillis())
                } finally {
                    releaseWakeLock()
                }
            }
            end(listOfNotNull(dreamed, report, restoreFailure).joinToString("\n\n"))
        }
    }

    private fun finishJudgeStatus(reason: String) {
        val startedAt = judgeStartedAt ?: return
        val inputs = ProcessObjects.get(applicationContext).watchdog.judgeEndReadings()
        JudgeRunStatus.finish(applicationContext, startedAt, System.currentTimeMillis(), "$reason $inputs")
        judgeStartedAt = null
    }

    /** Оба автоматических пути проверяют изменившиеся условия до первого запроса.
     * Питание обязательно только суду. За время подготовки могла начаться беседа.
     */
    private suspend fun recheckAutomaticNight(judge: Boolean) {
        val objects = ProcessObjects.get(applicationContext)
        val chat = chatRefusalAt(System.currentTimeMillis())(SelfJudgeDecision.QUIET_MS)
        val engine = objects.llmEngine
        val quietSince = maxOf(engine.activity.lastEndedAtMs ?: 0L, bodyStartedAt)
        val reason = whyModelCannotRun(applicationContext) ?: objects.watchdog.longRunBlockReason() ?: chat ?: when {
            judge && !objects.watchdog.power.value.charging -> "отключена зарядка"
            engine.activity.busy || objects.turns.busy.value -> "идёт разговор"
            System.currentTimeMillis() - quietSince < SelfJudgeDecision.QUIET_MS -> "недавно был разговор"
            else -> null
        }
        if (reason != null) throw NightDeferred("Откладываю разбор: $reason")
    }

    private class NightDeferred(val reason: String) : Exception()
    private class NightLoadFailed : Exception()

    /** Ключ модели и накладки сверяет только движок под замком загрузки. */
    private suspend fun loadForNight(session: NightSteps.ModelSession, ready: String): String {
        val engine = ProcessObjects.get(applicationContext).llmEngine
        val uri = ModelPrefs.lastModelUri(applicationContext)?.let(Uri::parse) ?: throw NightLoadFailed()
        return try {
            session.prepare(engine.isLoaded, ready, show = { text ->
                withContext(Dispatchers.Main.immediate) {
                    if (stopNote == null && text != currentText) {
                        currentText = text
                        updateNotificationText()
                    }
                }
            }) { onLoading ->
                if (engine.loadModelFromUri(uri, AdapterFile.Role.NIGHT, onLoading)) engine.getNightAdapterReport() else null
            } ?: throw NightLoadFailed()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            throw NightLoadFailed()
        }
    }

    /** До освобождения прогона возвращаем дневную роль, включая отмену посреди загрузки. */
    private suspend fun backToDay(session: NightSteps.ModelSession): String? = withContext(NonCancellable) {
        val engine = ProcessObjects.get(applicationContext).llmEngine
        try {
            val ok = session.restore(engine.isLoaded) {
                val uri = ModelPrefs.lastModelUri(applicationContext)?.let(Uri::parse) ?: return@restore false
                engine.loadModelFromUri(uri, AdapterFile.Role.DAY)
            }
            if (ok) null else "Дневная модель не загрузилась."
        } catch (error: Exception) {
            "Сбой возврата к дневной модели: ${error.javaClass.simpleName}."
        }
    }

    /**
     * Дописать итог шага «строка о себе» в строку ночи [nightAt] и вернуть
     * его для отчёта. Если сон сорвался и строки ночи нет, обновление ничего
     * не тронет — итог останется только в отчёте. Сбой записи отчёт не
     * роняет, а называется в нём: иначе прибор молча показывал бы прежнюю ночь.
     */
    private suspend fun noteSelfLine(db: MemoryDatabase, nightAt: Long, outcome: String): String =
        try {
            db.dreamDao().setSelfLineOutcome(nightAt, outcome)
            outcome
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            "$outcome\n(в строку ночи не записано: ${t.javaClass.simpleName})"
        }

    /**
     * Дописать итог зеркала в строку ночи [nightAt] и вернуть его для отчёта —
     * тем же способом и с той же оговоркой о сбое, что [noteSelfLine].
     */
    private suspend fun noteMirror(db: MemoryDatabase, nightAt: Long, outcome: String): String =
        try {
            db.dreamDao().setMirrorOutcome(nightAt, outcome)
            outcome
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            "$outcome\n(в строку ночи не записано: ${t.javaClass.simpleName})"
        }

    /**
     * Дописать итог выводов в строку ночи [nightAt] и вернуть его для отчёта —
     * тем же способом и с той же оговоркой о сбое, что [noteSelfLine].
     */
    private suspend fun noteConclusions(db: MemoryDatabase, nightAt: Long, outcome: String): String =
        try {
            db.conclusionDao().setOutcome(nightAt, outcome)
            outcome
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            "$outcome\n(в строку ночи не записано: ${t.javaClass.simpleName})"
        }

    /**
     * Прогон кончился. Итог кнопочного прогона идёт на экран; самостоятельного
     * и уступившего разговору — строкой в уведомление: экран в это время
     * показывает разговор, и отчёт поверх него стёр бы его с глаз.
     */
    private fun end(report: String) {
        val now = System.currentTimeMillis()
        val headline = report.lineSequence().firstOrNull { it.isNotBlank() } ?: "без отчёта"
        when {
            stepsRun -> {
                _state.value = RunState.Idle
                val how = if (yielding) "уступил разговору в ${clock(now)}" else "кончил в ${clock(now)}"
                lastNightSteps = "Доделывал ночь ${clock(stepsNightAt)}, $how (${stepsSummary ?: headline})"
            }
            yielding -> {
                _state.value = RunState.Idle
                lastSelfJudge = "Суд уступил разговору в ${clock(now)}: " + SelfJudgeDecision.endHeadline(judgedReport, report)
            }
            selfRun -> {
                _state.value = RunState.Idle
                restUntil = now + SelfJudgeDecision.REST_AFTER_RUN_MS
                lastSelfJudge = "Судил сам, кончил в ${clock(now)}: " + SelfJudgeDecision.endHeadline(judgedReport, report)
            }
            else -> _state.value = RunState.Finished(report)
        }
        yielding = false
        selfRun = false
        stepsRun = false
        finish()
    }

    /** Сигнал системы о памяти — до ближайшего замера (safety.MemoryWatch). */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        MemoryWatch.onTrim(level)
    }

    override fun onDestroy() {
        _alive.value = false
        val report = if (judgeStartedAt != null) {
            "Служба завершилась во время суда. Разобранные пары сохранены."
        } else {
            STOPPED_REPORT
        }
        finishJudgeStatus(report)
        stopCourtScreen()
        releaseWakeLock()
        releaseTurnWakeLock()
        // Служба уходит посреди прогона (её остановила система): экран не должен
        // навсегда остаться со словами «разбор идёт».
        if (_state.value is RunState.Running) _state.value = RunState.Finished(report)
        scope.cancel()
        super.onDestroy()
    }

    /** Прогон кончился: служба остаётся жить, уведомление возвращается к жизни. */
    private fun finish() {
        working = false
        currentText = livingText()
        updateNotificationText()
    }

    /**
     * Срок у блокировки — страховка, а не расписание: если finally почему-то не
     * отработает, процессор отпустится сам, спустя бюджет прогона и запас.
     */
    private fun acquireWakeLock(budgetMs: Long) {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "uroboros:agent-run").apply {
            setReferenceCounted(false)
            acquire(budgetMs + WAKE_LOCK_MARGIN_MS)
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    private fun showProgress(startedAt: Long, done: Int, lastAt: Long?) {
        currentText = "Разобрано пар: $done · начат в ${clock(startedAt)}" +
            (lastAt?.let { " · последняя в ${clock(it)}" } ?: " · первая пара ещё идёт") +
            "\n" + CourtScreen.line(_courtScreen.value, ::clock)
        updateNotificationText()
    }

    /** Ловит погасание экрана, пока идёт суд; null — суд не идёт. */
    private var screenOffReceiver: BroadcastReceiver? = null

    /**
     * Начало суда: экран суда просится сейчас, если экран
     * погашен, и при каждом погасании до конца суда. Зачем и чего не умеет —
     * у [CourtScreen].
     */
    private fun startCourtScreen() {
        _courtScreen.value = CourtScreen.Run(startedAt = System.currentTimeMillis())
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_SCREEN_OFF) requestCourtScreen()
            }
        }
        runCatching {
            ContextCompat.registerReceiver(this, receiver, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
            screenOffReceiver = receiver
        }
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (!pm.isInteractive) requestCourtScreen()
    }

    /**
     * Попросить экран суда: уведомление на весь экран. Прежнее снимается
     * первым — висящее уведомление второй раз экран не открывает.
     */
    private fun requestCourtScreen() {
        val run = _courtScreen.value ?: return
        if (run.endedAt != null || !working) return
        val now = System.currentTimeMillis()
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && !nm.canUseFullScreenIntent()) {
            _courtScreen.value = run.copy(refusal = CourtScreen.NOT_ALLOWED)
            return
        }
        _courtScreen.value = try {
            nm.cancel(COURT_NOTIFICATION_ID)
            nm.notify(COURT_NOTIFICATION_ID, courtNotification())
            run.requested(now)
        } catch (t: Throwable) {
            run.copy(refusal = "показ не удался — ${t.javaClass.simpleName}")
        }
    }

    /** Конец суда: экран суда больше не просится, уведомление снимается; сам экран закроется по состоянию. */
    private fun stopCourtScreen() {
        screenOffReceiver?.let { runCatching { unregisterReceiver(it) } }
        screenOffReceiver = null
        runCatching { (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(COURT_NOTIFICATION_ID) }
        _courtScreen.value?.let { _courtScreen.value = it.ended(System.currentTimeMillis()) }
    }

    /**
     * Уведомление, которое открывает экран суда. Канал громкий по важности —
     * иначе система не откроет экран, — но без звука и вибрации: будить
     * человека незачем, нужен только горящий экран.
     */
    private fun courtNotification(): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(COURT_CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(COURT_CHANNEL_ID, "Экран суда", NotificationManager.IMPORTANCE_HIGH).apply {
                    setSound(null, null)
                    enableVibration(false)
                }
            )
        }
        val screen = PendingIntent.getActivity(
            this, COURT_NOTIFICATION_ID,
            Intent(this, CourtScreenActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, COURT_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Агент разбирает память")
            .setContentText("Экран не гаснет, пока идёт суд")
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setContentIntent(screen)
            .setFullScreenIntent(screen, true)
            .setOngoing(true)
            .build()
    }

    private fun updateNotificationText() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, notification(currentText))
    }

    private fun notification(text: String): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Работа агента", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val title = if (working) "Агент разбирает память" else "Агент жив"
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    /** Состояние прогона для экрана. Одно на процесс, как и служба. */
    sealed class RunState {
        object Idle : RunState()
        /** [self] — начат самим агентом: экран его ход не показывает, только уведомление. */
        data class Running(
            val startedAt: Long,
            val done: Int,
            val lastProgressAt: Long?,
            val self: Boolean = false,
        ) : RunState()
        data class Finished(val report: String) : RunState()
    }

    companion object {
        private const val ACTION_LIVE = "com.uroboros.action.LIVE"
        private const val ACTION_JUDGE = "com.uroboros.action.JUDGE"
        private const val ACTION_STOP = "com.uroboros.action.STOP"
        private const val ACTION_YIELD = "com.uroboros.action.YIELD"
        private const val EXTRA_MODEL = "model"
        private const val EXTRA_BUDGET_MS = "budget_ms"
        private const val CHANNEL_ID = "agent_work"
        private const val NOTIFICATION_ID = 1
        private const val FIRST_CHANNEL_ID = "agent_first"
        private const val FIRST_NOTIFICATION_ID = 2
        /** Экран суда (memory.judge.CourtScreen): своё уведомление на весь экран. */
        private const val COURT_CHANNEL_ID = "agent_court_screen"
        private const val COURT_NOTIFICATION_ID = 3
        private const val WAKE_LOCK_MARGIN_MS = 10L * 60 * 1000
        private const val LIVING_TEXT = "Живу. Разбор памяти не идёт."

        /** Между проверками сна — минута бодрствования, см. шапку класса. */
        private const val SLEEP_CHECK_MS = 60_000L
        /** Ночная загрузка не удалась: шаги с моделью не шли, дневная вернётся сама (backToDay). */
        private const val NIGHT_LOAD_FAILED =
            "Ночь: модель не загрузилась — ночные шаги с моделью не шли."
        private const val STOPPED_REPORT =
            "Разбор остановлен до конца. Разобранное сохранено, остальное достанется следующему прогону."

        /**
         * Жива ли служба в этом процессе. Верно только внутри процесса: после
         * комы процесс новый, и здесь снова false, пока служба не поднимется.
         */
        private val _alive = MutableStateFlow(false)
        val alive: StateFlow<Boolean> get() = _alive

        /**
         * Поднять тело агента. Повторный вызов у живой службы ничего не
         * меняет. Возвращает null — команда отдана, или слова, почему система
         * её не приняла: запуск службы переднего плана из фона Android
         * запрещает, и зовущий должен это видеть, а не молча остаться без тела.
         */
        fun live(context: Context): String? = try {
            context.startForegroundService(
                Intent(context, AgentService::class.java).setAction(ACTION_LIVE)
            )
            null
        } catch (t: Throwable) {
            "${t.javaClass.simpleName}: ${t.message ?: "без пояснения"}"
        }

        private val _state = MutableStateFlow<RunState>(RunState.Idle)
        val state: StateFlow<RunState> get() = _state

        private val _courtScreen = MutableStateFlow<CourtScreen.Run?>(null)

        /** Экран последнего суда (memory.judge.CourtScreen); null — суда в этом запуске не было. */
        val courtScreen: StateFlow<CourtScreen.Run?> get() = _courtScreen

        /** Экран суда открылся — зовёт сам экран (CourtScreenActivity). */
        fun courtScreenOpened(now: Long = System.currentTimeMillis()) {
            _courtScreen.value?.takeIf { it.endedAt == null }?.let { _courtScreen.value = it.opened(now) }
        }

        private val _studyLine = MutableStateFlow("жду проверки службы")
        val studyLine: StateFlow<String> get() = _studyLine

        private val _initiativeLine = MutableStateFlow("Первым: не пишу — первая проверка через минуту")

        /**
         * Строка «Первым:» для шторки экрана — итог последней проверки. Верна
         * внутри процесса: после комы — снова «первая проверка».
         */
        val initiativeLine: StateFlow<String> get() = _initiativeLine

        private val _initiativeTallyLines = MutableStateFlow(listOf("Первым сегодня: счёт с диска ещё не прочитан"))

        /**
         * Строки счёта проверок «пишу первым» за сутки (см. initiative.InitiativeTally):
         * сегодня и прошлые сутки. До первой проверки в процессе — с диска
         * (читается при подъёме тела).
         */
        val initiativeTallyLines: StateFlow<List<String>> get() = _initiativeTallyLines

        /**
         * Почему СУДЬЯ сейчас не может начать, словами для экрана; null — может.
         *
         * Единственное место этих условий, и они только о судье: сон проходит
         * и при отказе (см. шапку класса). Сторож, не приславший ни одного
         * показания батареи, считается неработающим: прогон без живой остановки
         * по нагреву не начинается, сомнение решается в сторону отказа.
         */
        fun whyCannotStart(context: Context): String? =
            if (state.value is RunState.Running) "Разбор уже идёт." else whyModelCannotRun(context)

        /**
         * Условия [whyCannotStart] без «разбор уже идёт» — для шага внутри
         * идущего разбора (строка о себе после судьи): разбор идёт наш.
         */
        fun whyModelCannotRun(context: Context): String? = modelRefusal(context, requireLoaded = true)

        private fun modelRefusal(context: Context, requireLoaded: Boolean): String? {
            val objects = ProcessObjects.get(context)
            return when {
                EmergencyStop.isActive() -> "Взведён аварийный стоп — снимите его в красной полосе вверху."
                requireLoaded && !objects.llmEngine.isLoaded -> "Сначала загрузите модель."
                objects.watchdog.zoneObservation().powerLastAtMs == null ->
                    "Сторож ещё не получил показаний батареи — без них разбор не начинается."
                objects.watchdog.zone.value == SafetyZone.CRITICAL ->
                    "Телефон в критической зоне (нагрев или низкий заряд) — разбор не начинается."
                else -> null
            }
        }

        /**
         * Запустить ночь в службе: сон, а за ним разбор памяти. Условия судьи
         * проверяет сама служба, вызывающему спрашивать их не нужно.
         */
        fun startJudge(context: Context, modelIdentity: String, budgetMs: Long) {
            val intent = Intent(context, AgentService::class.java)
                .setAction(ACTION_JUDGE)
                .putExtra(EXTRA_MODEL, modelIdentity)
                .putExtra(EXTRA_BUDGET_MS, budgetMs)
            context.startForegroundService(intent)
        }

        /**
         * Экран показал итог — снять его, чтобы он не всплывал при каждом
         * открытии экрана. Идущий прогон не трогает.
         */
        fun acknowledgeFinished() {
            if (_state.value is RunState.Finished) _state.value = RunState.Idle
        }

        /**
         * Человек написал агенту — идущий прогон уступает разговору: обрывается
         * без аварийного стопа, итог уходит строкой в уведомление, экран не
         * трогается. Разобранные пары остаются в хранилище. Дождаться конца
         * прогона — забота зовущего: см. [state].
         */
        fun yieldToConversation(context: Context) {
            if (state.value !is RunState.Running) return
            context.startForegroundService(
                Intent(context, AgentService::class.java).setAction(ACTION_YIELD)
            )
        }

        /** Оборвать идущий прогон. Разобранные пары остаются в хранилище. */
        fun stop(context: Context) {
            if (state.value !is RunState.Running) return
            context.startForegroundService(
                Intent(context, AgentService::class.java).setAction(ACTION_STOP)
            )
        }

        private fun clock(ms: Long): String =
            SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))
    }
}
