package com.uroboros.memory.dream

/**
 * Что мозгу нужно от платформы, кроме данных памяти. Мозг (L3) знает только
 * эти интерфейсы; реализации на Android лежат в L4 (DreamWiring.kt).
 */

/**
 * Кто владелец и как зовут агента в чате. Платформа хранит это в предпочтениях
 * чата; мозгу нужны только ключ владельца и имена.
 */
interface ChatIdentity {
    /** Ключ владельца; null — владелец не назван. */
    fun ownerKeyId(): String?

    /** Имена, под которыми агента зовут в чате. */
    fun names(): List<String>
}

/**
 * Где [DreamPickup] держит последний ход между запусками: одна запись или
 * ничего. Сам формат записи знает [DreamPickup]; диск его не разбирает.
 */
interface PickupDisk {
    fun read(): String?
    fun write(value: String)
    fun clear()
}
