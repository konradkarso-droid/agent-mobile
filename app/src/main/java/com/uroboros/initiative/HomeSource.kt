package com.uroboros.initiative

import com.uroboros.safety.HomeEvents
import com.uroboros.safety.SafetyZone

/** Источник только для прибора «Дом». Чтение снимка не меняет журнал и не участвует в выборе инициативы. */
class HomeSource(
    events: List<HomeEvents.Event>,
    private val label: (SafetyZone) -> String,
    private val time: (Long) -> String,
) {
    private val entries = events.takeLast(HomeEvents.MAX_EVENTS).asReversed()
    val hasEvents get() = entries.isNotEmpty()

    fun line(now: Long): String {
        val last = entries.firstOrNull() ?: return "Дом: за пределами нормы не был (с тех пор, как ведётся запись)"
        val day = entries.count { now - it.at in 0 until HomeEvents.DAY_MS }
        return "Дом: последнее — ${HomeEvents.describe(last, label, time)} · за сутки событий $day"
    }

    fun history(): String = entries.joinToString("\n\n") { HomeEvents.describe(it, label, time) }
}
