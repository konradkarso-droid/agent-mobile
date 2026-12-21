package com.uroboros.memory.dream

import java.security.MessageDigest

/** Один отпечаток на время жизни процесса. Не восстанавливаем запрос
 * по набору основ из БД — перестановка слов меняет смысл. Молчать можно
 * только пока прошлый проверяемый прогноз ждёт первой реплики. */
internal class MirrorPending {
    data class Key(val at: Long, val archive: Int?, val from: Int, val to: Int, val digest: List<Byte>)
    private data class Pending(val key: Key, val night: Long)
    @Volatile private var last: Pending? = null

    fun key(request: Mirror.Request.Ready, at: Long?): Key? {
        if (at == null || at <= 0) return null
        val bytes = request.text.encodeToByteArray()
        val sha = MessageDigest.getInstance("SHA-256")
        sha.update(bytes.size.toString().encodeToByteArray())
        sha.update(0.toByte())
        sha.update(bytes)
        sha.update(Mirror.joinStems(request.excludedStems).encodeToByteArray())
        return Key(at, request.archiveIndex, request.fromTurn, request.toTurn, sha.digest().toList())
    }

    /** Вызывается после успешной вставки всей группы. */
    fun recorded(key: Key?, night: Long, checkable: Boolean) {
        last = if (key != null && checkable && night >= key.at) Pending(key, night) else null
    }

    suspend fun waiting(key: Key?, night: Long, automatic: Boolean, untouched: suspend (Long) -> Boolean): Boolean {
        val prior = last ?: return false
        if (!automatic || prior.key != key || night <= prior.night) return false
        return untouched(prior.night) && last === prior
    }
}
