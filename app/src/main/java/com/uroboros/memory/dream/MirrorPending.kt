package com.uroboros.memory.dream

import java.security.MessageDigest

/** Одна квитанция. В ней время ночи и отпечаток, без текста и основ.
 * После перезапуска сверяем и исходное окно, и живое состояние записи в БД.
 * Повреждённая или недоступная квитанция не запрещает обычный прогон. */
class MirrorPending internal constructor(
    private val restore: () -> String? = { null },
    private val persist: (String?) -> Unit = {},
) {
    internal data class Key(val at: Long, val archive: Int?, val from: Int, val to: Int, val digest: List<Byte>)
    private data class Pending(val stamp: String, val night: Long)
    @Volatile private var last: Pending? = try {
        restore()?.let { raw ->
            val at = raw.substringBefore(':').toLongOrNull() ?: return@let null
            val stamp = raw.substringAfter(':', "")
            if (at > 0 && stamp.length == 64) Pending(stamp, at) else null
        }
    } catch (_: Exception) { null }

    private fun stamp(key: Key, night: Long): String {
        val scope = "1/$night/${key.at}/${key.archive}/${key.from}/${key.to}/"
        val sha = MessageDigest.getInstance("SHA-256")
        sha.update(scope.encodeToByteArray())
        return sha.digest(key.digest.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    internal fun key(request: Mirror.Request.Ready, at: Long?): Key? {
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
    internal fun recorded(key: Key?, night: Long, checkable: Boolean) {
        val next = if (key != null && checkable && night >= key.at) Pending(stamp(key, night), night) else null
        last = next
        try {
            persist(next?.let { "${it.night}:${it.stamp}" })
        } catch (_: Exception) {
            // Основная запись уже сохранена. Остаётся защита в текущем процессе.
        }
    }

    internal suspend fun waiting(key: Key?, night: Long, automatic: Boolean, untouched: suspend (Long) -> Boolean): Boolean {
        val prior = last ?: return false
        if (!automatic || key == null || night <= prior.night || prior.night < key.at ||
            prior.stamp != stamp(key, prior.night)) return false
        return untouched(prior.night) && last === prior
    }
}
