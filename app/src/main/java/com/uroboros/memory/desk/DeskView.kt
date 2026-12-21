package com.uroboros.memory.desk

import android.content.Context
import com.uroboros.memory.MemoryDatabase
import com.uroboros.memory.ProvenanceLabels
import com.uroboros.memory.dream.ConclusionView
import com.uroboros.memory.dream.CuriosityAsk
import com.uroboros.memory.dream.CuriosityAskMarker
import com.uroboros.memory.dream.CuriosityGauge
import com.uroboros.memory.dream.DreamView
import com.uroboros.memory.nav.LemmaHolder
import com.uroboros.memory.nav.OwnSpeech
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Доска для экрана: собирает входы [Desk] из базы и отдаёт строку прибора и
 * раздел. Только чтение; при каждом вызове — заново, поэтому переживает
 * перезапуск и не расходится с тем, из чего собрана.
 *
 * Вопрос о сне решается тем же CuriosityAsk.decide, что у выхода «спросить»:
 * своих порогов у доски нет.
 *
 * Ходы для обещаний ([Promises]) даёт экран: лента и архив живут у него.
 * [turnsSince] — ходы архива, закрытого не раньше момента, плюс открытая
 * лента; null — архив не прочитался. Отбор по времени — в запросе к базе, а
 * не здесь: архив растёт, и читать его целиком на каждом показе незачем.
 * Обещания в чатах телеграма даёт он же ([chatPromisesSince], gate.ChatPromises):
 * у чатов своя лента и свой адрес у обещания; null — лента чатов не
 * прочиталась.
 */
class DeskView(
    private val context: Context,
    private val turnsSince: suspend (Long) -> List<OwnSpeech.Turn>?,
    private val chatPromisesSince: suspend (Long) -> Promises.Found?,
) {

    private val db get() = MemoryDatabase.getInstance(context)
    private val conclusionView by lazy { ConclusionView(context) }
    private val gauge by lazy { CuriosityGauge(context) }
    private val followUps by lazy { com.uroboros.memory.dream.CuriosityFollowUpStore(context) }
    private val marker by lazy { CuriosityAskMarker(context) }

    internal data class Snapshot(
        val projection: Desk.Projection,
        val promises: List<Promises.Promise>,
        val curiosity: String?,
    )

    suspend fun project(now: Long = System.currentTimeMillis()): Desk.Projection = snapshot(now).projection

    /** Один и тот же снимок для строки доски и местного предложения. */
    internal suspend fun snapshot(now: Long = System.currentTimeMillis()): Snapshot {
        val last = db.dreamDao().lastNight()
        val conclusions = last?.let { night ->
            val rows = db.conclusionDao().lastNights(1).filter { it.nightAt == night.nightAt }
            val accepted = conclusionView.items(rows.filter { it.accepted })
            Desk.NightConclusions(
                tried = rows.size,
                accepted = accepted.filter { !it.silent }.map { it.conclusion.text },
                acceptedSilent = accepted.count { it.silent },
            )
        }
        val d = CuriosityAsk.decide(gauge.read(now), marker.awaiting())
        val question = when (d) {
            is CuriosityAsk.Decision.Refuse -> Desk.Question.Refuse(d.reason)
            is CuriosityAsk.Decision.Ask ->
                Desk.Question.Ask("сон «${DreamView.brief(d.leader.brief.kind, d.leader.brief.texts)}»")
        }
        val found = promises(now)
        // Для выбора инициативы сохраняем порядок всей доски. Иначе после
        // ответа на свежий вопрос стали бы поднимать подряд все старые.
        val open = if (found is Promises.Found.Ok)
            found.copy(promises = found.promises.filterNot(followUps::closed)) else found
        val projection = Desk.project(
            Desk.Inputs(
                night = last?.let { Desk.Night(it.nightAt, it.dreamTopics) },
                conclusions = conclusions,
                question = question,
                ageForModel = { ProvenanceLabels.ageForModel(it, now) },
                moment = { DreamView.moment(it) },
                promises = open,
                dayForModel = { SimpleDateFormat("d MMMM", Locale("ru")).format(Date(it)) },
            ),
        )
        val leader = (d as? CuriosityAsk.Decision.Ask)?.leader
        return Snapshot(projection, (found as? Promises.Found.Ok)?.promises.orEmpty().filter { it.to == null },
            leader?.dream?.let { "${it.nightAt}/${it.recordIds}" })
    }

    /** Обещания за срок — экрана и чатов; сбой чтения — словами, как «не прочитался». */
    private suspend fun promises(now: Long): Promises.Found {
        val turns = runCatching { turnsSince(now - Promises.TERM_MS) }.getOrNull()
        val chats = runCatching { chatPromisesSince(now - Promises.TERM_MS) }.getOrNull()
        return Promises.merge(Promises.find(turns, now, LemmaHolder.loaded), chats)
    }

    suspend fun meter(): String = Desk.meter(project())

    suspend fun section(): String = Desk.section(project())

    /** Строки обещаний для взгляда агента на приборы (Desk.forAgent). */
    suspend fun forAgent(): List<String> = Desk.forAgent(project())
}
