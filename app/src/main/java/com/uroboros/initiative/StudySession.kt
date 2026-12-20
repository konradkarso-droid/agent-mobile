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

/** Две локальные проверки по одному согласию. Управление и запись на главном
 * потоке, вычисления и чтение в фоне. Новое согласие не наследует старый итог. */
internal class StudySession(private val app: Context) {
    private val prefs = app.getSharedPreferences("private_local_study", Context.MODE_PRIVATE)

    private fun start() = prefs.getLong(START, 0)
    private fun next(now: Long) = LocalStudy.next(start(), now, prefs.contains(MIRROR), prefs.contains(GAP))
    fun active() = next(System.currentTimeMillis()) != null && !prefs.contains(FAILED)

    /** Не повторять сбой каждую минуту. Новый цикл запускает только владелец. */
    private fun pauseOnFailure() {
        if (active()) prefs.edit().putLong(FAILED, start()).apply()
    }

    fun status(): String = when {
        start() == 0L -> "нет разрешения"
        prefs.contains(FAILED) -> "проверка прервана · нужен новый запуск"
        prefs.contains(GAP) -> "завершено · два отчёта"
        !active() -> "срок истёк"
        prefs.contains(MIRROR) -> "готово зеркало · ожидает вопрос"
        else -> "ожидает зеркало"
    }

    fun results() = listOfNotNull(prefs.getString(MIRROR, null), prefs.getString(GAP, null)).joinToString("\n\n")

    /** Только после подтверждения за замком экрана. */
    fun grant() {
        val consent = StandingConsent.grantedByOwner(ActionType.FILE_WRITE, COMPONENT, OWNER,
            System.currentTimeMillis(), LocalStudy.TERM)
        prefs.edit().clear().putLong(START, consent.grantedAt).putLong(END, consent.expiresAt).apply()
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
                LocalStudy.Step.GAP -> {
                    val turns = objects.turns.store.latestForStudy(LocalStudy.TURNS)
                    waitFor()?.let { return it }
                    val topic = withContext(Dispatchers.Default) {
                        LocalStudy.topic(turns) { SearchIntent.forbidsSearch(it) || SearchIntent.hasLink(it) }
                    }
                    if (topic == null) "В последних ${turns.size} ходах нет подходящего открытого вопроса. Поиск не запускался."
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
            prefs.edit().putString(if (step == LocalStudy.Step.MIRROR) MIRROR else GAP, report).apply()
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
        val lock = Mutex()
    }
}
