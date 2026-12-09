package com.uroboros.memory.judge

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction

/**
 * Строка таблицы judge_timeouts (L0). Схема 1:1: тот же составной ключ
 * firstId+secondId, те же колонки и типы. Этап лежит текстом — именем
 * [JudgeStage], как и раньше, — поэтому миграция не нужна. Что значит каждое
 * поле — в [JudgeTimeout].
 *
 * Android-зависимость Room живёт здесь, а не в домене [JudgeTimeout] (L3) и не
 * в мозге [JudgeRun] (L3): перевод делает [JudgeTimeoutDao] (L0), мозг строку
 * не конструирует.
 */
@Entity(tableName = "judge_timeouts", primaryKeys = ["firstId", "secondId"])
data class JudgeTimeoutRow(
    val firstId: Long,
    val secondId: Long,
    val stage: String,
    val lastAt: Long,
    val repeated: Boolean = false,
    val humanDispute: Boolean? = null,
)

@Dao
interface JudgeTimeoutDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertRow(row: JudgeTimeoutRow): Long

    @Query("UPDATE judge_timeouts SET repeated = 1, stage = :stage, lastAt = :at WHERE firstId = :first AND secondId = :second AND repeated = 0")
    suspend fun repeat(first: Long, second: Long, stage: JudgeStage, at: Long): Int

    /** Истина при второй отсечке и передаче пары человеку. */
    @Transaction
    suspend fun record(timeout: JudgeTimeout): Boolean {
        val inserted = insertRow(
            JudgeTimeoutRow(
                firstId = timeout.firstId,
                secondId = timeout.secondId,
                stage = timeout.stage.name,
                lastAt = timeout.lastAt,
                repeated = timeout.repeated,
                humanDispute = timeout.humanDispute,
            )
        )
        if (inserted != -1L) return false
        return repeat(timeout.firstId, timeout.secondId, timeout.stage, timeout.lastAt) == 1
    }

    @Query("SELECT * FROM judge_timeouts")
    suspend fun all(): List<JudgeTimeout>

    @Query("SELECT firstId, secondId FROM judge_timeouts WHERE repeated = 1 ORDER BY firstId, secondId")
    suspend fun held(): List<JudgePairIds>

    @Query("SELECT * FROM judge_timeouts WHERE repeated = 1 AND humanDispute IS NULL ORDER BY lastAt DESC, firstId, secondId")
    suspend fun pendingReview(): List<JudgeTimeout>

    @Query("DELETE FROM judge_timeouts WHERE firstId = :first AND secondId = :second AND repeated = 0")
    suspend fun clearFirstTimeout(first: Long, second: Long)

    @Query("DELETE FROM judge_timeouts WHERE firstId = :first AND secondId = :second AND repeated = 1 AND humanDispute IS NULL")
    suspend fun returnToQueue(first: Long, second: Long): Int

    @Query("UPDATE judge_timeouts SET humanDispute = :dispute WHERE firstId = :first AND secondId = :second AND repeated = 1 AND humanDispute IS NULL")
    suspend fun review(first: Long, second: Long, dispute: Boolean): Int

    @Query("DELETE FROM judge_timeouts WHERE firstId NOT IN (SELECT id FROM stickers) OR secondId NOT IN (SELECT id FROM stickers)")
    suspend fun forgetDeletedRecords()
}
