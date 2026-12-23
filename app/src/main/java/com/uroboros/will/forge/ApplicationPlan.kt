package com.uroboros.will.forge

import com.uroboros.util.TextFold
import com.uroboros.will.forge.ApplicationModules.Data
import com.uroboros.will.forge.ApplicationModules.Part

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
    val modules: ApplicationModules,
    val example: String?,
    val proposed: String?,
) {
    enum class Target { ANDROID, DESKTOP, BOTH, OPEN }

    val graph get() = modules.graph
    val steps = modules.order.associate { it.id to it.describe() }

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
            if ("Kotlin" in languages) appendLine("Фрагменты Kotlin можно проверить на телефоне.")
            if ("Python" in languages) appendLine("Для Python на телефоне ещё нужна среда выполнения." +
                if ("Kotlin" in languages) " Для связи с Kotlin нужен обмен данными между частями." else "")
        }
        if (researchRequested)
            appendLine("Для проектирования можно отдельно сверить источники. Поиск не запускал.")
        appendLine("Предлагаю такие части и проверки")
        steps.values.forEachIndexed { n, step -> appendLine("${n + 1}. $step") }
        val bridges = modules.order.filter { part ->
            part.language != null && part.inputs.keys.any { key ->
                val source = modules.order.first { it.id == key }.language
                source != null && source != part.language
            }
        }
        if (languages.size > 1 && modules.order.none { it.language != null })
            appendLine("Нужно уточнить распределение языков между частями.")
        if (bridges.isNotEmpty())
            appendLine("На стыке языков проверить передачу данных и ошибок в обе стороны.")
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

        // Вызывается после распознавания просьбы в чате. Пока известно
        // только, что нужен проект, нет оснований выбирать модули и пример.
        private val subjects = setOf("программу", "программа", "приложение", "apk", "апк")
        private val platform = Regex("""(?:(?:на|для)\s+)?(?:телефон[ае]?|андроид[ае]?|android|компьютер[ае]?|пк|windows|linux|macos)""")

        // Одно устройство может быть ответом на «где», но не на «что делать».
        // Не принимаем произвольное предложение, в котором упомянут телефон.
        fun platformOnly(text: String): Boolean =
            platform.matches(disconnected.replace(TextFold.fold(text), " ").trim(' ', '.', '!', ','))

        fun needsPurpose(goal: String): Boolean {
            val text = TextFold.fold(goal)
            val subject = token.findAll(text).firstOrNull { it.value in subjects } ?: return false
            val tail = text.substring(subject.range.last + 1).trim(' ', '.', '!', ',', '\n', '\r', '\t')
            return tail.isEmpty() || platformOnly(tail)
        }

        fun targetOf(goal: String): Target = targetOf(token.findAll(TextFold.fold(goal)).map { it.value }.toList())

        private fun targetOf(words: List<String>): Target {
            val desktop = words.any { it.startsWith("десктоп") || it.startsWith("компьютер") ||
                it in setOf("пк", "windows", "linux", "macos") }
            val phone = words.any { it.startsWith("телефон") || it.startsWith("андроид") ||
                it in setOf("android", "apk", "апк") }
            return when {
                desktop && phone -> Target.BOTH
                desktop -> Target.DESKTOP
                phone -> Target.ANDROID
                else -> Target.OPEN
            }
        }

        fun design(goal: String, example: String? = null): ApplicationPlan {
            val text = TextFold.fold(goal)
            val words = token.findAll(text).map { it.value }.toList()
            val target = targetOf(words)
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
            val proposed = if (expenses) "120 и 80 дают итог 200" +
                (if (store) " и после перезапуска" else "") + "." else null
            val acceptance = ApplicationModules.Acceptance(if (expenses) Data.TOTAL else Data.VALUE,
                store, chart, offline, example ?: proposed)
            val modules = parts(target, languages, acceptance)
            return ApplicationPlan(goal, target, languages, offline, research, modules, example, proposed)
        }

        // Для известной пары предлагаем интерфейс на Kotlin и обработку на Python.
        // Остальные сочетания требуют распределения ролей при уточнении заказа.
        private fun parts(target: Target, languages: List<String>,
                          acceptance: ApplicationModules.Acceptance): ApplicationModules {
            val (value, store, chart, offline) = acceptance
            val expenses = value == Data.TOTAL
            val mixed = languages.toSet() == setOf("Kotlin", "Python")
            val ui = when {
                mixed || (languages.isEmpty() && target == Target.ANDROID) -> "Kotlin"
                else -> languages.singleOrNull()
            }
            val core = if (mixed) "Python" else ui
            val records = if (expenses) Data.AMOUNTS else Data.RECORDS
            val parts = mutableListOf<Part>()
            parts += Part("input", "Ввод", ui, emptyMap(), records,
                if (expenses) "Отличить пустое поле от нуля." else "Проверить пустой ввод.")
            if (store) parts += Part("store", "Хранение", ui, mapOf("input" to records), records,
                "Сверить записи после перезапуска.")
            val source = mapOf((if (store) "store" else "input") to records)
            parts += Part("logic", if (expenses) "Подсчёт" else "Обработка", core, source, value,
                if (expenses) "Учесть каждую сумму один раз." else "Сверить с примером владельца.")
            val display = linkedMapOf("logic" to value)
            if (chart) {
                parts += Part("chart", "Диаграмма", ui, source, Data.CHART,
                    "Сравнить значения с исходными записями.")
                display["chart"] = Data.CHART
            }
            parts += Part("result", "Вывод", ui, display, Data.SCREEN,
                if (chart) "Сверить диаграмму и результат." else "Сверить показанное с результатом обработки.")
            val required = linkedMapOf("result" to Data.SCREEN)
            if (store) required["store"] = records
            parts += Part("check", "Приёмка", null, required, Data.VERDICT,
                if (offline) "Отключить сеть и повторить весь сценарий." else "Повторить весь сценарий.")
            return checkNotNull(ApplicationModules.connect(parts, acceptance))
        }
    }
}
