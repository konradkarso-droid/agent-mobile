package com.uroboros.gate

import com.uroboros.util.TextFold

/**
 * Право на забывание относится к ключу отправителя. Из текста не берём ни ключ,
 * ни список людей. В группе требуется ответ боту или его полный @username.
 * В памяти процесса остаются лишь координаты переспроса до истечения срока.
 */
internal class ChatPrivacy {
    data class Route(val bot: Long, val chat: Long, val thread: Long?, val author: Long)
    data class Ticket(val route: Route, val prompt: Long, val at: Long, val grant: String)
    enum class Intent { REQUEST, CONFIRM, CANCEL }

    companion object {
        const val ASK = "Удалить из моей памяти ваши сообщения из всех чатов Telegram, включая архивные записи и связанные выводы? Отменить удаление нельзя. В течение 15 минут ответьте на это сообщение «Подтверждаю удаление» или «Отмена». История в самом Telegram останется."
        const val DONE = "Удалил из своей памяти сообщения и связанные записи, которые удалось определить по вашему ключу Telegram. История в самом Telegram и внешние копии не изменились."
        const val EXPIRED = "Удаление не подтверждено. Попросите меня забыть вас заново и ответьте прямо на мой вопрос."
        private val request = Regex("""(?:пожалуйста,? )?(?:забудь (?:меня|все обо мне|все,? что (?:ты )?знаешь обо мне)|(?:удали|сотри) (?:все (?:сведения |записи |данные )?обо мне|(?:всю )?(?:память|информацию) обо мне|(?:все )?мои данные)|forget me|forget everything about me|delete my data)(?:,? пожалуйста)?""")
        fun route(m: GateBotApi.Message, bot: Long): Route? {
            val user = m.fromId ?: return null
            if (user <= 0 || bot <= 0 || user == bot || m.fromIsBot || m.senderChatId != null ||
                m.edited || m.forwarded || m.documentCaption || m.doc != null || m.voice != null || m.audio != null ||
                m.dateSec <= 0 || m.messageId <= 0 || m.replyToTopicRoot && !m.topicMessage) return null
            if (m.privateChat) {
                if (m.chatType != "private" || m.chatId != user || m.topicMessage) return null
            } else if (m.chatType !in setOf("group","supergroup") || m.chatId >= 0 ||
                m.topicMessage && (m.threadId ?: 0) <= 0) return null
            return Route(bot, m.chatId, m.threadId?.takeIf { m.topicMessage }, user)
        }

        fun intent(m: GateBotApi.Message, me: GateBotApi.Me): Intent? {
            route(m, me.id) ?: return null
            val raw = m.text?.trim()?.takeIf { it.length in 3..180 } ?: return null
            val words = TextFold.fold(raw).replace(Regex(""" +"""), " ").trimEnd('.', '!')
            val mention = me.username?.takeIf { it.isNotBlank() }?.let { "@" + TextFold.fold(it) }
            val named = mention != null && words.substringBefore(' ').trimEnd(',', ':') == mention
            val reply = m.replyToFromId == me.id && !m.replyToTopicRoot
            if (!m.privateChat && !named && !reply) return null
            val phrase = if (named) words.substringAfter(' ', "") else words
            return when {
                request.matches(phrase) -> Intent.REQUEST
                reply && phrase in setOf("подтверждаю удаление", "confirm deletion") -> Intent.CONFIRM
                reply && phrase in setOf("отмена", "нет", "cancel", "no") -> Intent.CANCEL
                else -> null
            }
        }
    }

    private val pending = linkedMapOf<Route, Ticket>()
    @Synchronized fun offer(ticket: Ticket) {
        if (ticket.prompt <= 0 || ticket.grant.isBlank()) return
        pending.entries.removeAll { ticket.at - it.value.at > ChatReply.STALE_MS }
        // Объявленный предел одновременных запросов. Вытеснение отменяет согласие.
        pending.remove(ticket.route)
        if (pending.size >= 64) pending.remove(pending.keys.first())
        pending[ticket.route] = ticket
    }

    @Synchronized fun take(m: GateBotApi.Message, me: GateBotApi.Me, grant: String, now: Long): Ticket? {
        val key = route(m, me.id) ?: return null
        val ticket = pending[key] ?: return null
        if (m.replyToMessageId != ticket.prompt || m.replyToFromId != me.id ||
            m.messageId <= ticket.prompt || m.replyToTopicRoot) return null
        val intent = intent(m, me)
        if (intent != Intent.CONFIRM && intent != Intent.CANCEL) return null
        pending.remove(key)
        return ticket.takeIf { grant == ticket.grant && now - ticket.at in 0..ChatReply.STALE_MS &&
            m.dateSec * 1000L - ticket.at in -999L..ChatReply.STALE_MS }
    }
}
