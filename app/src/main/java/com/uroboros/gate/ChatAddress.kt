package com.uroboros.gate

import com.uroboros.llm.ChatLine
import com.uroboros.memory.nav.AddressSorter
import com.uroboros.memory.nav.AddressSorter.Ring
import com.uroboros.memory.nav.AddressSorter.Sign
import com.uroboros.memory.nav.Place
import com.uroboros.util.TextFold

/**
 * Короткая память о поправке в одной ветке. Доказательство остаётся в самой
 * ленте — исходная реплика, наш служебный переспрос и прямой ответ её автора.
 * Если часть цепочки ушла из окна, возвращаемся к обычной сортировке.
 * Имя из пояснения не создаёт персону и не заменяет ключ из Telegram.
 */
internal object ChatAddress {
    // Пробные границы давности. Окно действует дополнительно к сроку.
    const val WINDOW = 64
    private const val ASK = "Уточнение адресата сообщения №"
    private const val CORRECTION = "Автор уточнил адресата в ответе на переспрос №"
    private const val DAY = 24 * 60 * 60_000L
    private val other = Regex(
        """(?:(?:не|нет)[, ]+)?(?:это )?(?:не тебе|не к тебе|я (?:не тебе|другому|другой) (?:ответил|ответила|писал|писала))"""
    )
    private val named = Regex(
        """(?:[Нн]е|[Нн]ет),\s+(?:это )?я [А-ЯЁ][а-яё-]+(?: [А-ЯЁ][а-яё-]+)? (?:ответил|ответила|писал|писала)"""
    )

    fun askReason(messageId: Long): String? = if (messageId > 0) "$ASK$messageId" else null

    private fun rejects(text: String): Boolean {
        val phrase = text.trim().trimEnd('.', '!', '…')
        val s = TextFold.fold(phrase)
        return s == "нет" || other.matches(s) ||
            (named.matches(phrase) && " тебе " !in s && " вам " !in s)
    }

    /** Историю читаем только при конфликте имени с каналом или при явном отказе. */
    suspend fun refine(
        w: TgWords.Words, self: AddressSorter.Self, repliedId: Long?, route: AddressSorter.Route,
        recent: suspend () -> List<ChatLine>,
    ): AddressSorter.Route {
        val m = w.message
        val recipient = m.replyTo ?: return route
        if (m.place != Place.GROUP || m.sender == self.key ||
            m.mentions.isNotEmpty() || m.textMentions.isNotEmpty() || m.commands.isNotEmpty()) return route
        val correction = route.channel == listOf(Sign.REPLY_TO_ME) && repliedId != null &&
            repliedId > 0 && rejects(m.text)
        val conflict = route.ring == Ring.DOUBTFUL && route.channel == listOf(Sign.REPLY_TO_OTHER) &&
            AddressSorter.Guess.NAME_ADDRESS in route.text
        if (!correction && !conflict) return route
        val lines = recent().take(WINDOW).filter {
            it.chat == w.chat.id && it.thread == w.thread && it.place == Place.GROUP.name
        }
        fun question(id: Long) = lines.singleOrNull {
            it.messageId == id && it.isAgent && it.sender == self.key.id && it.replyTo == m.sender.id &&
                it.text == ChatReply.ASK_TEXT && it.reason?.startsWith(ASK) == true
        }
        if (correction) {
            val ask = question(requireNotNull(repliedId)) ?: return route
            // Telegram округляет время до секунды, часы отправки хранят миллисекунды.
            if (w.atMs - ask.at !in -999L..ChatReply.STALE_MS) return route
            return route.copy(ring = Ring.GENERAL, reason = "$CORRECTION$repliedId")
        }

        val form = AddressSorter.singleAddress(m.text, self.names) ?: return route
        for (note in lines) {
            if (note.isAgent || note.sender != m.sender.id || note.replyTo != self.key.id ||
                note.ring != Ring.GENERAL.name || w.atMs - note.at !in 0..DAY) continue
            val askId = note.reason?.takeIf { it.startsWith(CORRECTION) }
                ?.removePrefix(CORRECTION)?.toLongOrNull() ?: continue
            val ask = question(askId) ?: continue
            val originalId = ask.reason?.removePrefix(ASK)?.toLongOrNull() ?: continue
            val original = lines.singleOrNull { !it.isAgent && it.messageId == originalId &&
                it.sender == m.sender.id && it.replyTo == recipient.id && it.ring == Ring.DOUBTFUL.name } ?: continue
            if (original.id < ask.id && ask.id < note.id &&
                AddressSorter.singleAddress(original.text, self.names) == form)
                return route.copy(ring = Ring.GENERAL, reason = "Тот же автор так обращался к другому участнику в этой ветке")
        }
        return route
    }
}
