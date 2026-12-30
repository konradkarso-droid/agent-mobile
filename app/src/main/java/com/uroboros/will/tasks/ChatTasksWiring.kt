package com.uroboros.will.tasks

import com.uroboros.documents.ChatDocumentStore
import com.uroboros.documents.DocumentText
import com.uroboros.gate.TgWords
import com.uroboros.gate.GateTelegram
import com.uroboros.safety.SafetyZone
import kotlinx.coroutines.flow.first
import android.content.Context
import com.uroboros.gate.ChatRecall
import com.uroboros.gate.link.ChatLink
import com.uroboros.gate.link.GateLink
import com.uroboros.memory.MemoryDatabase
import com.uroboros.memory.Prism
import com.uroboros.memory.nav.LemmaHolder
import com.uroboros.safety.DeviceSafetyWatchdog
import com.uroboros.search.*
import com.uroboros.will.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/*
 * Сборка ChatTasks для процесса из Context (L4). Сам класс (L3) Context не знает:
 * его хранилище, проверки и отправку ему передают готовыми. Здесь они собираются
 * из предпочтений, базы, телеграм-канала и сторожа.
 *
 * Расширение на companion, чтобы вызов `ChatTasks.forProcess(...)` не менялся;
 * вызывающему нужен `import com.uroboros.will.tasks.forProcess`.
 */
internal fun ChatTasks.Companion.forProcess(app: Context, scope: CoroutineScope, watchdog: DeviceSafetyWatchdog,
               search: SearchPlatform, ready: () -> Boolean, infer: suspend (String, String) -> String?,
               inferProse: suspend (String, String) -> String?,
               modelId: () -> String?,
               judge: suspend (String) -> String?): ChatTasks {
    val prefs = app.getSharedPreferences("chat_task_plans", Context.MODE_PRIVATE)
    val storage = object : ChatTasks.Storage {
        override fun keys() = prefs.all.keys
        override fun read(key: String) = prefs.getString(key, null)
        override fun write(key: String, value: String) {
            check(prefs.edit().putString(key, value).commit()) { "Не удалось сохранить задачу" }
        }
    }
    fun admitted(target: DeferredSearchTelegram) =
        GateLink.activeBotId() == target.botId && ChatLink.deferredSearchAllowed(app, target)
    return ChatTasks(scope, watchdog, storage, { target ->
        watchdog.zoneObservation().powerLastAtMs != null && watchdog.longRunBlockReason() == null &&
            search.deferredSearchAllowed() && (target == null || admitted(target))
    }, ready, { request, recipient ->
        val dao = MemoryDatabase.getInstance(app).stickerDao()
        val pool = if (recipient != null && recipient.chatId != recipient.ownerId) {
            val chat = TgWords.chatRefOf(GateTelegram.chatKey(recipient.chatId), recipient.threadId)
            dao.saidIn(chat, ChatRecall.POOL)
        } else dao.getRanked(Prism.ALL_LAYERS, ChatRecall.POOL)
        ChatRecall.forTask(request, pool, LemmaHolder.loaded)
            .joinToString("\n") { it.content }.take(2400).ifBlank { null }
    }, search::taskEvidence, { recipient, text, safe ->
        val sent = ChatLink.sendTaskReply(app, recipient, text, allowed = safe)
        sent.failure == null && sent.messageId != null
    }, judge, infer, hasAttachment = { key -> ChatDocumentStore.has(app, key) },
        attachment = { key -> ChatDocumentStore.latest(app, key) }, sendFile = { target, name, bytes, safe ->
            val sent = ChatLink.sendTaskFile(app, target, name, bytes, safe)
            sent.failure == null && sent.messageId != null
        }, inferProse = inferProse, modelId = modelId,
        waitReason = search::powerReason,
        // Короткое объяснение в уже разрешённом чате не запускает модель.
        // В критической зоне, при стопе, переезде и отзыве доступ закрыт и для него.
        mayNotify = { target -> search.deferredSearchAllowed() && admitted(target) },
        deliverResult = { recipient, text, safe ->
            val sent = ChatLink.sendTaskReply(app, recipient, text, finished = true, allowed = safe)
            sent.failure == null && sent.messageId != null
        })
}
