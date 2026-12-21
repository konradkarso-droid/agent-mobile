package com.uroboros.will.forge

import com.uroboros.util.TextFold

/**
 * Проект из разговора. Выбор языка описывает намерение владельца. Он ничего
 * не говорит об установленных инструментах и не даёт разрешения их скачать.
 * У каждого предложенного шага есть наблюдаемый результат. Даже если правило
 * узнано, у всех пунктов до настоящей проверки отсутствует свидетельство.
 */
internal class ApplicationPlan private constructor(
    val goal: String,
    val target: Target,
    val languages: List<String>,
    val offline: Boolean,
    val researchRequested: Boolean,
    val steps: Map<String, String>,
    val example: String?,
    val proposed: String?,
) {
    enum class Target { ANDROID, DESKTOP, BOTH, OPEN }

    val graph = ChecklistGraph.Graph(steps.keys.map { id ->
        val needs = when (id) {
            "input" -> emptyList()
            "store", "logic" -> listOf("input")
            "result" -> listOf("logic")
            "check" -> steps.keys.filter { it != "check" }
            else -> error("Неизвестная часть проекта")
        }
        ChecklistGraph.Item(id, false, if (id == "check") ChecklistGraph.Gate.TEST else ChecklistGraph.Gate.L1, needs)
    })

    fun describe(): String = buildString {
        val platform = when (target) {
            Target.ANDROID -> "Android"
            Target.DESKTOP -> "компьютер"
            Target.BOTH -> "Android и компьютер"
            Target.OPEN -> "платформу нужно уточнить"
        }
        appendLine("Черновик проекта · $platform")
        appendLine(goal)
        if (languages.isNotEmpty()) appendLine("Языки проекта · " + languages.joinToString(" + "))
        else if (target == Target.ANDROID) appendLine("Для Android предлагаю Kotlin.")
        else appendLine("Язык пока открыт.")
        if (target == Target.DESKTOP || target == Target.BOTH)
            appendLine("На компьютере нужны местные инструменты и зависимости для каждого языка.")
        if (target != Target.DESKTOP) {
            appendLine("На телефоне пока доступна проверка фрагментов Kotlin.")
            if ("Python" in languages) appendLine("Для Python на телефоне ещё нужна среда выполнения." +
                if ("Kotlin" in languages) " Для связи с Kotlin нужен обмен данными между частями." else "")
        }
        if (researchRequested)
            appendLine("Для проектирования можно отдельно сверить источники. Поиск не запускал.")
        appendLine("Предлагаю такой порядок работы")
        checkNotNull(ChecklistGraph.design(graph)).forEachIndexed { n, id ->
            appendLine("${n + 1}. ${steps.getValue(id)}")
        }
        if (example != null) appendLine("Твой пример для проверки · $example")
        else if (proposed != null) appendLine("Предлагаю проверить на примере · $proposed")
        append("План составлен без сети. Сборку и тесты не запускал, APK не создан.")
        if (example == null && proposed == null)
            append("\nКакое действие и какой результат взять для проверки? Приведи один пример.")
    }

    companion object {
        private val token = Regex("""[\p{L}]+(?:\+\+|#)?""")
        private val language = mapOf(
            "kotlin" to "Kotlin", "котлин" to "Kotlin", "котлине" to "Kotlin",
            "python" to "Python", "питон" to "Python", "питоне" to "Python",
            "пайтон" to "Python", "пайтоне" to "Python",
            "rust" to "Rust", "java" to "Java", "go" to "Go", "javascript" to "JavaScript",
            "typescript" to "TypeScript", "c++" to "C++", "c#" to "C#", "swift" to "Swift",
        )
        private val disconnected = Regex("""(?<!\p{L})(без\s+(доступа\s+к\s+)?(интернета?|сети)|офф?лайн|offline|автономно)(?!\p{L})""")

        fun design(goal: String, example: String? = null): ApplicationPlan {
            val text = TextFold.fold(goal)
            val words = token.findAll(text).map { it.value }.toList()
            val desktop = words.any { it.startsWith("десктоп") || it.startsWith("компьютер") ||
                it in setOf("пк", "windows", "linux", "macos") }
            val phone = words.any { it.startsWith("телефон") || it.startsWith("андроид") ||
                it in setOf("android", "apk", "апк") }
            val target = when {
                desktop && phone -> Target.BOTH
                desktop -> Target.DESKTOP
                phone -> Target.ANDROID
                else -> Target.OPEN
            }
            val languages = words.mapIndexedNotNull { i, word ->
                if (words.getOrNull(i - 1) in setOf("без", "не", "кроме")) null
                else language[word] ?: word.takeIf { words.getOrNull(i - 1) == "на" &&
                    it.all { c -> c in 'a'..'z' } && it !in setOf("android", "windows", "linux", "macos", "apk") }
            }.distinct()
            val offline = disconnected.containsMatchIn(text)
            // Поиск материалов о проекте и доступ самой программы к сети независимы.
            val research = words.withIndex().any { (index, word) ->
                word in setOf("поищи", "изучи", "найди") && words.getOrNull(index - 1) != "не"
            }
            val expenses = words.any { it in setOf("расходы", "расходов", "трат", "траты") }
            val chart = words.any { it.startsWith("диаграмм") || it in setOf("график", "графиками", "графики") } &&
                !Regex("""(?<!\p{L})без\s+(диаграмм|график)""").containsMatchIn(text)
            val store = (expenses || words.any { it.startsWith("сохран") || it.startsWith("заметк") || it == "заметок" }) &&
                "без сохранения" !in text && "не сохраня" !in text
            val steps = linkedMapOf<String, String>()
            steps["input"] = if (expenses) "Ввести расходы по одному." else "Определить, какие данные вводит человек."
            if (store) steps["store"] = "Сохранить записи на устройстве и открыть их после перезапуска."
            steps["logic"] = if (expenses) "Посчитать сумму расходов." else "Отделить обработку данных от экрана."
            steps["result"] = if (chart) "Показать диаграмму и сверить её значения с данными." else "Показать результат на экране."
            steps["check"] = if (offline) "Отключить сеть и повторить весь сценарий." else "Сверить результат с ожидаемым."
            val proposed = if (expenses) "120 и 80 дают итог 200" +
                (if (store) " и после перезапуска" else "") + "." else null
            return ApplicationPlan(goal, target, languages, offline, research, steps, example, proposed)
        }
    }
}
