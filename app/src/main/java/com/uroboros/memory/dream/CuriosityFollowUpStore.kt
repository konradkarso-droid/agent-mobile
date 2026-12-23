package com.uroboros.memory.dream

import android.content.Context
import android.content.SharedPreferences
import com.uroboros.memory.desk.Promises
import com.uroboros.initiative.DeskInitiative
import java.security.MessageDigest

/** Раздельные отметки показа и ответа владельца. В настройках только отпечатки и время. */
internal class CuriosityFollowUpStore(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences("curiosity_followups", Context.MODE_PRIVATE))

    fun offered(channel: String, promise: Promises.Promise): Boolean =
        prefs.contains(key(channel, promise)) || (channel == CuriosityFollowUp.SCREEN && closed(promise))

    fun closed(promise: Promises.Promise): Boolean = promise.to == null && !promise.together &&
        DeskInitiative.Resolution.values().any { prefs.contains(resolutionKey(it, promise)) }

    private fun resolutionKey(kind: DeskInitiative.Resolution, promise: Promises.Promise) =
        key("screen/${kind.name}/${promise.asked}", promise)

    fun resolve(promise: Promises.Promise, reply: String, now: Long = System.currentTimeMillis()): String? =
        synchronized(lock) {
            if (promise.to != null || promise.together || promise.asked.isNullOrBlank() ||
                now - promise.at !in 0..Promises.TERM_MS || closed(promise) ||
                !prefs.contains(key(CuriosityFollowUp.SCREEN, promise))) return@synchronized null
            val result = DeskInitiative.resolution(reply) ?: return@synchronized null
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
        true
    }

    private fun offerKey(offer: DeskInitiative.Offer) = offer.promise?.let { key(CuriosityFollowUp.SCREEN, it) }
        ?: digest("desk/${offer.kind}\n${offer.identity}")

    /** Только явная оценка показанного предложения. Сохраняем время и
     * отпечаток вида проверки, без текста, пути, исходников и ответа модели. */
    fun rate(offer: DeskInitiative.Offer, useful: Boolean, now: Long = System.currentTimeMillis()): Boolean =
        synchronized(lock) {
            val topic = offer.check ?: return false
            if (offer.kind != DeskInitiative.Kind.TEST_CHANGE) return false
            val shown = prefs.getLong(offerKey(offer), -1L)
            val rated = digest("rated/${offer.identity}")
            if (shown < 0 || now - shown !in 0..Promises.TERM_MS || prefs.getLong(rated, -1L) >= shown) return false
            write(rated, now)
            write(digest("test-change/$topic/$useful"), now)
            true
        }

    fun weight(topic: CuriosityFollowUp.Check, now: Long = System.currentTimeMillis()): Int = synchronized(lock) {
        fun last(useful: Boolean) = prefs.getLong(digest("test-change/$topic/$useful"), -1L)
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
    }
}
