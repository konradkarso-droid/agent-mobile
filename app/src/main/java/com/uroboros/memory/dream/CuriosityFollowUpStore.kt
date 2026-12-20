package com.uroboros.memory.dream

import android.content.Context
import android.content.SharedPreferences
import com.uroboros.memory.desk.Promises
import com.uroboros.initiative.DeskInitiative
import java.security.MessageDigest

/** Отметка поданной сверки. Содержимое обещаний и сведения об их исполнении здесь не хранятся. */
internal class CuriosityFollowUpStore(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences("curiosity_followups", Context.MODE_PRIVATE))

    fun offered(channel: String, promise: Promises.Promise): Boolean = prefs.contains(key(channel, promise))

    fun note(channel: String, promise: Promises.Promise, now: Long = System.currentTimeMillis()) =
        synchronized(lock) { write(key(channel, promise), now) }

    /** Один показ на повод. У обещания та же отметка, что в обычном ходе экрана.
     * Показ гипотезы о сне не означает, что агент задал вопрос в разговоре. */
    fun claim(offer: DeskInitiative.Offer, now: Long = System.currentTimeMillis()): Boolean = synchronized(lock) {
        val id = offer.promise?.let { key(CuriosityFollowUp.SCREEN, it) }
            ?: digest("desk/${offer.kind}\n${offer.identity}")
        val last = prefs.getLong(id, -1L)
        if (last >= 0 && now - last <= Promises.TERM_MS) return false
        write(id, now)
        true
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
