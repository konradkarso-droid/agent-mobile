package com.uroboros.memory

import android.content.Context
import com.uroboros.audio.Tracks

/**
 * Коллекция отпечатков треков — та, что опознаёт «та же запись?»
 * (audio.Tracks.Collection), на хранении: строки в Room (таблица
 * track_library, п. 6 плана docs/audio.md), в память — целиком при
 * сборке. Слой памяти: пишет/читает, потребитель (гейт, экран) решает,
 * КОГДА помнить — сохранение всегда волей владельца, не автоматически
 * (BIBLE: целостность памяти).
 *
 * ЗАЧЕМ ЦЕЛИКОМ. Совпадение отпечатка ищется перекрытием биграмм по
 * всем строкам сразу (Fingerprint.overlap), выборки по индексу тут нет;
 * держать коллекцию в памяти дешевле, чем гонять SQL на каждый вход.
 * Коллекция мала по построению: в неё попадает только то, что владелец
 * назвал заслуживающим памяти.
 *
 * ГДЕ СВЕРЕНО: логика совпадения — TracksTest (чистая Collection, пороги
 * живым замером, docs/checklist/ZAMER_SLUHA_2026-12-13.md); сама таблица
 * — CI собирает и мигрирует, живой прогон — на устройстве (Room в
 * JVM-тестах не живёт, см. UnitTestEnvironmentTest).
 */
object TrackLibrary {

    /** Коллекция из всех сохранённых строк — читать при запуске потребителя. */
    suspend fun collection(context: Context): Tracks.Collection {
        val rows = MemoryDatabase.getInstance(context).trackLibraryDao().all()
        val collection = Tracks.Collection()
        for (row in rows) {
            collection.remember(row.id, Tracks.Track(name = row.name, source = Tracks.Source.LIBRARY), row.fingerprint)
        }
        return collection
    }

    /** Сохранить трек с отпечатком — воля владельца; пустой отпечаток не пишется. */
    suspend fun remember(context: Context, id: Long, track: Tracks.Track, fingerprint: String) {
        if (fingerprint.isBlank()) return
        MemoryDatabase.getInstance(context).trackLibraryDao()
            .remember(TrackLibraryRow(id, track.name, fingerprint))
    }
}
