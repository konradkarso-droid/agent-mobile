package com.uroboros.memory

import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Работа внутри одной пишущей транзакции. Временная таблица хранит только номера.
 * Все слои, включая архив и очередь проверки, имеют общие ключи stickers.id.
 * Старую связь без ключа по имени, тексту или близости дат не достраиваем.
 */
internal object MemoryLinks {
    private const val IDS = "(SELECT id FROM affected_records)"

    private fun start(db: SupportSQLiteDatabase) {
        check(db.inTransaction())
        db.execSQL("CREATE TEMP TABLE affected_records(id INTEGER PRIMARY KEY)")
    }

    /** Историческая неопределённость не считается просьбой стереть данные. */
    fun isolateDoubtful(db: SupportSQLiteDatabase) {
        start(db)
        db.execSQL("INSERT INTO affected_records SELECT id FROM stickers WHERE addressRing='DOUBTFUL' AND place='GROUP'")
        finish(db, erase = false)
    }

    fun withdraw(db: SupportSQLiteDatabase, speaker: String, chat: String, message: Long, scrub: () -> Unit) {
        require(speaker.isNotBlank() && chat.isNotBlank() && message > 0)
        start(db)
        db.execSQL("INSERT INTO affected_records SELECT id FROM stickers WHERE speaker=? AND chat=? AND messageId=? AND place='GROUP'",
            arrayOf(speaker, chat, message))
        finish(db, erase = false, scrub)
    }

    fun forget(db: SupportSQLiteDatabase, speaker: String, scrub: () -> Unit) {
        require(speaker.isNotBlank())
        start(db)
        // Авторство проверено каналом. Обычный ответ этому человеку не даёт ему
        // права стирать слова другого. Вместо этого разрываем связь адресата.
        db.execSQL("INSERT INTO affected_records SELECT id FROM stickers WHERE speaker=?", arrayOf(speaker))
        db.execSQL("UPDATE stickers SET replyTo=NULL WHERE replyTo=?", arrayOf(speaker))
        finish(db, erase = true, scrub)
    }

    private fun finish(db: SupportSQLiteDatabase, erase: Boolean, scrub: () -> Unit = {}) {
        try {
            if (!db.query("SELECT 1 FROM affected_records LIMIT 1").use { it.moveToFirst() }) return scrub()
            // UNION обрывает и ошибочную петлю. Удаление номера 7 не касается 17.
            db.execSQL("""
                INSERT OR IGNORE INTO affected_records
                WITH RECURSIVE linked(id) AS (
                    SELECT id FROM affected_records UNION
                    SELECT s.id FROM stickers s JOIN linked l ON s.basedOnId=l.id
                ) SELECT id FROM linked
            """.trimIndent())
            scrub()
            val pair = "firstId IN $IDS OR secondId IN $IDS"
            db.execSQL("DELETE FROM judge_verdicts WHERE $pair")
            db.execSQL("DELETE FROM judge_timeouts WHERE $pair")
            db.execSQL("DELETE FROM judge_sieve WHERE $pair")
            db.execSQL("DELETE FROM fact_marks WHERE recordId IN $IDS")
            db.execSQL("DELETE FROM fact_pairs WHERE oldRecordId IN $IDS OR newRecordId IN $IDS")
            fun containsId(column: String) = "EXISTS (SELECT 1 FROM affected_records a WHERE " +
                "instr(',' || replace($column, ' ', '') || ',', ',' || a.id || ',') > 0)"
            val affected = containsId("recordIds")
            db.execSQL("UPDATE nights SET dreamTopics=NULL WHERE nightAt IN (SELECT nightAt FROM dreams WHERE $affected)")
            db.execSQL("UPDATE nights SET unpromptedLeaderId=NULL WHERE unpromptedLeaderId IN $IDS")
            db.execSQL("DELETE FROM conclusions WHERE " + containsId("dreamRecordIds"))
            db.execSQL("DELETE FROM dreams WHERE $affected")
            if (erase) db.execSQL("DELETE FROM stickers WHERE id IN $IDS")
            else db.execSQL("UPDATE stickers SET reviewPending=1,rejectedAt=?,rejectedVia='ADDRESS' " +
                "WHERE id IN $IDS AND rejectedAt IS NULL", arrayOf(System.currentTimeMillis()))
        } finally {
            db.execSQL("DROP TABLE affected_records")
        }
    }
}
