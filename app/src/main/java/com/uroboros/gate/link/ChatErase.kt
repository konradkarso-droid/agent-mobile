package com.uroboros.gate.link

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import com.uroboros.gate.ChatAddress
import com.uroboros.gate.ChatOwnSpeech
import com.uroboros.gate.TgWords
import com.uroboros.llm.ChatDatabase
import com.uroboros.memory.MemoryDatabase
import com.uroboros.memory.MemoryLinks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Вызывается после проверки адресата и решения ворот. Порядок блокировок один.
 * Две базы имеют отдельные журналы. Повтор после обрыва между фиксациями
 * безопасен, успех сообщаем только по возвращении из обеих транзакций.
 */
internal object ChatErase {
    suspend fun apply(app: Context, w: TgWords.Words, withdrawal: ChatAddress.Withdrawal?,
                      allowed: () -> Boolean) = withContext(Dispatchers.IO) {
        val memory = MemoryDatabase.getInstance(app)
        val chat = ChatDatabase.getInstance(app)
        val author = w.message.sender.id
        memory.runInTransaction(Runnable {
            check(allowed())
            val db = memory.openHelper.writableDatabase
            fun scrub() = chat.runInTransaction(Runnable {
                val feed = chat.openHelper.writableDatabase
                if (withdrawal == null) {
                    feed.execSQL("DELETE FROM chat_lines WHERE sender=? OR (isAgent=1 AND replyTo=?)",
                        arrayOf(author, author))
                    feed.execSQL("UPDATE chat_lines SET replyTo=NULL WHERE replyTo=?", arrayOf(author))
                } else {
                    val turn = withdrawal.turn
                    feed.execSQL("UPDATE chat_lines SET ring='GENERAL', reason='Автор уточнил адресата' " +
                        "WHERE id=? AND sender=? AND chat=? AND messageId=? AND isAgent=0",
                        arrayOf(turn.id, author, turn.chat, turn.messageId))
                    withdrawal.response?.let {
                        feed.execSQL("DELETE FROM chat_lines WHERE id=? AND isAgent=1 AND replyTo=?",
                            arrayOf(it.id, author))
                    }
                }
                clearCopies(db, feed)
                check(allowed())
            })
            if (withdrawal == null) MemoryLinks.forget(db, author, ::scrub)
            else MemoryLinks.withdraw(db, author, w.chatRef, withdrawal.source.messageId, ::scrub)
        })
    }

    /** В прежних ответах recall хранит строки без номеров. Сравниваем только
     * полные элементы списка. Чужой ответ с совпавшей цитатой сохраняется. */
    private fun clearCopies(memory: SupportSQLiteDatabase, feed: SupportSQLiteDatabase) {
        val removed = HashSet<String>()
        memory.query("SELECT content FROM stickers WHERE id IN (SELECT id FROM affected_records)").use { rows ->
            while (rows.moveToNext()) ChatOwnSpeech.pack(listOf(rows.getString(0)))?.let(removed::add)
        }
        if (removed.isEmpty()) return
        val changes = mutableListOf<Pair<Long, String?>>()
        feed.query("SELECT id, recall FROM chat_lines WHERE recall IS NOT NULL").use { rows ->
            while (rows.moveToNext()) {
                val before = ChatOwnSpeech.unpack(rows.getString(1))
                val after = before.filterNot { it in removed }
                if (before.size != after.size) changes.add(rows.getLong(0) to ChatOwnSpeech.pack(after))
            }
        }
        for ((id, value) in changes)
            feed.execSQL("UPDATE chat_lines SET recall=? WHERE id=?", arrayOf(value, id))
    }
}
