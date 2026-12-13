package com.uroboros.memory

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

/**
 * Двери коллекции отпечатков: сохранить (REPLACE — перезапомнить) и
 * перечитать всё. Писать может только воля владельца (через
 * [TrackLibrary]), читать — сборка коллекции при запуске потребителя.
 */
@Dao
interface TrackLibraryDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun remember(row: TrackLibraryRow)

    @Query("SELECT * FROM track_library")
    suspend fun all(): List<TrackLibraryRow>
}
