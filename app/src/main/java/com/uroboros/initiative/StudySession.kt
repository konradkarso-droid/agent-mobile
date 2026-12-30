package com.uroboros.initiative

import android.content.Context
import com.uroboros.ProcessObjects
import com.uroboros.llm.ConversationTimes
import com.uroboros.memory.dream.CuriosityFollowUp
import com.uroboros.memory.dream.CuriosityFollowUpStore
import com.uroboros.search.WebRefreshSchedule
import com.uroboros.memory.ActionProvenance
import com.uroboros.memory.ActionRequest
import com.uroboros.memory.ActionType
import com.uroboros.memory.EmergencyStop
import com.uroboros.memory.GateResult
import com.uroboros.memory.GatedAction
import com.uroboros.memory.MemoryDatabase
import com.uroboros.memory.StandingConsent
import com.uroboros.memory.dream.Mirror
import com.uroboros.memory.nav.LemmaHolder
import com.uroboros.memory.evaluate
import com.uroboros.move.MoveState
import com.uroboros.safety.SafetyZone
import com.uroboros.search.SearchIntent
import com.uroboros.will.tasks.ForgeTask
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

/** Локальные проверки по одному согласию. Управление и запись на главном
 * потоке, вычисления и чтение в фоне. Новое согласие не наследует старый итог. */
internal class StudySession(private val app: Context) : InitiativeSource {
    private val prefs = app.getSharedPreferences("private_local_study", Context.MODE_PRIVATE)

    private fun start() = prefs.getLong(START, 0)
    // Старое разрешение на два шага не распространяется на чтение снов.
    private fun dreamDue() = prefs.contains(WITH_DREAM) && !prefs.contains(DREAM)
    private fun next(now: Long) = LocalStudy.next(start(), now, prefs.contains(MIRROR), prefs.contains(GAP), dreamDue())
    fun active() = next(System.currentTimeMillis()) != null && !prefs.contains(FAILED)

    /** Не повторять сбой каждую минуту. Новый цикл запускает только владелец. */
    private fun pauseOnFailure() {
        if (enabled()) prefs.edit().putLong(FAILED, start()).apply()
    }

    fun status(): String {
        val prefix = when {
            !repeating() -> ""
            prefs.getLong(INDEX, 0) == 0L -> "авто без сети · "
            prefs.getLong(INDEX, 0) != schedule.consent()?.grantedAt -> "авто · индекс отключён · "
            else -> "авто с индексом · "
        }
        return prefix + progress()
    }

    private fun progress(): String = when {
        start() == 0L -> "нет разрешения"
        prefs.contains(FAILED) -> "проверка прервана · нужен новый запуск"
        reviewDue() -> "проверю обновлённые страницы"
        repeating() && prefs.contains(DREAM) -> "завершено · жду новых данных"
        prefs.contains(DREAM) -> "завершено · три отчёта"
        prefs.contains(GAP) && !dreamDue() -> "завершено · два отчёта"
        !active() -> "срок истёк"
        prefs.contains(GAP) -> "проверка связи сна в очереди"
        prefs.contains(MIRROR) -> "готово зеркало · ожидает вопрос"
        else -> "ожидает зеркало"
    }

    suspend fun results(): String {
        val token = start()
        val dream = prefs.getString(DREAM, null)?.let { raw ->
            if (raw.isEmpty()) "Сон · не нашёл новой цепочки из трёх записей с двумя различимыми темами."
            else dreamReport(raw) ?: "Сон · связь или запись больше недоступна."
        }
        if (start() != token) return ""
        return listOfNotNull(prefs.getString(MIRROR, null), prefs.getString(GAP, null), prefs.getString(REVIEW, null), dream).joinToString("\n\n")
    }

    private suspend fun dreamReport(raw: String): String? {
        val trial = DreamStudy.decode(raw) ?: return null
        val db = MemoryDatabase.getInstance(app)
        val live = db.dreamDao().ofNight(trial.night).any {
            it.kind == "BRIDGE" && it.recordIds == trial.chain.joinToString(",")
        }
        if (!live) return null
        val rows = (trial.chain + listOfNotNull(trial.witness)).associateWith {
            db.stickerDao().getById(it) ?: return null
        }
        return DreamStudy.report(trial, rows)
    }

    /** У старых однократных разрешений нет AUTO. Новый цикл сохраняет
     * исходное разрешение и никогда не продлевает его от имени владельца. */
    fun grant(repeat: Boolean = false, withIndex: Boolean = false): Boolean {
        val now = System.currentTimeMillis()
        val consent = StandingConsent.grantedByOwner(ActionType.FILE_WRITE, COMPONENT, OWNER, now,
            if (repeat) StandingConsent.NO_TERM else LocalStudy.TERM)
        val index = if (repeat && withIndex) schedule.consent()?.grantedAt ?: return false else 0L
        val previous = prefs.getString(DREAM, null)?.let(DreamStudy::decode)?.key
        prefs.edit().clear().putLong(START, now).putLong(END, consent.expiresAt)
            .putLong(WITH_DREAM, now).putString(PREVIOUS, previous.orEmpty())
            .putLong(AUTO, if (repeat) now else 0L).putLong(INDEX, index).apply()
        return true
    }

    fun clear() = prefs.edit().clear().apply()
    fun repeating() = prefs.getLong(AUTO, 0) > 0
    fun indexAvailable() = schedule.consent() != null
    fun enabled() = active() || repeating() && !prefs.contains(FAILED)
    private val schedule by lazy { WebRefreshSchedule(app) }
    private val times by lazy { ConversationTimes(app) }

    /** Только известные категории влияют на порядок планового обхода.
     * Редакцию вопроса и разрешение сверяем также в ходе самого обхода. */
    fun focus(grant: Long): Pair<Long, List<String>>? {
        val cycle = start()
        if (!StudyLoop.mayFocus(cycle, System.currentTimeMillis(), prefs.getLong(INDEX, 0),
                grant, schedule.studied(), repeating(), prefs.contains(FAILED))) return null
        val tags = StudyLoop.publicTerms(prefs.getStringSet(TAGS, null).orEmpty())
        return if (tags.isEmpty() || cycle != start()) null else cycle to tags
    }

    private fun reviewDue(): Boolean = repeating() && prefs.contains(DREAM) && start() > 0 &&
        prefs.getLong(INDEX, 0) == schedule.consent()?.grantedAt && schedule.studied() == start() &&
        !prefs.contains(REVIEW)

    /** В инициативу уходит только итог проверки. Страницы и реплики из
     * отчёта никогда не становятся инструкцией модели. */
    override suspend fun offer(): InitiativeSource.Offer {
        val cycle = start()
        val fact = prefs.getString(NOTICE, null)
        if (!enabled() || !repeating() || fact == null || !prefs.contains(DREAM) ||
            System.currentTimeMillis() - cycle !in 0 until 3 * LocalStudy.TERM)
            return InitiativeSource.Offer.Silent("нет новой проверки")
        return InitiativeSource.Offer.Say(
            line = "Коротко расскажи владельцу о результате. Не додумывай подробностей. $fact",
            what = "результат исследования",
            onSent = {
                if (start() == cycle && prefs.getString(NOTICE, null) == fact)
                    prefs.edit().remove(NOTICE).apply()
            }, onAppended = {})
    }

    private fun consent(now: Long): StandingConsent? =
        StandingConsent.restored(ActionType.FILE_WRITE, COMPONENT, OWNER,
            prefs.getLong(AUTO, 0).takeIf { it > 0 } ?: start(), prefs.getLong(END, 0), now)

    private suspend fun permit(at: Long): Boolean {
        val request = ActionRequest(ActionType.FILE_WRITE, COMPONENT, provenance = ActionProvenance.CODE,
            crossesDeviceBoundary = false, isReversible = true)
        val activeGrant = consent(System.currentTimeMillis()) ?: return false
        return start() == at && GatedAction.evaluate(app, request, activeGrant).result == GateResult.ALLOW &&
            start() == at && consent(System.currentTimeMillis())?.id == activeGrant.id
    }

    private fun busy(objects: ProcessObjects.Held, idle: () -> Boolean): String? {
        val watchdog = objects.watchdog
        return when {
            EmergencyStop.isActive() || MoveState.holdReason(app) != null -> "работа остановлена"
            watchdog.zoneObservation().powerLastAtMs == null -> "нет показаний питания"
            watchdog.zone.value != SafetyZone.COMFORT || watchdog.longRunBlockReason() != null -> "жду зоны нормы и заряда"
            !idle() || objects.llmEngine.activity.busy || objects.turns.busy.value ||
                objects.forge.observation.value.phase == ForgeTask.Phase.RUNNING -> "жду освобождения устройства"
            else -> null
        }
    }

    private suspend fun restart(objects: ProcessObjects.Held, idle: () -> Boolean): Boolean {
        val at = start()
        val now = System.currentTimeMillis()
        if (now - at < LocalStudy.TERM || !repeating() || prefs.contains(FAILED)) return false
        if (!StudyLoop.renew(at, now, times.ownerReplyAt(), repeating(), prefs.contains(FAILED)) ||
            at != start() || !permit(at) || busy(objects, idle) != null) return false
        val previous = prefs.getString(DREAM, null)?.let(DreamStudy::decode)?.key
        prefs.edit().putString(PREVIOUS, previous.orEmpty()).putLong(START, now)
            .remove(MIRROR).remove(GAP).remove(DREAM).remove(TAGS).remove(REVIEW).remove(NOTICE).apply()
        return true
    }

    /** Вызывается существующим циклом службы, один шаг за обращение. */
    suspend fun tick(objects: ProcessObjects.Held, idle: () -> Boolean): String {
        if (!lock.tryLock()) return "идёт проверка"
        var started = start()
        try {
            busy(objects, idle)?.let { return it }
            if (!enabled()) return status()
            val reviewing = reviewDue()
            if (!reviewing && !active()) {
                if (!restart(objects, idle)) return "жду нового разговора и суточной паузы"
                started = start()
            }
            val now = System.currentTimeMillis()
            val step = if (reviewing) LocalStudy.Step.GAP else next(now) ?: return status()
            fun waitFor(): String? {
                if (started != start() || prefs.contains(FAILED) || consent(System.currentTimeMillis()) == null ||
                    (if (reviewing) !reviewDue() else step != next(System.currentTimeMillis())))
                    return "срок или разрешение изменились"
                return busy(objects, idle)
            }
            waitFor()?.let { return it }
            var notice: String? = null
            var tags = emptyList<String>()
            var question: String? = null
            var progress = StudyLoop.Progress()
            var blocked: String? = null
            var order: String? = null
            var testId: String? = null
            var measured: Pair<CuriosityFollowUp.Check, StudyProbe.Outcome>? = null
            val report = when (step) {
                LocalStudy.Step.MIRROR -> {
                    val rows = MemoryDatabase.getInstance(app).mirrorDao().settled(Mirror.CHECK_WINDOW, LocalStudy.VARIANTS)
                    waitFor()?.let { return it }
                    withContext(Dispatchers.Default) { LocalStudy.mirror(rows).report() }
                }
                LocalStudy.Step.DREAM -> {
                    val db = MemoryDatabase.getInstance(app)
                    val dreams = db.dreamDao().ofRecentNights(DreamStudy.NIGHTS, 0)
                    waitFor()?.let { return it }
                    val anchors = DreamStudy.anchors(dreams)
                    val records = if (anchors.isEmpty()) emptyList() else
                        db.stickerDao().forDreamStudy(DreamStudy.LIMIT, DreamStudy.MAX_CHARS, anchors)
                    waitFor()?.let { return it }
                    val previous = prefs.getString(PREVIOUS, null)
                    withContext(Dispatchers.Default) { DreamStudy.study(dreams, records, previous)?.encode().orEmpty() }
                }
                LocalStudy.Step.GAP -> {
                    val turns = objects.turns.store.latestForStudy(LocalStudy.TURNS)
                    waitFor()?.let { return it }
                    val original = prefs.getString(QUESTION, null)
                    val topic = if (reviewing && original == null) null else withContext(Dispatchers.Default) {
                        LocalStudy.topic(turns, LemmaHolder.loaded, reviewOf = if (reviewing) original else null) {
                            SearchIntent.forbidsSearch(it) || SearchIntent.hasLink(it)
                        }
                    }
                    val review = if (reviewing) null else if (repeating() && turns.isNotEmpty()) {
                        val feedback = CuriosityFollowUpStore(app)
                        val recent = turns.takeLast(5).takeLastWhile { it.conversation == turns.last().conversation }
                        val probe = withContext(Dispatchers.Default) { StudyProbe.expression(recent.last()) }
                        if (probe != null) probe else {
                            val check = CuriosityFollowUp.interest(recent.last().question,
                                recent.dropLast(1).lastOrNull()?.answer, recent.dropLast(1).map { it.question },
                                { feedback.weight(it, now) })
                            waitFor()?.let { return it }
                            if (check == null) null else objects.project.testChange(check.owner, check.helper)?.let { proof ->
                                waitFor()?.let { return it }
                                withContext(Dispatchers.Default) { StudyProbe.pair(check, proof) }.also {
                                    measured = check to it.outcome
                                }
                            }
                        }
                    } else null
                    waitFor()?.let { return it }
                    val same = topic != null && topic.question == original
                    val previousBest = if (same) prefs.getInt(HITS, 0) else 0
                    var hits = 0
                    val evidence = when {
                        reviewing && !same -> "Прежний вопрос закрыт или недоступен. Другую тему вместо него не беру."
                        topic == null -> "Открытый вопрос · среди последних ${turns.size} ходов не нашёл вопроса с ясной темой для проверки. Поиск не запускался."
                        else -> {
                            question = topic.question
                            val pages = withContext(Dispatchers.IO) { objects.search.studyPages(topic.terms) }
                            waitFor()?.let { return it }
                            val previous = if (same) prefs.getString(BLOCKED, null) else null
                            val recurring = repeating()
                            val orderHint = if (same && recurring) prefs.getString(ORDER, null) else null
                            val result = withContext(Dispatchers.Default) {
                                LocalStudy.compare(topic, pages, previous, orderHint,
                                    previousBest.takeIf { same && recurring }, rememberOrder = recurring)
                            }
                            order = result.order
                            hits = result.matches.size
                            blocked = result.blocked
                            if (!reviewing && !same && prefs.getLong(INDEX, 0) > 0)
                                tags = StudyLoop.priorities(topic, hits)
                            LocalStudy.report(topic, result)
                        }
                    }
                    progress = StudyLoop.progress(hits, previousBest)
                    val newTest = review != null && review.identity != prefs.getString(CHECK, null)
                    if (repeating()) notice = if (newTest) review?.notice()
                        else progress.notice
                    if (newTest) testId = review?.identity
                    listOfNotNull(if (reviewing) "Повторная сверка после обновления индекса" else null,
                        evidence, review?.report(),
                        if (tags.isEmpty()) null else "Приоритет при обновлении · ${tags.joinToString()}"
                    ).joinToString("\n")
                }
            }
            waitFor()?.let { return it }
            if (!permit(started)) {
                if (started == start()) pauseOnFailure()
                return "ворота запретили запись"
            }
            currentCoroutineContext().ensureActive()
            waitFor()?.let { return it }
            val key = when (step) {
                LocalStudy.Step.MIRROR -> MIRROR
                LocalStudy.Step.GAP -> if (reviewing) REVIEW else GAP
                LocalStudy.Step.DREAM -> DREAM
            }
            val edit = prefs.edit().putString(key, report)
            if (step == LocalStudy.Step.GAP) {
                edit.putStringSet(TAGS, tags.toSet()).putString(QUESTION, question).putInt(HITS, progress.best)
                if (repeating()) edit.putString(BLOCKED, blocked).putString(ORDER, order)
                if (testId != null) edit.putString(CHECK, testId)
                if (reviewing && question == null) edit.remove(NOTICE)
                if (notice != null) edit.putString(NOTICE, notice)
            }
            edit.apply()
            measured?.let { (topic, result) ->
                CuriosityFollowUpStore(app).measured(topic, result, System.currentTimeMillis())
            }
            return status()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (started == start()) pauseOnFailure()
            throw e
        } finally {
            lock.unlock()
        }
    }

    private companion object {
        const val COMPONENT = "LocalStudy"
        const val OWNER = "владелец на экране"
        const val AUTO = "auto"
        const val INDEX = "indexGrant"
        const val TAGS = "categories"
        const val QUESTION = "question"
        const val HITS = "matches"
        const val ORDER = "lastSourceOrder"
        const val BLOCKED = "blockedExcerpt"
        const val REVIEW = "checkedAgain"
        const val NOTICE = "notice"
        const val CHECK = "lastCheck"
        const val FAILED = "failed"
        const val START = "start"
        const val END = "end"
        const val MIRROR = "mirror"
        const val GAP = "gap"
        const val WITH_DREAM = "with_dream"
        const val PREVIOUS = "previous"
        const val DREAM = "dream"
        val lock = Mutex()
    }
}
