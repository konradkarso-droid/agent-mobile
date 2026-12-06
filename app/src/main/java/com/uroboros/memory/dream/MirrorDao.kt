package com.uroboros.memory.dream

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

/**
 * Таблица зеркала ([MirrorVariant]). Пишут её только шаг ночи ([MirrorStep])
 * и сверка в ходе ([MirrorChecker]); показ ([MirrorView]) и прибор только
 * читают.
 */
@Dao
interface MirrorDao {

    /**
     * Вариант зеркала одной ночи. Принимает доменный [MirrorVariant], вставляет
     * [MirrorVariantRow], возвращает доменный объект с новым id: маппинг здесь,
     * в L0, а не в мозге (CHECKLIST п.2/п.7). Потребитель в L3 зовёт [insert]
     * и не знает [MirrorVariantRow] — поэтому волна потребителей этой правки = 0.
     *
     * Возврат id обязателен: у MirrorVariant он автогенерируется, и без возврата
     * доменный объект терял бы идентификатор сразу после сохранения (см. границу
     * в комментарии MirrorVariantRow).
     */
    suspend fun insert(variant: MirrorVariant): Long {
        val rowId = insertRow(MirrorVariantRow(
            id = variant.id,
            nightAt = variant.nightAt,
            kind = variant.kind,
            text = variant.text,
            fromTurn = variant.fromTurn,
            toTurn = variant.toTurn,
            excludedStems = variant.excludedStems,
            repliesSeen = variant.repliesSeen,
            fulfilledAt = variant.fulfilledAt,
            fulfilledWords = variant.fulfilledWords,
            fulfilledReply = variant.fulfilledReply,
        ))
        return rowId
    }

    @Insert
    suspend fun insertRow(row: MirrorVariantRow): Long

    /** Варианты одной ночи — одной вставкой. */
    suspend fun insertAll(variants: List<MirrorVariant>) = insertRows(variants.map {
        MirrorVariantRow(
            id = it.id,
            nightAt = it.nightAt,
            kind = it.kind,
            text = it.text,
            fromTurn = it.fromTurn,
            toTurn = it.toTurn,
            excludedStems = it.excludedStems,
            repliesSeen = it.repliesSeen,
            fulfilledAt = it.fulfilledAt,
            fulfilledWords = it.fulfilledWords,
            fulfilledReply = it.fulfilledReply,
        )
    })

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertRows(rows: List<MirrorVariantRow>)

    /** Варианты, с которыми сверяется реплика в момент [at]: не сбывшиеся, с
     * незакрытым окном ([window] — [Mirror.CHECK_WINDOW]) и из ночи не позже
     * реплики.
     */
    @Query("SELECT * FROM mirror WHERE fulfilledAt IS NULL AND repliesSeen < :window AND nightAt <= :at")
    suspend fun unsettled(window: Int, at: Long): List<MirrorVariant>

    /** Реплика сверена с вариантом, вариант не сбылся. */
    @Query("UPDATE mirror SET repliesSeen = :repliesSeen WHERE id = :id")
    suspend fun markSeen(id: Long, repliesSeen: Int)

    /** Реплика сверена с вариантом, вариант сбылся. */
    @Query("UPDATE mirror SET repliesSeen = :repliesSeen, fulfilledAt = :at, fulfilledWords = :words, fulfilledReply = :reply WHERE id = :id")
    suspend fun markFulfilled(id: Long, repliesSeen: Int, at: Long, words: String, reply: String)

    /** Последние [nights] ночей с вариантами, от новых к старым. */
    @Query("SELECT DISTINCT nightAt FROM mirror ORDER BY nightAt DESC LIMIT :nights")
    suspend fun lastNights(nights: Int): List<Long>

    @Query("SELECT * FROM mirror WHERE nightAt = :nightAt ORDER BY id")
    suspend fun ofNight(nightAt: Long): List<MirrorVariant>

    /** Сколько вариантов сверено хотя бы с одной репликой. */
    @Query("SELECT COUNT(*) FROM mirror WHERE repliesSeen > 0")
    suspend fun countChecked(): Int

    /** Сколько вариантов сбылось. */
    @Query("SELECT COUNT(*) FROM mirror WHERE fulfilledAt IS NOT NULL")
    suspend fun countFulfilled(): Int
}
