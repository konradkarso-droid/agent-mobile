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
)

/**
 * Для обещания «результат появится в истории» заранее известен путь.
 * До первого запуска нужны и запись поручения, и задание Android. Затем
 * свидетельством становится строка истории с тем же номером. После записи
 * исхода планировщик штатно удаляет поручение. Снимки не атомарны, поэтому
 * отсутствие задания само по себе не доказывает, что поиск сорвался.
 *
 * Сходство запросов здесь ничего не решает. Номера обычного поиска, шагов
 * плана и Telegram имеют другой формат. В сводке нет текста и адресатов.
 */
internal object DeferredProgress {
    private val appId = Regex("deferred:[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}")

    data class Order(val id: String, val runAt: Long)
    data class Queue(val orders: List<Order>, val scheduled: Set<String>?)

    enum class Stage {
        UNKNOWN, MISSING_JOB, WAITING_TIME, WAITING_ANDROID, EARLY, RUNNING, STOPPED, RECORDED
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

    private fun receipt(entry: SearchEntry): Reading = when (entry.status) {
        SearchStatus.SEARCHING -> Reading(Stage.RUNNING, "поиск начат ${time(entry.at)}, итог ещё не записан")
        SearchStatus.FOUND, SearchStatus.EMPTY, SearchStatus.INSUFFICIENT, SearchStatus.INDEX_EMPTY ->
            Reading(Stage.RECORDED, "поиск от ${time(entry.at)} · итог в истории · ${entry.status.label}")
        else -> Reading(Stage.STOPPED, "поиск от ${time(entry.at)} остановлен · ${entry.status.label}")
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
        val pending = orders.filter { it.id !in byId }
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
        entries.firstOrNull { it.status == SearchStatus.SEARCHING }?.let { return receipt(it) }
        pending.minByOrNull { it.runAt }?.let { return observation(it, queue.scheduled, now) }
        return latest?.let(::receipt)
    }
}
