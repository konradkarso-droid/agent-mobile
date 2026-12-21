package com.uroboros.initiative

import android.content.Context
import com.uroboros.ProcessObjects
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
internal class StudySession(private val app: Context) {
    private val prefs = app.getSharedPreferences("private_local_study", Context.MODE_PRIVATE)

    private fun start() = prefs.getLong(START, 0)
    // Старое разрешение на два шага не распространяется на чтение снов.
    private fun dreamDue() = prefs.contains(WITH_DREAM) && !prefs.contains(DREAM)
    private fun next(now: Long) = LocalStudy.next(start(), now, prefs.contains(MIRROR), prefs.contains(GAP), dreamDue())
    fun active() = next(System.currentTimeMillis()) != null && !prefs.contains(FAILED)

    /** Не повторять сбой каждую минуту. Новый цикл запускает только владелец. */
    private fun pauseOnFailure() {
        if (active()) prefs.edit().putLong(FAILED, start()).apply()
    }

    fun status(): String = when {
        start() == 0L -> "нет разрешения"
        prefs.contains(FAILED) -> "проверка прервана · нужен новый запуск"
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
        return listOfNotNull(prefs.getString(MIRROR, null), prefs.getString(GAP, null), dream).joinToString("\n\n")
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

    /** Только после подтверждения за замком экрана. */
    fun grant() {
        val consent = StandingConsent.grantedByOwner(ActionType.FILE_WRITE, COMPONENT, OWNER,
            System.currentTimeMillis(), LocalStudy.TERM)
        val previous = prefs.getString(DREAM, null)?.let(DreamStudy::decode)?.key
        prefs.edit().clear().putLong(START, consent.grantedAt).putLong(END, consent.expiresAt)
            .putLong(WITH_DREAM, consent.grantedAt).putString(PREVIOUS, previous.orEmpty()).apply()
    }

    fun clear() = prefs.edit().clear().apply()

    /** Вызывается существующим циклом службы, один шаг за обращение. */
    suspend fun tick(objects: ProcessObjects.Held, idle: () -> Boolean): String {
        val started = start()
        if (!lock.tryLock()) return "идёт проверка"
        try {
            val now = System.currentTimeMillis()
            if (!active()) return status()
            val step = next(now) ?: return status()
            val consent = StandingConsent.restored(ActionType.FILE_WRITE, COMPONENT, OWNER, started,
                prefs.getLong(END, 0), now) ?: return "согласие недействительно"
            val watchdog = objects.watchdog
            fun waitFor(): String? = when {
                started != start() || step != next(System.currentTimeMillis()) -> "срок или разрешение изменились"
                EmergencyStop.isActive() || MoveState.holdReason(app) != null -> "работа остановлена"
                watchdog.zoneObservation().powerLastAtMs == null -> "нет показаний питания"
                watchdog.zone.value != SafetyZone.COMFORT || watchdog.longRunBlockReason() != null -> "жду зоны нормы и заряда"
                !idle() || objects.llmEngine.activity.busy || objects.turns.busy.value ||
                    objects.forge.observation.value.phase == ForgeTask.Phase.RUNNING -> "жду освобождения устройства"
                else -> null
            }
            waitFor()?.let { return it }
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
                    val topic = withContext(Dispatchers.Default) {
                        LocalStudy.topic(turns, LemmaHolder.loaded) { SearchIntent.forbidsSearch(it) || SearchIntent.hasLink(it) }
                    }
                    if (topic == null) "Открытый вопрос · среди последних ${turns.size} ходов не нашёл вопроса с ясной темой для проверки. Поиск не запускался."
                    else {
                        waitFor()?.let { return it }
                        val pages = withContext(Dispatchers.IO) { objects.search.studyPages(topic.terms) }
                        waitFor()?.let { return it }
                        withContext(Dispatchers.Default) { LocalStudy.report(topic, LocalStudy.matches(topic, pages)) }
                    }
                }
            }
            waitFor()?.let { return it }
            val request = ActionRequest(ActionType.FILE_WRITE, COMPONENT, provenance = ActionProvenance.CODE,
                crossesDeviceBoundary = false, isReversible = true)
            if (GatedAction.evaluate(app, request, consent).result != GateResult.ALLOW) {
                if (started == start()) pauseOnFailure()
                return "ворота запретили запись"
            }
            currentCoroutineContext().ensureActive()
            waitFor()?.let { return it }
            val key = when (step) {
                LocalStudy.Step.MIRROR -> MIRROR
                LocalStudy.Step.GAP -> GAP
                LocalStudy.Step.DREAM -> DREAM
            }
            prefs.edit().putString(key, report).apply()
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
