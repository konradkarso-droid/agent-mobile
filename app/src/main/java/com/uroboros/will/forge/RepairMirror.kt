package com.uroboros.will.forge

/**
 * Ожидание перед компиляцией ремонта или составной функции. Один прогноз на один черновик.
 * Нет весов и счётчика побед. Проверка не меняет решение Кузницы.
 */
internal data class RepairMirror(val basis: Basis, val build: Boolean?, val control: Boolean?) {
    enum class Basis(val label: String) {
        STAGES("разбиение расчёта на функции"),
        FRAGMENTS("связка фрагментов на открытых примерах"),
        PROTOTYPE("прошлая сборка похожей функции"),
        PUBLIC("открытые примеры"),
        LESSON("повтор урока, независимость прогноза не гарантирована"),
        NONE("недостаточно данных"),
    }

    companion object {
        fun forecast(previousBuild: Boolean?, publicPassed: Boolean, hasControl: Boolean,
                     reused: Boolean): RepairMirror = when {
            reused -> RepairMirror(Basis.LESSON, true, null)
            publicPassed -> RepairMirror(Basis.PUBLIC, true, true.takeIf { hasControl })
            previousBuild != null -> RepairMirror(Basis.PROTOTYPE, previousBuild, null)
            else -> RepairMirror(Basis.NONE, null, null)
        }
    }

    fun describe(): String {
        fun answer(value: Boolean?) = when (value) { true -> "да"; false -> "нет"; null -> "нет прогноза" }
        return "Зеркало ремонта · ${basis.label}\nДо проверки · сборка — ${answer(build)}, контроль — ${answer(control)}"
    }

    /** Неизвестный факт и отсутствие прогноза различаются даже при отказе среды. */
    data class Check(val expected: Boolean?, val actual: Boolean?) {
        val verdict get() = when {
            expected == null -> "ABSTAIN"
            actual == null -> "UNKNOWN"
            expected == actual -> "MATCH"
            else -> "MISS"
        }
        fun describe(): String {
            val fact = when (actual) { true -> "да"; false -> "нет"; null -> "неизвестно" }
            if (expected == null) return "без прогноза, факт $fact"
            val prediction = if (expected) "да" else "нет"
            val mark = when (actual) { null -> "нет сверки"; expected -> "совпало"; else -> "промах" }
            return "прогноз $prediction, факт $fact · $mark"
        }
    }

    data class Review(val basis: Basis, val build: Check, val control: Check) {
        fun describe() = "Зеркало ремонта · ${basis.label}\nСборка · ${build.describe()}" +
            "\nСкрытый контроль · ${control.describe()}"
    }

    fun compare(compiled: Boolean?, passed: Boolean?) = Review(basis, Check(build, compiled),
        Check(control, passed.takeIf { compiled == true }))
}
