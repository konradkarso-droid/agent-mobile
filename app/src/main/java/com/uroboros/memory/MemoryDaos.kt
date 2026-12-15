package com.uroboros.memory

import com.uroboros.memory.dream.ConclusionDao
import com.uroboros.memory.dream.DreamDao
import com.uroboros.memory.dream.FactMarkDao
import com.uroboros.memory.dream.FactPairDao

/**
 * Что мозг берёт из базы: только доступ к Dao, без самой базы Room. Нужно затем,
 * чтобы файлы мозга не называли [MemoryDatabase]: она строится из Context и вне
 * телефона не собирается. Реализует этот интерфейс сама база, поэтому
 * вызывающие передают то же `db`, что и раньше.
 *
 * Здесь только то, что уже кому-то нужно; остальные Dao добавляются вместе с
 * потребителем.
 */
interface MemoryDaos {
    fun stickerDao(): StickerDao
    fun dreamDao(): DreamDao
    fun conclusionDao(): ConclusionDao
    fun factMarkDao(): FactMarkDao
    fun factPairDao(): FactPairDao
}
