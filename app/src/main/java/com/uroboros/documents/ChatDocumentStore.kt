package com.uroboros.documents

import android.content.Context
import org.json.JSONObject

/** Рабочие копии Telegram на телефоне. Разбор документа и выполнение задачи обходятся без Context. */
internal object ChatDocumentStore {
    private fun prefs(app: Context) = app.getSharedPreferences("chat_documents", Context.MODE_PRIVATE)

    // В диалоге хранится последняя рабочая копия. Задача забирает снимок при постановке.
    @Synchronized fun attach(app: Context, key: String, name: String, bytes: ByteArray, sender: String, message: Long) {
        val doc = ChatDocuments.read(name, bytes).snapshot().put("sender", sender).put("message", message)
        val store = prefs(app)
        val edit = store.edit()
        if (message > 0) {
            val ids = (listOf(message) + store.getString("$key:ids", "").orEmpty().split(",").mapNotNull(String::toLongOrNull)).distinct()
            ids.drop(4).forEach { edit.remove("$key:msg:$it") }
            edit.putString("$key:ids", ids.take(4).joinToString(",")).putString("$key:msg:$message", doc.toString())
        }
        check(edit.putString(key, doc.toString()).commit()) { "Не удалось сохранить документ" }
    }

    fun has(app: Context, key: String) = prefs(app).contains(key)
    fun latest(app: Context, key: String) = prefs(app).getString(key, null)?.let(::JSONObject)
}
