package com.uroboros.memory.dream

import com.uroboros.memory.StickerDao
import com.uroboros.memory.nav.LemmaHolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Сверка заявок о себе ([SelfClaim.Checker]) по памяти устройства — одно место
 * для экрана, телеграма, доски и облака агента. Разойдись они, одна и та же
 * выдумка подхватывалась бы в одном месте и отсеивалась в другом.
 *
 * Читает при каждом вызове: память, сны последних [DreamWeaver.QUEUE_NIGHTS]
 * ночей, имена агента и ключ владельца. Словарь не грузит — его грузят экран и
 * служба; не загружен — сверки нет ([NO_DICTIONARY]).
 */
object SelfClaimReader {

    suspend fun checker(identity: ChatIdentity, stickers: StickerDao, dreams: DreamDao): SelfClaim.Checker? {
        val words = DreamPlot.Words.of(LemmaHolder.loaded, identity.names()) ?: return null
        return withContext(Dispatchers.IO) {
            SelfClaim.Checker(
                stickers.getAll(),
                dreams.ofRecentNights(DreamWeaver.QUEUE_NIGHTS, 0),
                words,
                identity.ownerKeyId(),
            )
        }
    }

    /** Почему сверки нет, когда [checker] вернул null. */
    const val NO_DICTIONARY = "словарь начальных форм не загружен"
}
