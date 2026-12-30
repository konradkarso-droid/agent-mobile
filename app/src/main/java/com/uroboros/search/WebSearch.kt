package com.uroboros.search

import java.net.URI
import java.text.DateFormat
import java.util.Date
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal enum class SearchChannel(val label: String) {
    APP("приложение"), TELEGRAM("Telegram"),
}

internal enum class SearchStatus(val label: String) {
    SEARCHING("ищу"), FOUND("источники найдены"), EMPTY("в проиндексированных источниках совпадений нет"),
    INSUFFICIENT("выдержек недостаточно"),
    NOT_CONFIGURED("прежний поиск не был настроен"),
    INDEX_EMPTY("локальный индекс пуст"), UPDATED("обход завершён"),
    CRAWL_FAILED("источники не удалось обновить"),
    UNAVAILABLE("локальный поиск недоступен"), DENIED("сетевой запрос отклонён"),
    STOPPED("поиск остановлен"), TIMED_OUT("истекло время поиска"),
    STORAGE_ERROR("история поиска недоступна"), BUSY("уже идёт поиск или обновление источников"),
    INVALID("нужна непустая поисковая фраза до $MAX_QUERY_LENGTH знаков"),
}

internal const val MAX_QUERY_LENGTH = 300
internal const val SEARCH_LIMIT = 4

internal fun validSearchPhrase(phrase: String): Boolean =
    phrase.isNotEmpty() && phrase.length <= MAX_QUERY_LENGTH &&
        phrase.none { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }

internal data class SearchEntry(
    val id: String,
    val requestId: String,
    val query: String,
    val channel: SearchChannel,
    val at: Long,
    val status: SearchStatus,
    val count: Int = 0,
    val refresh: Boolean = false,
    val result: SearchResult? = null,
    // Граница запуска, известная до работы. Старым записям её не приписываем.
    val notBefore: Long? = null,
    // Только для отложенного поиска приложения. Строка есть в экранной ленте.
    val inChatAt: Long? = null,
)

internal data class SearchResult(val hits: List<SearchHit>, val detail: String?, val answer: String?) {
    companion object {
        fun from(hits: List<SearchHit>, detail: String?, answer: String?): SearchResult? {
            val sources = hits.mapNotNull { SearchHit.from(it.title, it.url, it.description) }
                .distinctBy { it.url }.take(SEARCH_LIMIT)
            val note = detail?.take(1_800)?.trimEnd { it.isHighSurrogate() }?.ifBlank { null }
            val summary = answer?.take(1_100)?.trimEnd { it.isHighSurrogate() }?.ifBlank { null }
            if (sources.isEmpty() && note == null && summary == null) return null
            return SearchResult(sources, note, summary)
        }
    }
}

internal data class SearchHit(val title: String, val url: String, val description: String) {
    companion object {
        fun from(title: String, url: String, description: String): SearchHit? {
            if (url.length > 480) return null
            val address = runCatching { URI(url) }.getOrNull() ?: return null
            if (!address.scheme.equals("https", ignoreCase = true) || address.host == null ||
                address.rawUserInfo != null || address.port !in listOf(-1, 443)
            ) return null

            val heading = plainText(title, 140).ifBlank { address.host }
            val snippet = plainText(description, 260)
            if (snippet.isBlank()) return null
            return SearchHit(heading, address.toASCIIString().takeIf { it.length <= 480 } ?: return null, snippet)
        }

        private fun plainText(value: String, limit: Int): String = buildString {
            for (character in value) {
                if (length >= limit) break
                when {
                    character.isWhitespace() -> if (isNotEmpty() && last() != ' ') append(' ')
                    character.isISOControl() || Character.getType(character) == Character.FORMAT.toInt() -> Unit
                    else -> append(character)
                }
            }
            if (isNotEmpty() && last().isHighSurrogate()) deleteCharAt(lastIndex)
        }.trim()
    }
}

internal data class SearchView(
    val entries: List<SearchEntry> = emptyList(),
    val storageError: Boolean = false,
) {
    fun latestReply(): SearchReply {
        if (storageError) return SearchReply(SearchStatus.STORAGE_ERROR.label)
        val entry = entries.firstOrNull { !it.refresh } ?: return SearchReply("Поисков ещё не было.")
        return resultReply(entry)
    }

    fun latestText(): String = latestReply().text

    fun historyText(showAppDelivery: Boolean = false): String {
        val searches = entries.filterNot { it.refresh }
        if (searches.isEmpty() || storageError) return latestText()
        return searches.take(5).joinToString("\n") {
            val placed = if (showAppDelivery) DeferredProgress.inChat(it) else null
            "• " + it.timeLabel() + " · " + it.channel.label + " · «" + it.query + "» · " + it.status.label +
                (placed?.let { note -> " · $note" } ?: "")
        }
    }

}

private fun SearchEntry.timeLabel(): String =
    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(at))

internal data class SearchReply(
    val text: String,
    val duplicate: Boolean = false,
    val chatText: String = text,
    val sourceUrls: List<String> = emptyList(),
    val historySaved: Boolean = true,
    val hits: List<SearchHit> = emptyList(),
    val offersRefresh: Boolean = false,
    // Общая короткая реплика для ленты приложения и Telegram. Полный текст остаётся в результате.
    val screenLead: String? = null,
    val status: SearchStatus? = null,
)

private fun resultReply(entry: SearchEntry): SearchReply {
    val result = entry.result
    val hits = result?.hits.orEmpty()
    val answer = result?.answer
    val body = buildString {
        answer?.let { appendLine(it) }
        if (hits.isNotEmpty()) {
            if (isNotEmpty()) appendLine()
            appendLine(if (answer == null) "По выдержкам из поиска" else "Источники")
            hits.forEachIndexed { index, hit ->
                appendLine("\n" + (index + 1) + ". " + hit.title)
                if (answer == null) appendLine(hit.description)
                appendLine(hit.url)
            }
        } else if (entry.status == SearchStatus.FOUND) {
            appendLine("Источников было " + entry.count + ". Выдержки больше недоступны.")
        }
        result?.detail?.let {
            if (isNotEmpty()) appendLine()
            appendLine(it)
        }
    }.trimEnd()
    val heading = "«${entry.query}» · ${entry.channel.label} · ${entry.status.label}"
    return SearchReply(
        text = listOf(heading, body).filter { it.isNotEmpty() }.joinToString("\n"),
        status = entry.status,
        chatText = body.ifEmpty { entry.status.label },
        sourceUrls = hits.map { it.url },
        hits = hits,
        screenLead = when {
            entry.status != SearchStatus.FOUND || hits.isEmpty() -> null
            answer != null -> answer
            else -> "Нашёл источники. Готового ответа нет, показываю выдержки."
        },
    )
}

internal data class SearchPage(
    val hits: List<SearchHit>,
    val reportedHits: Boolean = hits.isNotEmpty(),
    val status: SearchStatus? = null,
    val detail: String? = null,
    val answer: String? = null,
)

internal fun interface SearchProvider {
    suspend fun search(query: String): SearchPage
}

/**
 * Один активный запрос на оба канала. На диск попадают поручения, исходы и
 * выдача последнего поиска. Обновление индекса сохраняет эту выдачу.
 * Лимиты объявлены для коротких выдержек. Они не оценивают пригодность статьи.
 */
internal class WebSearch(
    private val history: SearchHistory,
    private val stopped: Flow<Boolean>,
    private val blocked: () -> Boolean,
    private val available: () -> Boolean,
    private val authorize: suspend (SearchChannel) -> Boolean,
    private val provider: SearchProvider,
    private val requestTimeoutMs: Long = 15_000,
    private val now: () -> Long = System::currentTimeMillis,
    private val reserveBeforeDrop: ((SearchEntry, String) -> Boolean)? = null,
) {
    private val active = Mutex()
    private val updates = Mutex()
    private val view = MutableStateFlow(SearchView())
    private var initialized = false
    val state: StateFlow<SearchView> get() = view

    suspend fun snapshot(): SearchView = updates.withLock { load(); view.value }

    suspend fun search(
        query: String,
        channel: SearchChannel,
        requestId: String = UUID.randomUUID().toString(),
        stillAllowed: () -> Boolean = { true },
        onAccepted: () -> Unit = {},
        refresh: Boolean = false,
        resume: Boolean = false,
        notBefore: Long? = null,
        retryInterrupted: Boolean = false,
        operation: (suspend () -> SearchPage)? = null,
    ): SearchReply {
        val phrase = query.trim()
        if (!validSearchPhrase(phrase)) return SearchReply(SearchStatus.INVALID.label)

        if (resume) {
            active.lock()
        } else if (!active.tryLock()) {
            val duplicate = snapshot().entries.any { it.channel == channel && it.requestId == requestId }
            return SearchReply(if (duplicate) "" else SearchStatus.BUSY.label, duplicate, status = SearchStatus.BUSY)
        }
        try {
            var entry = SearchEntry(UUID.randomUUID().toString(), requestId, phrase, channel, now(), SearchStatus.SEARCHING,
                refresh = refresh, notBefore = notBefore)
            val previous = snapshot()
            val existing = previous.entries.firstOrNull { it.channel == channel && it.requestId == requestId }
            if (existing != null) {
                if (!SearchRetry.canRepeat(existing, phrase, resume, retryInterrupted)) {
                    return if (resume) resultReply(existing) else SearchReply("", duplicate = true)
                }
                if (!stillAllowed() || blocked()) return resultReply(existing)
                entry = entry.copy(id = existing.id)
            }
            if (!save(entry)) return SearchReply(SearchStatus.STORAGE_ERROR.label, historySaved = false)
            onAccepted()

            var result: SearchResult? = null
            val status = try {
                when {
                    !authorize(channel) -> if (blocked()) SearchStatus.STOPPED else SearchStatus.DENIED
                    blocked() -> SearchStatus.STOPPED
                    !stillAllowed() -> SearchStatus.DENIED
                    !available() -> SearchStatus.NOT_CONFIGURED
                    else -> {
                        val found = withTimeoutOrNull(requestTimeoutMs) {
                            untilStopped { operation?.invoke() ?: provider.search(phrase) }
                        }
                        if (blocked()) SearchStatus.STOPPED
                        else if (!stillAllowed()) SearchStatus.DENIED
                        else if (found == null) SearchStatus.TIMED_OUT
                        else {
                            result = SearchResult.from(found.hits, found.detail, found.answer)
                            found.status ?: when {
                                result?.hits?.isNotEmpty() == true -> SearchStatus.FOUND
                                found.reportedHits -> SearchStatus.INSUFFICIENT
                                else -> SearchStatus.EMPTY
                            }
                        }
                    }
                }
            } catch (_: SearchStopped) {
                SearchStatus.STOPPED
            } catch (cancelled: CancellationException) {
                withContext(NonCancellable) { save(entry.copy(status = SearchStatus.STOPPED)) }
                throw cancelled
            } catch (_: Exception) {
                SearchStatus.UNAVAILABLE
            }
            val finished = entry.copy(status = status, count = result?.hits?.size ?: 0, result = result)
            val stored = withContext(NonCancellable) { save(finished) }
            if (!stored) return SearchReply(SearchStatus.STORAGE_ERROR.label, historySaved = false)
            return resultReply(finished)
        } finally {
            active.unlock()
        }
    }

    /** Одно общее окно для поиска и обхода, без записи фоновой работы в историю запросов. */
    suspend fun background(operation: suspend () -> SearchPage): SearchPage {
        if (!active.tryLock()) return SearchPage(emptyList(), status = SearchStatus.BUSY)
        try {
            if (blocked()) return SearchPage(emptyList(), status = SearchStatus.STOPPED)
            return untilStopped(operation)
        } catch (_: SearchStopped) {
            return SearchPage(emptyList(), status = SearchStatus.STOPPED)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return SearchPage(emptyList(), status = SearchStatus.UNAVAILABLE)
        } finally {
            active.unlock()
        }
    }

    private suspend fun untilStopped(operation: suspend () -> SearchPage): SearchPage = coroutineScope {
        val request = async { operation() }
        val stop = async { stopped.first { it } }
        try {
            select<SearchPage?> {
                stop.onAwait { null }
                request.onAwait { it }
            } ?: throw SearchStopped()
        } finally {
            request.cancel()
            stop.cancel()
        }
    }

    private fun load() {
        if (initialized) return
        try {
            view.value = SearchView(entries = history.read().take(HISTORY_LIMIT).map {
                if (it.status == SearchStatus.SEARCHING) it.copy(status = SearchStatus.STOPPED, result = null) else it
            })
            initialized = true
        } catch (_: Exception) {
            view.value = SearchView(storageError = true)
        }
    }

    /**
     * Завершение обещания в приложении. Под замком истории сверяем номер,
     * источник и срок. Экран подтверждает помещение в ленту. Если процесс
     * прервали после записи отметки, остаётся только убрать поручение.
     * Показ старого ответа за пределами окна истории не создаёт новую запись.
     * append не должен обращаться к истории поиска под тем же замком.
     */
    suspend fun placeInApp(request: DeferredSearch, append: suspend (String) -> Boolean): Boolean = updates.withLock {
        val reply = request.reply ?: request.reservedReply
        if (request.runAt !in 1..now() || reply != null && reply.isBlank() || !validSearchPhrase(request.query.trim()) ||
            request.channel != SearchChannel.APP || request.telegram != null ||
            !DeferredProgress.appRequest(request.id) || blocked()) return@withLock false
        load()
        if (!initialized) return@withLock false
        val rows = view.value.entries
        val matches = rows.filter { it.requestId == request.id }
        if (matches.isEmpty()) return@withLock reply != null && append(reply)
        val entry = matches.singleOrNull() ?: return@withLock false
        if (entry.channel != SearchChannel.APP || entry.refresh || entry.status == SearchStatus.SEARCHING ||
            entry.query != request.query.trim() || (entry.notBefore != null && entry.notBefore != request.runAt)) {
            return@withLock false
        }
        if (entry.inChatAt != null) return@withLock true
        if (request.reservedReply != null && (entry.status != SearchStatus.FOUND ||
            entry.notBefore != request.runAt || entry.at < request.runAt)) return@withLock false
        // Процесс мог остановиться между записью найденного и сохранением ответа
        // в очереди. Восстанавливаем только из самих источников этого поручения.
        val text = reply ?: if (DeferredProgress.canRecover(entry, request.runAt)) {
            resultReply(entry).chatText
        } else return@withLock false
        if (!append(text)) return@withLock false
        val placed = entry.copy(inChatAt = now())
        // Обычное сохранение поиска передвинуло бы строку вверх и стёрло свежую выдачу.
        store(rows.map { if (it === entry) placed else it })
    }

    private suspend fun save(entry: SearchEntry): Boolean = updates.withLock {
        load()
        if (!initialized) return@withLock false
        val current = if (entry.refresh) entry.copy(result = null) else entry
        val previous = view.value.entries.filterNot { it.id == entry.id }
        // Обычно ответ уже у службы. При разрыве между двумя записями
        // последнюю копию отдаём очереди до перезаписи истории. Обновление
        // индекса тоже может вытеснить строку с самого края окна.
        val reserve = reserveBeforeDrop
        if (reserve != null) {
            for ((index, old) in previous.withIndex()) {
                if (old.result == null || entry.refresh && index < HISTORY_LIMIT - 1) continue
                val due = old.notBefore ?: continue
                if (old.inChatAt != null || !DeferredProgress.canRecover(old, due) ||
                    previous.count { it.requestId == old.requestId } != 1) continue
                val saved = runCatching { reserve(old, resultReply(old).chatText) }.getOrDefault(false)
                if (!saved) return@withLock false
            }
        }
        val kept = previous.take(HISTORY_LIMIT - 1).map {
            if (entry.refresh || it.result == null) it else it.copy(result = null)
        }
        store(listOf(current) + kept)
    }

    private fun store(next: List<SearchEntry>): Boolean {
        val stored = runCatching { history.write(next) }.getOrDefault(false)
        view.value = if (stored) SearchView(entries = next) else SearchView(storageError = true)
        if (!stored) initialized = false
        return stored
    }

    private class SearchStopped : Exception()

    companion object {
        private const val HISTORY_LIMIT = 24
    }
}
