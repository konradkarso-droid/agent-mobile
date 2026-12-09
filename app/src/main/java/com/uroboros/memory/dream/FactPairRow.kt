package com.uroboros.memory.dream

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

/**
 * Строка таблицы fact_pairs (L0). Схема 1:1 с прежним состоянием: тот же
 * составной ключ oldRecordId+oldSentence+newRecordId+newSentence (миграция
 * 32_33), те же поля — колонки на диске не меняются и миграция не нужна.
 *
 * Android-зависимость Room живёт здесь, а не в домене [FactPair] (L3) и не в
 * мозге [FactAgingStep] (L3): маппинг делает [FactPairDao] (L0), мозг строку
 * не конструирует.
 */
@Entity(tableName = "fact_pairs", primaryKeys = ["oldRecordId", "oldSentence", "newRecordId", "newSentence"])
data class FactPairRow(
    val oldRecordId: Long,
    val oldSentence: String,
    val newRecordId: Long,
    val newSentence: String,
    /** Имя nav.FactAging.Verdict. */
    val verdict: String,
    val askedAt: Long,
)

@Dao
interface FactPairDao {

    /** Принимает домен, маппит его в строку здесь, в L0, не в мозге. */
    suspend fun put(pair: FactPair) = insertRow(
        FactPairRow(
            pair.oldRecordId, pair.oldSentence, pair.newRecordId, pair.newSentence,
            pair.verdict, pair.askedAt,
        )
    )

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRow(row: FactPairRow)

    /** Room маппит SELECT * в доменный POJO без @Entity (приём #216). */
    @Query("SELECT * FROM fact_pairs")
    suspend fun all(): List<FactPair>
}
