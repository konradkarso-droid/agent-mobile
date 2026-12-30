package com.uroboros.search

import java.text.DateFormat
import java.util.Date

internal data class DeferredSearchTelegram(
    val botId: Long,
    val chatId: Long,
    val messageId: Long,
    val consentId: String,
    val ownerId: Long = chatId,
    val threadId: Long? = null,
) {
    val requestId get() = "deferred:$botId:$chatId:$messageId"
}

/** Сохранённый разовый поиск и место, куда должен прийти ответ. */
internal data class DeferredSearch(
    val id: String,
    val query: String,
    val runAt: Long,
    val channel: SearchChannel,
    val telegram: DeferredSearchTelegram? = null,
    val reply: String? = null,
    // Готовый текст до подтверждения службой. Сам по себе права показа не даёт.
    val reservedReply: String? = null,
)

/**
 * Для обещания «результат появится в истории» заранее известен путь.
 * До первого запуска нужны и запись поручения, и задание Android. Затем
 * свидетельством становится строка истории с тем же номером. Готовый ответ
 * ждёт ленты в очереди. Отметка о помещении в ленту не доказывает прочтения.
 * Снимки не атомарны, поэтому отсутствие задания само по себе
 * не доказывает, что поиск сорвался.
 *
 * Сходство запросов здесь ничего не решает. Номера обычного поиска, шагов
 * плана и Telegram имеют другой формат. В сводке нет текста и адресатов.
 */
internal object DeferredProgress {
    private val appId = Regex("deferred:[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}")

    fun appRequest(id: String) = appId.matches(id)

    // Если задание ещё есть или расписание недоступно, за незавершённый
    // поиск отвечает Android. С готовой строкой очереди это уже не нужно.
    fun pendingApp(rows: List<DeferredSearch>, scheduled: Set<String>?, now: Long): List<DeferredSearch> {
        val counts = rows.groupingBy { it.id }.eachCount()
        return rows.filter {
            it.channel == SearchChannel.APP && it.telegram == null && appRequest(it.id) &&
                counts[it.id] == 1 && it.runAt in 1..now && validSearchPhrase(it.query.trim()) &&
                (it.reply != null || scheduled != null && it.id !in scheduled)
        }
    }

    fun canRecover(entry: SearchEntry, runAt: Long) =
        entry.channel == SearchChannel.APP && appRequest(entry.requestId) && !entry.refresh &&
            entry.notBefore == runAt && entry.at >= runAt && entry.status == SearchStatus.FOUND &&
            !entry.result?.hits.isNullOrEmpty()

    /** Перед вытеснением последней выдачи занимаем только уже существующее
     * место этого поручения. Никого не добавляем в очередь и не передвигаем. */
    fun reserve(rows: List<DeferredSearch>, entry: SearchEntry, text: String): List<DeferredSearch>? {
        val row = rows.singleOrNull { it.id == entry.requestId } ?: return null
        if (row.channel != SearchChannel.APP || row.telegram != null || row.reply != null ||
            row.reservedReply != null || row.runAt <= 0 || !canRecover(entry, row.runAt) ||
            entry.inChatAt != null || !validSearchPhrase(entry.query) ||
            row.query.trim() != entry.query || text.isBlank()) return null
        return rows.map { if (it === row) it.copy(reservedReply = text) else it }
    }

    data class Order(
        val id: String, val runAt: Long, val ready: Boolean = false, val reserved: Boolean = false,
    )
    data class Queue(val orders: List<Order>, val scheduled: Set<String>?)

    enum class Stage {
        UNKNOWN, MISSING_JOB, WAITING_TIME, WAITING_ANDROID, EARLY, RUNNING, STOPPED, RECORDED, RESERVED, READY, IN_CHAT
    }

    data class Reading(val stage: Stage, val detail: String) {
        val line get() = "Отложенный поиск в приложении · $detail."
        // В короткой строке доски показываем лишь то, что стоит проверить.
        val attention get() = when (stage) {
            Stage.UNKNOWN, Stage.MISSING_JOB, Stage.EARLY, Stage.STOPPED -> line
            else -> null
        }
    }

    private fun time(at: Long) =
        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(at))

    private fun observation(order: Order, scheduled: Set<String>?, now: Long) = when {
        scheduled == null -> Reading(Stage.UNKNOWN, "расписание Android недоступно")
        order.id !in scheduled -> Reading(Stage.MISSING_JOB,
            "поручение на ${time(order.runAt)} сохранено, но задания в расписании Android не вижу. Запуск не подтверждён")
        now < order.runAt -> Reading(Stage.WAITING_TIME, "Android принял задание. Запуск не раньше ${time(order.runAt)}")
        else -> Reading(Stage.WAITING_ANDROID,
            "с ${time(order.runAt)} жду запуска Android. Нужны сеть и достаточный заряд")
    }

    fun inChat(entry: SearchEntry): String? {
        if (entry.channel != SearchChannel.APP || entry.refresh || !appRequest(entry.requestId) ||
            entry.status == SearchStatus.SEARCHING) return null
        return entry.inChatAt?.let { "добавлено в ленту ${time(it)}" }
    }

    private fun receipt(entry: SearchEntry, ready: Boolean = false): Reading {
        val placed = inChat(entry)
        val note = placed ?: if (ready) "ответ ждёт выдачи в ленту" else "выдача не подтверждена"
        return when (entry.status) {
            SearchStatus.SEARCHING -> Reading(Stage.RUNNING, "поиск начат ${time(entry.at)}, итог ещё не записан")
            SearchStatus.FOUND, SearchStatus.EMPTY, SearchStatus.INSUFFICIENT, SearchStatus.INDEX_EMPTY -> {
                val stage = when {
                    placed != null -> Stage.IN_CHAT
                    ready -> Stage.READY
                    else -> Stage.RECORDED
                }
                Reading(stage, "поиск от ${time(entry.at)} · итог в истории · ${entry.status.label} · $note")
            }
            else -> Reading(Stage.STOPPED, "поиск от ${time(entry.at)} остановлен · ${entry.status.label} · $note")
        }
    }

    /** Сначала проверяем незавершённые поручения. Старая удача не должна
     * скрыть потерю задания. История ограничена, исчезновение старого итога
     * из неё не создаёт долг заново. */
    fun inspect(queue: Queue?, history: SearchView, now: Long): Reading? {
        if (queue == null) return Reading(Stage.UNKNOWN, "не удалось прочитать очередь поручений")
        if (history.storageError) return Reading(Stage.UNKNOWN, "не удалось сверить историю поиска")
        val entries = history.entries.filter {
            it.channel == SearchChannel.APP && !it.refresh && appId.matches(it.requestId)
        }
        val orders = queue.orders.filter { appId.matches(it.id) }
        val requests = orders.associateBy { it.id }
        val byId = entries.associateBy { it.requestId }
        if (requests.size != orders.size || byId.size != entries.size)
            return Reading(Stage.UNKNOWN, "номер поручения повторяется, сверка невозможна")
        val pending = orders.filter { !it.ready && !it.reserved && it.id !in byId }
        queue.scheduled?.let { jobs ->
            pending.firstOrNull { it.id !in jobs }?.let { return observation(it, jobs, now) }
        }
        // Даже успешный итог не отменяет расхождения в промежуточной точке.
        // Время по часам телефона, сдвиг часов неотличим от преждевременного запуска.
        val latest = entries.firstOrNull()
        val early = entries.firstOrNull { entry ->
            val order = requests[entry.requestId]
            val limit = order?.runAt ?: entry.notBefore
            (entry == latest || order != null) && limit != null && entry.at < limit
        }
        if (early != null) return Reading(Stage.EARLY,
            "по отметкам времени запуск раньше срока. Стоит сверить часы. В истории · ${early.status.label}")
        for (order in orders) {
            val entry = byId[order.id] ?: continue
            if (entry.notBefore != null && entry.notBefore != order.runAt)
                return Reading(Stage.UNKNOWN, "срок поручения расходится с записью поиска")
            if (!order.ready && !order.reserved && entry.notBefore != null && entry.inChatAt == null &&
                entry.status == SearchStatus.FOUND && queue.scheduled != null && order.id !in queue.scheduled) {
                if (canRecover(entry, order.runAt)) return receipt(entry, ready = true)
                return Reading(Stage.UNKNOWN, "поиск завершён, в очереди нет ответа, выдержки уже недоступны")
            }
        }
        orders.firstOrNull { it.reserved && byId[it.id]?.inChatAt == null }?.let { order ->
            val entry = byId[order.id]
            if (entry != null && (entry.status != SearchStatus.FOUND || entry.notBefore != order.runAt))
                return Reading(Stage.UNKNOWN, "ответ в очереди расходится с историей")
            return when {
                queue.scheduled == null -> Reading(Stage.UNKNOWN, "ответ сохранён, расписание Android недоступно")
                order.id in queue.scheduled -> Reading(Stage.RESERVED, "ответ сохранён, жду завершения задания Android")
                else -> Reading(Stage.READY, "ответ сохранён в очереди и ждёт выдачи в ленту")
            }
        }
        orders.firstOrNull { it.ready && byId[it.id]?.inChatAt == null }?.let { order ->
            val entry = byId[order.id] ?: return Reading(Stage.READY, "ответ ждёт выдачи в ленту, записи в истории уже нет")
            if (entry.status == SearchStatus.SEARCHING)
                return Reading(Stage.UNKNOWN, "готовый ответ расходится с записью поиска")
            return receipt(entry, ready = true)
        }
        entries.firstOrNull { it.status == SearchStatus.SEARCHING }?.let { return receipt(it) }
        pending.minByOrNull { it.runAt }?.let { return observation(it, queue.scheduled, now) }
        return latest?.let { receipt(it) }
    }
}

/** Пока мешают ресурсы, поручение остаётся за Android. Запрет владельца имеет приоритет. */
internal object SearchRetry {
    fun powerReason(
        seen: Boolean, percent: Int?, charging: Boolean, floor: Int, comfort: Boolean, temperature: Double?,
    ): String? {
        if (!seen || percent == null && !charging) return "жду показаний питания"
        val reasons = listOfNotNull(
            if (!charging && percent != null && percent < floor) "заряд $percent%, без зарядки нужно от $floor%" else null,
            if (comfort) null else "жду безопасной температуры" + (temperature?.let { " (батарея $it °C)" } ?: ""),
        )
        return reasons.joinToString(", ").ifEmpty { null }
    }

    /** Не теряем готовый ответ при потере сети. Без новых попыток при пустой выдаче в исправной сети. */
    fun reason(status: SearchStatus?, power: String?, offline: Boolean): String? = when {
        status == SearchStatus.BUSY -> "сейчас занят другим поиском"
        status == SearchStatus.FOUND || status == SearchStatus.UPDATED -> null
        power != null && status in listOf(null, SearchStatus.STOPPED, SearchStatus.DENIED) -> power
        offline && status in listOf(SearchStatus.EMPTY, SearchStatus.INDEX_EMPTY, SearchStatus.CRAWL_FAILED,
            SearchStatus.TIMED_OUT, SearchStatus.UNAVAILABLE, SearchStatus.INSUFFICIENT) -> "нет доступа к интернету"
        else -> null
    }

    fun canRepeat(old: SearchEntry, query: String, resume: Boolean, retryInterrupted: Boolean) =
        retryInterrupted && resume && !old.refresh && old.query == query && old.requestId.startsWith("deferred:") &&
            old.status in setOf(SearchStatus.STOPPED, SearchStatus.CRAWL_FAILED, SearchStatus.UNAVAILABLE,
                SearchStatus.TIMED_OUT, SearchStatus.INDEX_EMPTY, SearchStatus.EMPTY, SearchStatus.INSUFFICIENT)
}
