package com.uroboros.gate

import com.uroboros.memory.nav.AddressSorter

/**
 * Отвечать ли агенту на сообщение чата сейчас — решение перед ходом модели.
 *
 * ОТВЕТ — МЕХАНИЗМ ТЕРМИНАЛЬНЫЙ: сказанное уходит с телефона и не
 * возвращается. Поэтому сомнительное не отправляется: любое «не знаю» —
 * молчание со строкой причины, а не ответ на удачу. Переспрос по кольцу
 * «сомнительно» — тоже отправка и проходит те же условия.
 *
 * ПОРЯДОК ПРОВЕРОК — порядок ARCHITECTURE.md §0: аварийный стоп и сторож
 * устройства первыми, затем согласие владельца, затем занятость и свежесть.
 *
 * ЧИСЛА — объявленные, не подобранные:
 *  - [MAX_BOT_ANSWERS_IN_A_ROW] — ответов ботам подряд без человека между: тот
 *    же предел 3, что у пакетов (GateTurns); документация телеграма требует
 *    предела от петель между ботами, чисел не даёт;
 *  - [STALE_MS], [STALE_NEWER] — «ветка ушла»: ответ через четверть часа или
 *    после двух десятков чужих сообщений читается ответом не на то. На живом
 *    чате не мерено;
 *  - [MAX_QUEUE] — ждущих ответа на чат.
 *
 * ЧЕГО НЕ УМЕЕТ: бота от человека отличает только по `is_bot` — агент на
 * обычном аккаунте для него человек, и предел глубины на него не действует;
 * разбор по кнопке телеграму не уступает — ответ на сообщение, пришедшее во
 * время него, молчит со строкой (самостоятельные суд и ночь уступают, см.
 * gate.link.ChatLink).
 *
 * Чистый объект.
 */
object ChatReply {

    const val MAX_BOT_ANSWERS_IN_A_ROW = 3
    const val STALE_MS = 15 * 60_000L
    const val STALE_NEWER = 20
    const val MAX_QUEUE = 20

    /** Переспрос по кольцу «сомнительно» — строка кода, не модели. Объявленная. */
    const val ASK_TEXT = "Это мне?"

    data class Inputs(
        val answer: AddressSorter.Answer,
        val emergencyStop: Boolean,
        /** Почему сторож не даёт работать (зона не «норма», потолок), null — даёт. */
        val watchdogRefusal: String?,
        val consentValid: Boolean,
        val nightRunning: Boolean,
        val ageMs: Long,
        /** Чужих сообщений в ветке после этого. */
        val newer: Int,
        val senderIsBot: Boolean,
        /** Своих ответов подряд с последней реплики человека в ветке. */
        val answersSinceHuman: Int,
    )

    sealed class Decision {
        object Answer : Decision()
        object Ask : Decision()
        data class Silent(val why: String) : Decision()
    }

    /** Перед выбором ответа и ещё раз после ожидания права на отправку. */
    fun staleReason(ageMs: Long, newer: Int): String? = when {
        ageMs > STALE_MS -> "ветка ушла: прошло ${ageMs / 60_000} мин"
        newer > STALE_NEWER -> "ветка ушла: после него $newer сообщений"
        else -> null
    }

    fun decide(i: Inputs): Decision {
        if (i.answer == AddressSorter.Answer.SILENT) return Decision.Silent("кольцо велит молчать")
        if (i.emergencyStop) return Decision.Silent("аварийный стоп")
        i.watchdogRefusal?.let { return Decision.Silent("сторож: $it") }
        if (!i.consentValid) return Decision.Silent("нет разрешения отвечать (кнопка «Отвечать» на экране врат)")
        if (i.nightRunning) return Decision.Silent("идёт ночная работа")
        staleReason(i.ageMs, i.newer)?.let { return Decision.Silent(it) }
        if (i.senderIsBot && i.answersSinceHuman >= MAX_BOT_ANSWERS_IN_A_ROW)
            return Decision.Silent("$MAX_BOT_ANSWERS_IN_A_ROW ответа ботам подряд без человека — молчу")
        return if (i.answer == AddressSorter.Answer.ASK) Decision.Ask else Decision.Answer
    }

    /** Строка ветки для [decide]: свой ли ответ и человек ли автор. */
    data class Turn(val isAgent: Boolean, val isBot: Boolean)

    /**
     * Своих ответов подряд с последней реплики человека: [turns] — строки ветки,
     * старые первыми. Реплика бота человеком не считается.
     */
    fun answersSinceHuman(turns: List<Turn>): Int {
        var n = 0
        for (t in turns.asReversed()) {
            if (t.isAgent) n++ else if (!t.isBot) break
        }
        return n
    }
}

/**
 * Адрес первого сообщения задаётся в приложении до генерации. После ожидания
 * в очереди требуется та же пара и та же выдача разрешения. У группы, текущей
 * ветки и автора последней реплики нет права менять этот адрес.
 */
internal data class OwnerFirst(val owner: Long, val bot: Long, val grantedAt: Long) {
    val component get() = "ChatLink: первым владельцу $owner через бота $bot"

    fun validFor(userId: Long?, botId: Long?): Boolean =
        grantedAt > 0 && owner > 0 && bot > 0 && owner != bot && owner == userId && bot == botId

    fun refusal(current: OwnerFirst?, turn: Long, text: String): String? = when {
        current != this || !validFor(owner, bot) -> "изменился адресат, бот или разрешение"
        turn <= grantedAt -> "ход начался до разрешения"
        text.isBlank() -> "нет текста"
        text.length > GateBotApi.TEXT_LIMIT -> "целиком не помещается в одно сообщение"
        else -> null
    }

    /** Только явный ответ на свою копию. Слова и права из одного чата в другой не переносятся. */
    fun answeredBy(m: GateBotApi.Message, botId: Long, sent: Long): Boolean =
        validFor(m.fromId, botId) && m.privateChat && m.chatType == "private" && m.chatId == owner &&
            !m.fromIsBot && !m.forwarded && !m.edited && m.senderChatId == null && !m.text.isNullOrBlank() &&
            sent > 0 && m.replyToMessageId == sent && m.replyToFromId == bot && m.messageId > sent

    companion object {
        fun matchesTurn(turn: Long?, sentTurn: Long): Boolean = sentTurn > 0 && sentTurn == turn
    }
}

/**
 * Группе можно задать один проверяемый вопрос по общему затруднению.
 * Из переписки остаются вид затруднения и координаты, без цитат и имён.
 * Заданная тема не даёт разрешения на действие. Другие темы пока пропускаем.
 */
internal data class GroupRoute(val bot: Long, val chat: Long, val thread: Long?) {
    val valid get() = bot > 0 && chat < 0 && (thread == null || thread > 0)
    val key get() = "$bot/$chat/${thread ?: 0}"
    val component get() = "ChatLink: вопрос по обсуждению $key"

    fun original(m: GateBotApi.Message): Boolean =
        valid && !m.privateChat && m.chatType in setOf("group", "supergroup") && m.chatId == chat &&
            (if (m.topicMessage) m.threadId != null && m.threadId == thread else thread == null) &&
            (m.fromId ?: 0) > 0 && m.fromId != bot && !m.fromIsBot && !m.forwarded && !m.edited &&
            m.senderChatId == null && m.messageId > 0 && m.doc == null && !m.documentCaption &&
            m.voice == null && m.audio == null && !m.text.isNullOrBlank()
}

internal object GroupDiscussion {
    // Объявленные ограничения. Долгое молчание не повод поднимать старый вопрос.
    const val QUIET = 5 * 60_000L
    const val FRESH = 30 * 60_000L
    const val REST = 24 * 60 * 60_000L
    enum class Topic(val signal: Regex, val question: String) {
        BUILD(Regex("""\b(сборк\p{L}*|компиля\p{L}*|кузниц\p{L}*)\b"""),
            "По сборке предлагаю отделить ошибку компиляции от сбоя запуска. До какого шага удалось дойти?"),
        HEAT(Regex("""\b(нагре\p{L}*|перегре\p{L}*|температур\p{L}*|греется)\b"""),
            "По нагреву можно сравнить температуру до и после одной операции. На каком шаге она начинает расти?"),
        SEARCH(Regex("""\b(поиск\p{L}*|индекс\p{L}*)\b"""),
            "По поиску стоит разделить два случая. Нужной страницы нет в индексе или она есть, но не попадает в выдачу?"),
        MEMORY(Regex("""\b(памят\p{L}*|вспом\p{L}*)\b"""),
            "По памяти предлагаю сначала проверить, сохранилась ли запись. Она видна при прямом просмотре?")
    }

    // Без обращения или вопросительного знака нужна явная незакрытая трудность.
    private val issue = Regex("""\b(сбо[йяи]|ошиб\p{L}*|проблем\p{L}*|завис\p{L}*|слом\p{L}*|перегре\p{L}*|греется|падает|вылета\p{L}*|пропал\p{L}*|не (работа|запуска|собира|открыва|наход|вид|сохран|загружа|помн|отвеча)\p{L}*)\b""")
    private val resolved = Regex("""\b(без (ошиб\p{L}*|проблем|сбо\p{L}*)|нет (ошиб\p{L}*|проблем|сбо\p{L}*)|(ошиб\p{L}*|проблем\p{L}*|сбо\p{L}*) (больше )?нет|не (греется|перегре\p{L}*|завис\p{L}*|падает|вылета\p{L}*)|все (нормально|работает|хорошо))\b""")
    private val veto = Regex("""[«»"<>]|https?://|@|\b(отмена|хватит|стоп|решен\p{L}*|решил\p{L}*|почини\p{L}*|заработал\p{L}*|исправил\p{L}*|закрыт\p{L}*|молчи|без бота|не (надо|пиши|вмешивайся|отвечай|спрашивай|нужно|требуется))\b""")
    data class Signal(val topic: Topic, val sender: Long, val at: Long, val row: Long, val grant: Long,
                      val route: GroupRoute)

    fun signal(route: GroupRoute, m: GateBotApi.Message, row: Long, grant: Long, now: Long): Signal? {
        if (grant <= 0 || !route.original(m) || row <= 0 || m.entities.isNotEmpty() ||
            (m.replyToMessageId != null && !m.replyToTopicRoot)) return null
        val at = m.dateSec * 1000L
        if (at <= grant || now - at !in 0..FRESH) return null
        val text = m.text.orEmpty().trim().lowercase().replace('ё','е')
        if (text.length !in 5..600 || veto.containsMatchIn(text) || resolved.containsMatchIn(text)) return null
        if (!issue.containsMatchIn(text) && !(text.endsWith('?') && text.startsWith("почему "))) return null
        val topic = Topic.entries.singleOrNull { it.signal.containsMatchIn(text) } ?: return null
        return Signal(topic, requireNotNull(m.fromId), at, row, grant, route)
    }

    fun reason(a: Signal, b: Signal, now: Long, last: Long, waiting: Long): String? = when {
        a.grant != b.grant || a.route != b.route || !b.route.valid || a.at <= a.grant ||
            a.row >= b.row || a.at > b.at -> "изменилась ветка или разрешение"
        a.topic != b.topic || a.sender == b.sender -> "жду обсуждения одной проблемы двумя людьми"
        waiting < 0 -> "доставка неизвестна, повтор запрещён"
        waiting > 0 -> "жду ответа на мой вопрос"
        last > 0 && now - last < REST -> "пауза после вопроса"
        now - a.at > FRESH -> "обсуждение устарело"
        now - b.at < QUIET -> "не перебиваю разговор"
        else -> null
    }
}
