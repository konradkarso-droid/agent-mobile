package com.uroboros.gate.link

import android.content.Context
import com.uroboros.memory.ActionType
import com.uroboros.memory.StandingConsent
import com.uroboros.memory.nav.PersonKey
import com.uroboros.memory.nav.PersonMerge
import com.uroboros.search.LinkOrigin

/**
 * Четыре решения владельца для слов в телеграме — в настройках приложения:
 * согласие отвечать ([StandingConsent]), разрешение на ссылки в группах
 * ([groupLinks]), «это я» (его номер в телеграме) и имена агента для
 * сортировщика. Пишет их только экран врат за замком ([GateActivity]).
 *
 * ПОЧЕМУ НЕ В БАЗЕ ПАМЯТИ. Это не записи о мире, а настройки канала: что
 * владелец разрешил и кто он в телеграме. Записи из телеграма сами несут
 * ключ того, кто сказал (memory.Sticker.speaker), поэтому снятая отметка
 * «это я» не теряет, чьи они.
 *
 * ЧЕГО НЕ УМЕЕТ: в выгрузку баз не попадает; очистка данных приложения
 * стирает все четыре решения вместе с остальным.
 */
object ChatPrefs {

    private const val PREFS = "uroboros_chat"
    private const val CONSENT_AT = "consent_at"
    private const val CONSENT_UNTIL = "consent_until"
    private const val OWNER_KEY = "owner_key"
    private const val OWNER_NAME = "owner_name"
    private const val NAMES = "agent_names"
    private const val GROUP_LINKS_AT = "group_links_at"
    private const val GROUP_LINKS_UNTIL = "group_links_until"
    private const val VOICE_REPLIES = "voice_replies"

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // --- Согласие отвечать ---

    /**
     * Действующее согласие или null (не давали, снято, истекло).
     *
     * Согласие, данное на срок до того, как срок сняли (StandingConsent,
     * «ЗАЧЕМ»), и ещё не истёкшее, здесь же становится бессрочным: владелец
     * его давал, и нажимать ещё раз ради того же решения не должен. Истёкшее
     * не оживает — его даёт только кнопка.
     */
    fun consent(context: Context, now: Long = System.currentTimeMillis()): StandingConsent? {
        val p = prefs(context)
        val at = p.getLong(CONSENT_AT, 0L).takeIf { it > 0 } ?: return null
        val held = StandingConsent.restored(ActionType.SEND_MESSAGE, ChatLink.REQUESTED_BY, GRANTED_BY, at, p.getLong(CONSENT_UNTIL, 0L), now)
            ?: return null
        if (held.openEnded) return held
        p.edit().putLong(CONSENT_UNTIL, StandingConsent.NO_TERM).apply()
        return StandingConsent.restored(ActionType.SEND_MESSAGE, ChatLink.REQUESTED_BY, GRANTED_BY, at, StandingConsent.NO_TERM, now)
    }

    /** Только кнопка владельца на экране врат. Без срока — до «Снять» или аварийного стопа. */
    fun grantConsent(context: Context, now: Long = System.currentTimeMillis()): StandingConsent {
        val c = StandingConsent.grantedByOwner(
            ActionType.SEND_MESSAGE, ChatLink.REQUESTED_BY, GRANTED_BY, now, termMs = StandingConsent.NO_TERM,
        )
        prefs(context).edit().putLong(CONSENT_AT, c.grantedAt).putLong(CONSENT_UNTIL, c.expiresAt).apply()
        return c
    }

    fun revokeConsent(context: Context) {
        prefs(context).edit().remove(CONSENT_AT).remove(CONSENT_UNTIL).apply()
    }

    private const val GRANTED_BY = "владелец, кнопкой на экране врат за замком"

    // --- Разрешение на ссылки в группах телеграма ---

    /**
     * Отдельное разрешение владельца открывать ссылки в группах телеграма
     * (переход по присланой ссылке — см. [LinkFollow]). Стоит рядом с
     * согласием отвечать, но не сливается с ним: сняв одно, владелец не
     * должен молча менять другое. Как и согласие, переживает перезапуски и
     * снимается кнопкой или аварийным стопом.
     */
    fun groupLinks(context: Context, now: Long = System.currentTimeMillis()): StandingConsent? {
        val p = prefs(context)
        val at = p.getLong(GROUP_LINKS_AT, 0L).takeIf { it > 0 } ?: return null
        val until = p.getLong(GROUP_LINKS_UNTIL, StandingConsent.NO_TERM)
        return StandingConsent.restored(ActionType.NETWORK_CALL, LinkOrigin.GROUP.requestedBy, GRANTED_BY, at, until, now)
    }

    /** Только кнопка владельца на экране врат. Без срока — до «Снять» или аварийного стопа. */
    fun grantGroupLinks(context: Context, now: Long = System.currentTimeMillis()): StandingConsent {
        val c = StandingConsent.grantedByOwner(
            ActionType.NETWORK_CALL, LinkOrigin.GROUP.requestedBy, GRANTED_BY, now, termMs = StandingConsent.NO_TERM,
        )
        prefs(context).edit().putLong(GROUP_LINKS_AT, c.grantedAt).putLong(GROUP_LINKS_UNTIL, c.expiresAt).apply()
        return c
    }

    fun revokeGroupLinks(context: Context) {
        prefs(context).edit().remove(GROUP_LINKS_AT).remove(GROUP_LINKS_UNTIL).apply()
    }

    // --- Голосовые ответы ---

    /** Разрешено ли отвечать голосовым сообщением на входящее голосовое; по умолчанию выключено. */
    fun voiceReplies(context: Context): Boolean = prefs(context).getBoolean(VOICE_REPLIES, false)

    /** Переключить голосовые ответы; текстовый ответ от настройки не зависит. */
    fun toggleVoiceReplies(context: Context): Boolean {
        val next = !voiceReplies(context)
        prefs(context).edit().putBoolean(VOICE_REPLIES, next).apply()
        return next
    }

    // --- «Это я» ---

    /** Отметка владельца: связь его ключа на экране с номером в телеграме, и как он там назван. */
    data class Owner(val merge: PersonMerge, val name: String) {
        val key: PersonKey get() = merge.second
    }

    fun owner(context: Context): Owner? {
        val p = prefs(context)
        val key = p.getString(OWNER_KEY, null)?.takeIf { it.startsWith("tg:user:") } ?: return null
        return Owner(PersonMerge(PersonKey.OWNER, PersonKey(key)), p.getString(OWNER_NAME, null) ?: key)
    }

    fun setOwner(context: Context, key: PersonKey, name: String) {
        require(key.id.startsWith("tg:user:")) { "не ключ аккаунта телеграма" }
        prefs(context).edit().putString(OWNER_KEY, key.id).putString(OWNER_NAME, name).apply()
    }

    fun clearOwner(context: Context) {
        prefs(context).edit().remove(OWNER_KEY).remove(OWNER_NAME).apply()
    }

    // --- Имена агента ---

    /** Объявленные владельцем имена агента — все формы, как написаны. */
    fun names(context: Context): List<String> =
        prefs(context).getString(NAMES, null).orEmpty().split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }

    fun setNames(context: Context, text: String) {
        prefs(context).edit().putString(NAMES, text.trim()).apply()
    }
}
