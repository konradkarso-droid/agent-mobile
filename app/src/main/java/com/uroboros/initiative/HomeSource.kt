package com.uroboros.initiative

import com.uroboros.safety.HomeEventStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Источник «расскажу о доме»: что агент пережил на своём железе без владельца
 * (safety.HomeEvents, «РАССКАЗ»), пока владелец молчит. Правило и строка —
 * HomeEvents.tell, без своих порогов; первым по порядку источников —
 * безопасность устройства выше всего (ARCHITECTURE.md §0).
 *
 * События отмечаются рассказанными, когда готовая строка попала в ленту экрана.
 */
class HomeSource(
    private val store: HomeEventStore,
    private val screenShown: () -> Boolean,
) : InitiativeSource {

    override suspend fun offer(): InitiativeSource.Offer {
        val tell = store.notice(::moment)
            ?: return InitiativeSource.Offer.Silent("дом — несказанного нет")
        return InitiativeSource.Offer.Notice("дом: ${tell.what}") { show ->
            if (store.publish(tell, show, background = !screenShown())) tell.line else null
        }
    }

    private fun moment(millis: Long): String = SimpleDateFormat("dd.MM HH:mm", Locale.US).format(Date(millis))
}
