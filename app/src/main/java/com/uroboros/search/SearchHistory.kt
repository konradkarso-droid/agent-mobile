package com.uroboros.search

import org.json.JSONArray
import org.json.JSONObject

internal interface SearchHistory {
    fun read(): List<SearchEntry>
    fun write(entries: List<SearchEntry>): Boolean
}

/** Запись запроса и его выдача сохраняются вместе в прежней истории веб-поиска. */
internal class JsonSearchHistory(
    private val readJson: () -> String,
    private val writeJson: (String) -> Boolean,
) : SearchHistory {
    override fun read(): List<SearchEntry> {
        val rows = JSONArray(readJson())
        return (0 until rows.length()).map { index ->
            val row = rows.getJSONObject(index)
            SearchEntry(
                id = row.getString("id"),
                requestId = row.getString("request"),
                query = row.getString("query"),
                channel = SearchChannel.valueOf(row.getString("channel")),
                at = row.getLong("at"),
                status = SearchStatus.valueOf(row.getString("status")),
                count = row.getInt("count"),
                refresh = row.optBoolean("refresh"),
                notBefore = (row.opt("notBefore") as? Number)?.toLong(),
                inChatAt = (row.opt("inChatAt") as? Long)?.takeIf { it > 0 }
                    ?: (row.opt("inChatAt") as? Int)?.toLong()?.takeIf { it > 0 },
                result = row.optJSONObject("result")?.let(::readResult),
            )
        }
    }

    override fun write(entries: List<SearchEntry>): Boolean {
        val rows = JSONArray()
        for (entry in entries) {
            val row = JSONObject()
                .put("id", entry.id)
                .put("request", entry.requestId)
                .put("query", entry.query)
                .put("channel", entry.channel.name)
                .put("at", entry.at)
                .put("status", entry.status.name)
                .put("count", entry.count)
                .put("refresh", entry.refresh)
            entry.notBefore?.let { row.put("notBefore", it) }
            entry.inChatAt?.let { row.put("inChatAt", it) }
            entry.result?.let { row.put("result", writeResult(it)) }
            rows.put(row)
        }
        return writeJson(rows.toString())
    }

    private fun readResult(result: JSONObject): SearchResult? {
        val hits = result.optJSONArray("hits")
        val sources = (0 until minOf(hits?.length() ?: 0, SEARCH_LIMIT)).mapNotNull { index ->
            val hit = hits?.optJSONObject(index) ?: return@mapNotNull null
            val url = hit.opt("url") as? String ?: return@mapNotNull null
            val title = hit.opt("title") as? String ?: return@mapNotNull null
            val description = hit.opt("description") as? String ?: return@mapNotNull null
            SearchHit(title, url, description)
        }
        return SearchResult.from(sources, result.opt("detail") as? String, result.opt("answer") as? String)
    }

    private fun writeResult(result: SearchResult): JSONObject {
        val hits = JSONArray()
        for (hit in result.hits) {
            hits.put(JSONObject().put("title", hit.title).put("url", hit.url).put("description", hit.description))
        }
        return JSONObject().put("hits", hits).put("detail", result.detail).put("answer", result.answer)
    }
}

/** Старые строки без резерва сохраняют прежнее поведение. */
internal object DeferredQueueJson {
    fun decode(json: String, strict: Boolean = true): List<DeferredSearch> {
        val array = JSONArray(json)
        return (0 until array.length()).mapNotNull { index ->
            runCatching {
                val row = array.getJSONObject(index)
                val bot = (row.opt("botId") as? Number)?.toLong()
                val chat = (row.opt("chatId") as? Number)?.toLong()
                val message = (row.opt("replyMessageId") as? Number)?.toLong()
                val consent = row.optString("consentId")
                val telegram = if (bot != null && chat != null && message != null && consent.isNotEmpty()) {
                    DeferredSearchTelegram(bot, chat, message, consent)
                } else null
                val channel = SearchChannel.valueOf(row.getString("channel"))
                val reply = row.opt("reply") as? String
                DeferredSearch(
                    row.getString("id"), row.getString("query"), row.getLong("runAt"),
                    channel, telegram, reply,
                    (row.opt("reservedReply") as? String)?.takeIf {
                        channel == SearchChannel.APP && telegram == null && reply == null && it.isNotBlank()
                    },
                )
            }.getOrElse { if (strict) throw it else null }
        }
    }

    fun encode(rows: List<DeferredSearch>): String {
        val array = JSONArray()
        rows.forEach { row ->
            array.put(JSONObject()
                .put("id", row.id).put("query", row.query).put("runAt", row.runAt)
                .put("channel", row.channel.name).put("reply", row.reply)
                .put("reservedReply", row.reservedReply)
                .put("botId", row.telegram?.botId).put("chatId", row.telegram?.chatId)
                .put("replyMessageId", row.telegram?.messageId).put("consentId", row.telegram?.consentId))
        }
        return array.toString()
    }
}
