package com.uroboros.memory.judge

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

/**
 * Строка таблицы judge_sieve (L0). Схема 1:1: тот же составной ключ
 * firstId+secondId+sieveFingerprint, те же поля и типы — колонки на диске не
 * меняются, миграция не нужна. Что значит каждое поле и почему таблица
 * отдельна от вердиктов — в [SieveReading].
 *
 * Android-зависимость Room живёт здесь, а не в домене [SieveReading] (L3) и не
 * в мозге [DirectSieve] (L3): перевод делает [JudgeSieveDao] (L0), мозг строку
 * не конструирует.
 */
@Entity(
    tableName = "judge_sieve",
    primaryKeys = ["firstId", "secondId", "sieveFingerprint"],
)
data class JudgeSieveRow(
    val firstId: Long,
    val secondId: Long,
    val sieveFingerprint: String,
    val pForward: Double,
    val pBackward: Double,
    val kept: Boolean,
    val readAt: Long,
    val spentMs: Long,
)

@Dao
interface JudgeSieveDao {

    /** Принимает домен, переводит его в строку здесь, в L0, не в мозге. */
    suspend fun put(reading: SieveReading) = putRow(
        JudgeSieveRow(
            firstId = reading.firstId,
            secondId = reading.secondId,
            sieveFingerprint = reading.sieveFingerprint,
            pForward = reading.pForward,
            pBackward = reading.pBackward,
            kept = reading.kept,
            readAt = reading.readAt,
            spentMs = reading.spentMs,
        )
    )

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putRow(row: JudgeSieveRow)

    @Query("SELECT * FROM judge_sieve WHERE firstId = :firstId AND secondId = :secondId AND sieveFingerprint = :fingerprint")
    suspend fun get(firstId: Long, secondId: Long, fingerprint: String): SieveReading?

    /** Сколько пар прочитано ситом с этим отпечатком и сколько из них отброшено. */
    @Query("SELECT COUNT(*) FROM judge_sieve WHERE sieveFingerprint = :fingerprint")
    suspend fun countFor(fingerprint: String): Int

    @Query("SELECT COUNT(*) FROM judge_sieve WHERE sieveFingerprint = :fingerprint AND kept = 0")
    suspend fun countDropped(fingerprint: String): Int

    /** Верхняя граница. По старым строкам границы отдельных прогонов неизвестны. */
    @Query("SELECT COUNT(*) FROM judge_sieve WHERE sieveFingerprint = :fingerprint AND kept = 1 " +
        "AND pForward BETWEEN :threshold AND 1.0 AND pBackward BETWEEN 0.0 AND 1.0")
    suspend fun passedForward(fingerprint: String, threshold: Double): Int

    /** Строки другой модели или другого направления — см. «ОТПЕЧАТОК» у [SieveReading]. */
    @Query("DELETE FROM judge_sieve WHERE sieveFingerprint != :fingerprint")
    suspend fun forgetOtherSieves(fingerprint: String): Int

    /** Переписать строки сита [from] на отпечаток [to] — как JudgeVerdictDao.carry. */
    @Query("UPDATE OR IGNORE judge_sieve SET sieveFingerprint = :to WHERE sieveFingerprint = :from")
    suspend fun carry(from: String, to: String): Int

    /** Строки пар, чьих записей в памяти больше нет, — как у вердиктов. */
    @Query(
        "DELETE FROM judge_sieve " +
            "WHERE firstId NOT IN (SELECT id FROM stickers) OR secondId NOT IN (SELECT id FROM stickers)"
    )
    suspend fun forgetSievesOfDeletedStickers(): Int
}
