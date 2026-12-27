package com.uroboros.will

import com.uroboros.util.StructuralBoundary

/**
 * Спорное сокращение функции проверяем по размеру двух скомпилированных
 * версий. В телефоне обе пробы проходят через тот же допуск Termux, что
 * и обычная проверка. Если измерение недоступно, решение остаётся открытым.
 */
class BytecodeShrinkEscalator(private val compiler: BytecodeMeter) {

    /**
     * Refines [result] using bytecode size comparison. Only acts on
     * NEEDS_CONFIRMATION results with both before/after source available;
     * any other verdict (CLEAN, SUSPICIOUS, or missing source) passes through
     * unchanged — stage B only ever resolves ambiguity, never overrides a
     * confident stage-C verdict.
     */
    suspend fun refine(result: StructuralBoundary.ShrinkResult): StructuralBoundary.ShrinkResult {
        if (result.verdict != StructuralBoundary.ShrinkVerdict.NEEDS_CONFIRMATION) return result
        val beforeSource = result.beforeSource
        val afterSource = result.afterSource
        if (beforeSource == null || afterSource == null) return result

        val beforeSize = size(beforeSource) ?: return result
        val afterSize = size(afterSource) ?: return result

        val bytecodeRatio = 1.0 - (afterSize.toDouble() / beforeSize.toDouble())
        val textRatio = result.shrinkRatio

        val refinedVerdict = if (textRatio - bytecodeRatio >= COSMETIC_GAP_THRESHOLD) {
            // Байткод сократился заметно меньше, чем текст, — "урезание" в тексте
            // было в основном косметическим (пробелы/комментарии/переформулировка),
            // не настоящей логикой. Понижаем до CLEAN.
            StructuralBoundary.ShrinkVerdict.CLEAN
        } else {
            // Байткод сократился сопоставимо (или сильнее) текста — сокращение
            // было реальным. Подтверждаем подозрение stage C.
            StructuralBoundary.ShrinkVerdict.SUSPICIOUS
        }

        return result.copy(verdict = refinedVerdict)
    }

    // После отказа на первой пробе вторая уже не может уточнить результат.
    private suspend fun size(source: String): Long? =
        (compiler.measureBytecodeSize(source) as? BytecodeMeasurement.Success)?.jarSizeBytes?.takeIf { it > 0 }

    companion object {
        // Насколько ниже должен быть bytecode-ratio относительно text-ratio, чтобы
        // считать разницу "чисто косметической". Плейсхолдер того же статуса, что и
        // границы серой зоны в StructuralBoundary — не выведен из внешней статистики,
        // открыт для калибровки позже.
        private const val COSMETIC_GAP_THRESHOLD = 0.20
    }
}
