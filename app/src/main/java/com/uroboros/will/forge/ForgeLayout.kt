package com.uroboros.will.forge

/**
 * Раскладка работы кузницы: только имена и правила, без файловой системы (L1).
 * Заказ живёт в репозитории (docs/orders/<id>.md) и является источником правды;
 * на устройстве лежит его кэш и append-only архив попыток в filesDir/forge/<id>/.
 * Termux ~/uroboros_tote — scratch компилятора, не архив работы: чужой процесс.
 * Реальный код становится настоящим только через ветку/PR/CI; экспорт с
 * устройства — evidence для сессии с коммитом, не замена приёмки.
 * Границы: id заказа проверяется здесь, чтобы путь не уводил наружу каталога;
 * архив попыток не чистится автоматически (цена названа в docs/orders/README.md).
 */
object ForgeLayout {
    const val ROOT = "forge"

    fun validOrderId(id: String): Boolean =
        id.matches(Regex("[a-z0-9][a-z0-9-]{2,63}")) && !id.contains("..")

    fun dir(orderId: String): String {
        require(validOrderId(orderId)) { "недопустимый id заказа: $orderId" }
        return "$ROOT/$orderId"
    }
    fun orderFile(orderId: String) = dir(orderId) + "/order.md"
    fun draftFile(orderId: String, attempt: Int) = dir(orderId) + "/draft-$attempt.kt"
    fun logFile(orderId: String, attempt: Int) = dir(orderId) + "/stderr-$attempt.log"
    fun reportFile(orderId: String) = dir(orderId) + "/report.json"
    fun finalDraft(orderId: String) = dir(orderId) + "/final.kt"

    /** Возобновление после перезапуска: последняя испытанная попытка, ничего не перетирая. */
    fun resumeAttempt(existingDraftAttempts: List<Int>): Int =
        existingDraftAttempts.maxOrNull() ?: 0
}
