package com.uroboros.memory.dream

import android.content.Context
import android.content.SharedPreferences
import com.uroboros.memory.desk.Promises
import com.uroboros.initiative.DeskInitiative
import com.uroboros.initiative.LocalTools
import com.uroboros.initiative.StudyProbe
import java.security.MessageDigest

/** Раздельные отметки показа и ответа владельца. В настройках только отпечатки и время. */
internal class CuriosityFollowUpStore(
    private val prefs: SharedPreferences,
    private val mirror: SharedPreferences? = null,
) {
    constructor(context: Context) : this(
        context.getSharedPreferences("curiosity_followups", Context.MODE_PRIVATE),
        context.getSharedPreferences("promise_mirror", Context.MODE_PRIVATE),
    )

    fun offered(channel: String, promise: Promises.Promise): Boolean =
        prefs.contains(key(channel, promise)) || (channel == CuriosityFollowUp.SCREEN && closed(promise))

    fun closed(promise: Promises.Promise): Boolean = promise.to == null && !promise.together &&
        DeskInitiative.Resolution.values().any { prefs.contains(resolutionKey(it, promise)) }

    private fun resolutionKey(kind: DeskInitiative.Resolution, promise: Promises.Promise) =
        key("screen/${kind.name}/${promise.asked}", promise)

    private fun unresolvedKey(promise: Promises.Promise) = key("screen/open/${promise.asked}", promise)

    fun screenMark(promise: Promises.Promise, now: Long): CuriosityFollowUp.PromiseMark = synchronized(lock) {
        val shown = prefs.getLong(key(CuriosityFollowUp.SCREEN, promise), -1L)
        when {
            closed(promise) -> CuriosityFollowUp.PromiseMark.SEEN
            shown < 0 -> CuriosityFollowUp.PromiseMark.NEW
            shown in promise.at..now && prefs.getLong(unresolvedKey(promise), -1L) in shown..now ->
                CuriosityFollowUp.PromiseMark.UNRESOLVED
            else -> CuriosityFollowUp.PromiseMark.SEEN
        }
    }

    fun resolve(promise: Promises.Promise, reply: String, now: Long = System.currentTimeMillis()): String? =
        synchronized(lock) {
            if (promise.to != null || promise.together || promise.asked.isNullOrBlank() ||
                now - promise.at !in 0..Promises.TERM_MS || closed(promise) ||
                !prefs.contains(key(CuriosityFollowUp.SCREEN, promise))) return@synchronized null
            val result = DeskInitiative.resolution(reply)
            if (reply.isNotBlank()) observe(promise, now, when (result) {
                DeskInitiative.Resolution.CONFIRMED -> PromiseMirror.Fact.DONE
                DeskInitiative.Resolution.RELEASED -> PromiseMirror.Fact.RELEASED
                null -> PromiseMirror.Fact.UNCLEAR
            })
            if (result == null) {
                // Сюда попадает реплика сразу после вопроса в ленте. Молчание,
                // подсказка модели и показ сами по себе не дают такого наблюдения.
                if (reply.isNotBlank()) write(unresolvedKey(promise), now)
                return@synchronized null
            }
            write(resolutionKey(result, promise), now)
            result.answer
        }

    fun note(channel: String, promise: Promises.Promise, now: Long = System.currentTimeMillis()) =
        synchronized(lock) { write(key(channel, promise), now) }

    /** Один показ на повод. У обещания та же отметка, что в обычном ходе экрана.
     * Показ гипотезы о сне не означает, что агент задал вопрос в разговоре. */
    fun claim(offer: DeskInitiative.Offer, now: Long = System.currentTimeMillis()): Boolean = synchronized(lock) {
        val id = offerKey(offer)
        val last = prefs.getLong(id, -1L)
        if (last >= 0 && now - last <= Promises.TERM_MS) return false
        write(id, now)
        offer.promise?.let { observe(it, now, PromiseMirror.Fact.WAIT) }
        true
    }

    // Отдельное окно не вытесняет отметки о показе и закрытии. Сбой
    // измерения не должен сорвать вопрос или явный ответ владельца.
    private fun recent(now: Long) = mirror?.all.orEmpty().mapNotNull { (key, value) ->
        val at = value as? Long ?: return@mapNotNull null
        if (now - at !in 0..Promises.TERM_MS) return@mapNotNull null
        val parts = key.split('/')
        if (parts.size != 3 || parts[0].length != 64) return@mapNotNull null
        val fact = PromiseMirror.Fact.entries.firstOrNull { it.name == parts[2] } ?: return@mapNotNull null
        PromiseMirror.Entry(parts[0], at, parts[1].toBooleanStrictOrNull(), fact)
    }.sortedByDescending { it.at }

    fun mirrorLine(now: Long = System.currentTimeMillis()): String = synchronized(lock) {
        runCatching { PromiseMirror.line(recent(now)) }.getOrDefault("Обещания · сверка недоступна")
    }

    private fun observe(promise: Promises.Promise, now: Long, fact: PromiseMirror.Fact) {
        val target = mirror ?: return
        if (promise.to != null || promise.together || promise.asked.isNullOrBlank() ||
            now - promise.at !in 0..Promises.TERM_MS) return
        runCatching {
            val id = key("screen/mirror/${promise.asked}", promise)
            val rows = recent(now)
            val old = rows.firstOrNull { it.id == id }
            val change = when {
                fact == PromiseMirror.Fact.WAIT && old == null ->
                    PromiseMirror.Entry(id, now, PromiseMirror.forecast(rows))
                fact != PromiseMirror.Fact.WAIT && old?.fact == PromiseMirror.Fact.WAIT ->
                    old.copy(at = now, fact = fact)
                else -> return
            }
            val keep = listOf(change) + rows.filterNot { it.id == id }.take(MIRROR_SIZE - 1)
            fun slot(e: PromiseMirror.Entry) = "${e.id}/${e.prediction}/${e.fact.name}"
            val edit = target.edit()
            for (gone in target.all.keys - keep.map(::slot).toSet()) edit.remove(gone)
            edit.putLong(slot(change), change.at).apply()
        }
    }

    private fun offerKey(offer: DeskInitiative.Offer) = offer.promise?.let { key(CuriosityFollowUp.SCREEN, it) }
        ?: digest("desk/${offer.kind}\n${offer.identity}")

    /** Только явная оценка показанного предложения. Сохраняем время и
     * отпечаток вида проверки, без текста, пути, исходников и ответа модели. */
    fun rate(offer: DeskInitiative.Offer, useful: Boolean, now: Long = System.currentTimeMillis()): Boolean =
        synchronized(lock) {
            val key = when (offer.kind) {
                DeskInitiative.Kind.TEST_CHANGE -> "test-change/${offer.check ?: return false}"
                DeskInitiative.Kind.LOCAL -> "local/${offer.tool ?: return false}"
                else -> return false
            }
            val shown = prefs.getLong(offerKey(offer), -1L)
            val rated = digest("rated/${offer.identity}")
            if (shown < 0 || now - shown !in 0..Promises.TERM_MS || prefs.getLong(rated, -1L) >= shown) return false
            write(rated, now)
            write(digest("$key/$useful"), now)
            true
        }

    /** Наблюдение не подменяет оценку. Сбой на контрольной паре делает тему срочной
     * до успешного повтора. Отсутствие результата не опровергает прежнее наблюдение. */
    fun measured(topic: CuriosityFollowUp.Check, outcome: StudyProbe.Outcome, now: Long) {
        if (outcome == StudyProbe.Outcome.UNKNOWN) return
        val mismatch = outcome == StudyProbe.Outcome.MISMATCH
        synchronized(lock) { write(digest("mismatch/$topic/$mismatch"), now) }
    }

    fun weight(topic: CuriosityFollowUp.Check, now: Long = System.currentTimeMillis()): Int {
        val personal = priority("test-change/$topic", now)
        return if (personal != 0) personal else priority("mismatch/$topic", now).coerceAtLeast(0)
    }

    fun preference(tool: LocalTools.Tool, now: Long) = priority("local/$tool", now)

    // Время последней проверки относится только к наличию данных. По нему
    // нельзя заключить, что гипотеза верна или предложение было полезным.
    fun observed(tool: LocalTools.Tool, measured: Boolean, now: Long) =
        synchronized(lock) { write(digest("measured/$tool/$measured"), now) }

    fun missed(tool: LocalTools.Tool, now: Long) = priority("measured/$tool", now) < 0

    fun alreadyShown(tool: LocalTools.Tool, now: Long): Boolean = synchronized(lock) {
        val at = prefs.getLong(digest("desk/LOCAL\nlocal/$tool"), -1L)
        at >= 0 && now - at in 0..Promises.TERM_MS
    }

    private fun priority(key: String, now: Long): Int = synchronized(lock) {
        fun last(useful: Boolean) = prefs.getLong(digest("$key/$useful"), -1L)
            .takeIf { it >= 0 && now - it in 0..Promises.TERM_MS } ?: -1L
        last(true).compareTo(last(false))
    }

    private fun write(id: String, now: Long) {
        val entries = prefs.all.entries.filter { (it.value as? Long)?.let { at ->
            now - at in 0..Promises.TERM_MS
        } == true }.sortedByDescending { it.value as Long }
        val retained = entries.take(MAX_MARKS - 1).mapTo(HashSet()) { it.key }
        val edit = prefs.edit()
        for (old in prefs.all.keys - retained) edit.remove(old)
        edit.putLong(id, now).apply()
    }

    private fun key(channel: String, promise: Promises.Promise): String {
        val input = "$channel\n${promise.at}\n${promise.sentence}"
        return digest(input)
    }

    private fun digest(input: String): String {
        return MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private companion object {
        val lock = Any()
        // Объявленный предел локальных отметок за срок доски.
        const val MAX_MARKS = 128
        // Объявленный предел наблюдений личной доски за тот же срок.
        const val MIRROR_SIZE = 8
    }
}
