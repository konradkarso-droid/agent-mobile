package com.uroboros.will.forge

/**
 * Раунд спора двух агентов: исход по дельте редакций плана. L1 — ни Android,
 * ни модели; вердикт считается кодом.
 *
 * Порядок проверки значим: снятие шага бьёт переупорядочение,
 * переупорядочение бьёт добавление. NO_PROGRESS — план не двинулся, правки
 * перестали менять суть: спор остановлен.
 *
 * Чего не умеет: не видит переименование шага (считается снятием+добавлением,
 * то есть STEP_REMOVED), не видит слияния двух шагов в один и не сравнивает
 * формулировки — только имена шагов и добавленные инварианты.
 */
enum class DebateOutcome { STEP_REMOVED, REORDERED, INVARIANT_ADDED, NO_PROGRESS }

object DebateRound {

    /**
     * prev -> next по шагам плана; invariantsAdded — добавленные инварианты.
     * Снятие шага: prev - next непусто. Тот же набор в другом порядке:
     * REORDERED. Добавление шага или инварианта: INVARIANT_ADDED.
     * Иначе NO_PROGRESS — стоп спора.
     */
    fun outcome(
        prevSteps: List<String>,
        nextSteps: List<String>,
        invariantsAdded: List<String> = emptyList(),
    ): DebateOutcome {
        val prev = prevSteps.toSet()
        val next = nextSteps.toSet()
        if ((prev - next).isNotEmpty()) return DebateOutcome.STEP_REMOVED
        if (prev == next && prevSteps != nextSteps) return DebateOutcome.REORDERED
        if ((next - prev).isNotEmpty() || invariantsAdded.isNotEmpty()) return DebateOutcome.INVARIANT_ADDED
        return DebateOutcome.NO_PROGRESS
    }
}
