package com.uroboros.safety

import android.content.Context

/**
 * Хранилище событий «дома» ([HomeEvents]): маленький файл настроек, не база —
 * событий не больше [HomeEvents.MAX_EVENTS], миграции не нужно (как
 * llm.ConversationTimes). Переживает кому и перезапуск.
 *
 * Пишут двое: поток зоны в ProcessObjects и обрыв в llm.LlmEngine — с разных
 * потоков, поэтому чтение и запись под одним замком.
 */
class HomeEventStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun read(): List<HomeEvents.Event> = synchronized(LOCK) { load() }

    fun onZone(zone: SafetyZone, power: PowerState, at: Long) = synchronized(LOCK) {
        HomeEvents.withZone(load(), zone, power, at)?.let(::save)
    }

    fun onCut(byHeat: Boolean, at: Long, cut: HomeEvents.Cut? = null) = synchronized(LOCK) {
        save(HomeEvents.withCut(load(), byHeat, at, cut))
    }

    /** До какого времени события рассказаны (HomeEvents, «РАССКАЗ»); null — ни разу. */
    fun toldUpTo(): Long? = synchronized(LOCK) {
        prefs.getLong(TOLD, -1L).takeIf { it >= 0 }
    }

    fun notice(time: (Long) -> String): HomeEvents.Tell? = synchronized(LOCK) {
        HomeEvents.tell(load(), toldUpTo(), time)
    }

    /** Сначала синхронное добавление в ленту экрана. Новые события остаются на следующий раз. */
    fun publish(tell: HomeEvents.Tell, show: (String) -> Unit, background: Boolean = false): Boolean = synchronized(LOCK) {
        tell.publishIfCurrent(toldUpTo(), show) { through ->
            val edit = prefs.edit().putLong(TOLD, through)
            // Пока экран закрыт, служба может заговорить только один раз.
            // Сохраняем одну готовую строку на случай гибели процесса до открытия.
            if (background) edit.putString(PENDING, tell.line)
            edit.apply()
        }
    }

    fun restoreNotice(show: (String) -> Unit) = synchronized(LOCK) {
        val line = prefs.getString(PENDING, null) ?: return@synchronized
        show(line)
        prefs.edit().remove(PENDING).apply()
    }

    private fun load(): List<HomeEvents.Event> =
        prefs.getString(KEY, null).orEmpty().lineSequence().mapNotNull { HomeEvents.decode(it) }.toList()

    private fun save(events: List<HomeEvents.Event>) {
        prefs.edit().putString(KEY, events.joinToString("\n") { HomeEvents.encode(it) }).apply()
    }

    private companion object {
        const val NAME = "home_events"
        const val KEY = "events"
        const val TOLD = "told_up_to"
        const val PENDING = "pending_screen_notice"

        /** Замок на процесс: хранилищ может быть создано несколько, файл один. */
        val LOCK = Any()
    }
}
