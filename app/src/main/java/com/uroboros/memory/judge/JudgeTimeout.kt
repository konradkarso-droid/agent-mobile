package com.uroboros.memory.judge

enum class JudgeStage(val label: String) {
    DIRECT("прямой судья"),
    PRINTED("печатный судья"),
}

/**
 * Пара остаётся у человека после второй отсечки. Его решение хранится отдельно
 * от вердиктов модели.
 *
 * Слой: домен мозга (L3, объявлен в MAP audit.yml), без Android-зависимостей.
 * Строка таблицы judge_timeouts — [JudgeTimeoutRow] (L0, составной ключ
 * firstId+secondId). Мозг ([JudgeRun]) конструирует только этот домен; перевод
 * в строку и чтение таблицы делает [JudgeTimeoutDao] (L0): Room собирает домен
 * из SELECT * по именам колонок.
 */
data class JudgeTimeout(
    val firstId: Long,
    val secondId: Long,
    val stage: JudgeStage,
    val lastAt: Long,
    val repeated: Boolean = false,
    val humanDispute: Boolean? = null,
)

data class JudgePairIds(val firstId: Long, val secondId: Long)
