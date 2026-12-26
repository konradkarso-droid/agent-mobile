package com.uroboros.memory.judge

import android.content.Context

/** Начало и итог последнего разбора переживают перезапуск службы. */
internal object JudgeRunStatus {
    private const val PREFS = "last_judge_run"
    private const val STARTED = "started"
    private const val ENDED = "ended"
    private const val REASON = "reason"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Одна обезличенная сводка, отдельно от статуса рабочего суда. */
    fun saveShadow(context: Context, key: String, text: String) {
        prefs(context).edit().putString("shadow_key", key)
            .putLong("shadow_at", System.currentTimeMillis()).putString("shadow_text", text).apply()
    }

    fun shadowLine(context: Context, key: String): String? {
        val snapshot = prefs(context).all
        if (snapshot["shadow_key"] != key) return null
        val at = snapshot["shadow_at"] as? Long ?: return null
        val text = snapshot["shadow_text"] as? String ?: return null
        val whenSeen = java.text.DateFormat.getDateTimeInstance().format(java.util.Date(at))
        return "Последний замер · $whenSeen\n$text"
    }

    // Два последних замера очереди, даже если на этот раз до модели
    // не дошло ни одной пары. Старые измерения суда при этом остаются.
    private fun slot(automatic: Boolean) = if (automatic) "selection_auto" else "selection_manual"

    // Первое измерение для каждого вида запуска и отпечатка собираем до
    // длинного вызова. Старую сводку без этого признака не разбираем по тексту.
    fun beforeModel(context: Context, key: String, automatic: Boolean): Boolean {
        val name = slot(automatic)
        val state = prefs(context).all
        return state["${name}_key"] != key || state["${name}_early"] != false
    }

    fun saveSelection(context: Context, key: String, automatic: Boolean, summary: String, earlyNext: Boolean) {
        val name = slot(automatic)
        prefs(context).edit().putString("${name}_key", key)
            .putBoolean("${name}_early", earlyNext)
            .putLong("${name}_at", System.currentTimeMillis()).putString(name, summary).apply()
    }

    fun selectionLines(context: Context, key: String): String {
        val snapshot = prefs(context).all
        fun line(automatic: Boolean): String {
            val name = slot(automatic)
            val label = if (automatic) "Самостоятельно" else "По кнопке"
            val at = snapshot["${name}_at"] as? Long
            val summary = snapshot[name] as? String
            if (snapshot["${name}_key"] != key || at == null || summary == null) return "$label · пока нет замера."
            val time = java.text.DateFormat.getDateTimeInstance().format(java.util.Date(at))
            return "$label · $time\n$summary"
        }
        return "Отбор без вызова модели · совпадение темы ещё не означает спор.\n" +
            line(false) + "\n" + line(true)
    }

    fun start(context: Context, at: Long) {
        prefs(context).edit().putLong(STARTED, at).remove(ENDED).remove(REASON).apply()
    }

    fun finish(context: Context, startedAt: Long, at: Long, reason: String) {
        val store = prefs(context)
        if (store.getLong(STARTED, 0L) != startedAt || store.contains(ENDED)) return
        store.edit().putLong(ENDED, at).putString(REASON, reason).apply()
    }

    fun line(context: Context, running: Boolean, clock: (Long) -> String): String? {
        val store = prefs(context)
        val start = store.getLong(STARTED, 0L).takeIf { it != 0L } ?: return null
        val end = store.getLong(ENDED, 0L).takeIf { it != 0L }
        val reason = store.getString(REASON, null)
        return when {
            end != null && reason != null -> "Последний суд · ${clock(end)}. $reason"
            running -> null
            else -> "Последний суд начался ${clock(start)} и прервался до записи итога. " +
                "Причина неизвестна. Сведения о перезапуске процесса — в разделе «Комы»."
        }
    }
}
