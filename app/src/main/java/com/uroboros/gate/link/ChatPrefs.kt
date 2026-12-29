package com.uroboros.gate.link

import android.content.Context
import com.uroboros.gate.GateBotApi
import com.uroboros.gate.GateTelegram
import com.uroboros.gate.OwnerFirst
import com.uroboros.memory.ActionType
import com.uroboros.memory.StandingConsent
import com.uroboros.memory.nav.PersonKey
import com.uroboros.memory.nav.PersonMerge
import com.uroboros.search.LinkOrigin

/**
 * Решения владельца для слов в телеграме — в настройках приложения:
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
 * стирает все решения вместе с остальным.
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
    private const val FIRST_AT = "first_at"
    private const val FIRST_BOT = "first_bot"
    private const val FIRST_OWNER = "first_owner"
    private const val FIRST_SENT = "first_sent"
    private const val FIRST_TURN = "first_turn"
    private const val FIRST_REPLY = "first_reply"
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

    @Synchronized
    fun revokeConsent(context: Context) {
        prefs(context).edit().withoutFirst().remove(CONSENT_AT).remove(CONSENT_UNTIL).apply()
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

    @Synchronized
    fun setOwner(context: Context, key: PersonKey, name: String) {
        require(key.id.startsWith("tg:user:")) { "не ключ аккаунта телеграма" }
        prefs(context).edit().withoutFirst().putString(OWNER_KEY, key.id).putString(OWNER_NAME, name).apply()
    }

    @Synchronized
    fun clearOwner(context: Context) {
        prefs(context).edit().withoutFirst().remove(OWNER_KEY).remove(OWNER_NAME).apply()
    }

    // --- Полная копия нового сообщения из приложения только в личку владельца ---

    private fun android.content.SharedPreferences.Editor.withoutFirst() =
        remove(FIRST_AT).remove(FIRST_BOT).remove(FIRST_OWNER)
            .remove(FIRST_SENT).remove(FIRST_TURN).remove(FIRST_REPLY)

    @Synchronized
    fun revokeFirst(context: Context) {
        prefs(context).edit().withoutFirst().apply()
    }

    @Synchronized
    internal fun grantFirst(context: Context, userId: Long, botId: Long): Boolean {
        val route = OwnerFirst(userId, botId, System.currentTimeMillis())
        if (!route.validFor(owner(context)?.key?.let(GateTelegram::userId), GateLink.activeBotId()) ||
            consent(context) == null) return false
        val grant = StandingConsent.grantedByOwner(ActionType.SEND_MESSAGE, route.component, GRANTED_BY,
            route.grantedAt, termMs = StandingConsent.NO_TERM)
        prefs(context).edit().withoutFirst().putLong(FIRST_AT, grant.grantedAt)
            .putLong(FIRST_OWNER, userId).putLong(FIRST_BOT, botId).apply()
        return true
    }

    @Synchronized
    internal fun first(context: Context): OwnerFirst? {
        val p = prefs(context)
        val at = p.getLong(FIRST_AT, 0)
        if (at <= 0 || at > System.currentTimeMillis() || consent(context) == null) return null
        return OwnerFirst(p.getLong(FIRST_OWNER, 0), p.getLong(FIRST_BOT, 0), at).takeIf {
            it.validFor(owner(context)?.key?.let(GateTelegram::userId), GateLink.activeBotId())
        }
    }

    internal fun firstConsent(context: Context, route: OwnerFirst): StandingConsent? =
        if (route != first(context)) null else StandingConsent.restored(
            ActionType.SEND_MESSAGE, route.component, GRANTED_BY, route.grantedAt,
            StandingConsent.NO_TERM, System.currentTimeMillis())

    fun hasFirst(context: Context) = prefs(context).contains(FIRST_AT)

    fun firstStatus(context: Context): String = when {
        !hasFirst(context) -> "выключено"
        first(context) == null -> "пауза, проверьте бота, «Мой тг» и «Отвечать»"
        else -> "целиком в личку владельца"
    }

    @Synchronized
    internal fun rememberFirst(context: Context, route: OwnerFirst, turn: Long, message: Long): Boolean {
        if (route != first(context) || message <= 0) return false
        return prefs(context).edit().putLong(FIRST_TURN, turn).putLong(FIRST_SENT, message)
            .remove(FIRST_REPLY).commit()
    }

    @Synchronized
    internal fun answerFirst(context: Context, m: GateBotApi.Message, bot: Long) {
        if (!m.privateChat || m.replyToMessageId == null) return
        val p = prefs(context)
        val route = first(context) ?: return
        if (!p.contains(FIRST_REPLY) && route.answeredBy(m, bot, p.getLong(FIRST_SENT, 0))) {
            p.edit().putLong(FIRST_REPLY, System.currentTimeMillis()).apply()
        }
    }

    /** Снимаем ожидание только для этой инициативы. Время речи в ленте приложения остаётся своим. */
    @Synchronized
    internal fun replyAt(context: Context, turn: Long?, local: Long?): Long? {
        val p = prefs(context)
        return OwnerFirst.replyAt(local, turn, p.getLong(FIRST_TURN, 0), p.getLong(FIRST_REPLY, 0))
    }

    // --- Имена агента ---

    /** Объявленные владельцем имена агента — все формы, как написаны. */
    fun names(context: Context): List<String> =
        prefs(context).getString(NAMES, null).orEmpty().split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }

    fun setNames(context: Context, text: String) {
        prefs(context).edit().putString(NAMES, text.trim()).apply()
    }
}
