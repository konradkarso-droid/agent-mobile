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
        val name = slot(automatic) + "_attempt"
        val state = prefs(context).all
        return state["${name}_key"] != key || state["${name}_early"] != false
    }

    /** Начало, отмена и пустая попытка не стирают последний сделанный
     * замер. Отпечаток и время каждой сводки проверяются отдельно. */
    fun saveSelection(context: Context, key: String, automatic: Boolean, summary: String,
                      earlyNext: Boolean, checked: Boolean = false) {
        val name = slot(automatic)
        val attempt = "${name}_attempt"
        val now = System.currentTimeMillis()
        val edit = prefs(context).edit().putBoolean("${attempt}_early", earlyNext)
        fun put(slot: String) {
            edit.putString("${slot}_key", key).putLong("${slot}_at", now).putString(slot, summary)
        }
        put(attempt)
        // Прежний формат сохраняется до первой полной сверки после обновления.
        if (checked) put(name)
        edit.apply()
    }

    fun selectionLines(context: Context, key: String): String {
        val snapshot = prefs(context).all
        fun read(slot: String): String? {
            if (snapshot["${slot}_key"] != key) return null
            val at = snapshot["${slot}_at"] as? Long ?: return null
            val summary = snapshot[slot] as? String ?: return null
            val time = java.text.DateFormat.getDateTimeInstance().format(java.util.Date(at))
            return "$time\n$summary"
        }
        fun line(automatic: Boolean): String {
            val name = slot(automatic)
            val label = if (automatic) "Самостоятельно" else "По кнопке"
            val previous = read(name)
            val current = read("${name}_attempt") ?: previous ?: return "$label · пока нет замера."
            val saved = if (previous != null && previous != current) "\nПредыдущая сводка · $previous" else ""
            return "$label · $current$saved"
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
