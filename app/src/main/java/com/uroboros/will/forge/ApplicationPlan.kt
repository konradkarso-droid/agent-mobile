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
    val stock: StockReview?,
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
        if (stock?.question != null) append("\n" + stock.question)
        else if (example == null && proposed == null)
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
            val (subject, inline) = StockReview.split(goal)
            val text = TextFold.fold(subject)
            val sample = example ?: inline
            val stock = StockReview.review(text, sample)
            val accepted = sample.takeIf { stock?.question == null }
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
            val expenses = stock == null && words.any { it in setOf("расходы", "расходов", "трат", "траты") }
            val chart = words.any { it.startsWith("диаграмм") || it in setOf("график", "графиками", "графики") } &&
                !Regex("""(?<!\p{L})без\s+(диаграмм|график)""").containsMatchIn(text)
            val store = (expenses || words.any { it.startsWith("сохран") || it.startsWith("заметк") || it == "заметок" }) &&
                "без сохранения" !in text && "не сохраня" !in text
            val proposed = if (expenses) "120 и 80 дают итог 200" +
                (if (store) " и после перезапуска" else "") + "." else null
            val value = when {
                stock != null -> Data.BALANCE
                expenses -> Data.TOTAL
                else -> Data.VALUE
            }
            val acceptance = ApplicationModules.Acceptance(value, store, chart, offline,
                accepted ?: proposed, stock?.question)
            val modules = parts(target, languages, acceptance, stock)
            return ApplicationPlan(subject, target, languages, offline, research, modules, accepted, proposed, stock)
        }

        // Для известной пары предлагаем интерфейс на Kotlin и обработку на Python.
        // Остальные сочетания требуют распределения ролей при уточнении заказа.
        private fun parts(target: Target, languages: List<String>,
                          acceptance: ApplicationModules.Acceptance, stock: StockReview?): ApplicationModules {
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
            parts += Part("input", "Ввод", ui, emptyMap(), records, when {
                stock != null -> "Отличить начальный остаток, приход и списание одного товара."
                expenses -> "Отличить пустое поле от нуля."
                else -> "Проверить пустой ввод."
            })
            // Журнал получает только проверенный остаток. Суммы расходов и заметки
            // по-прежнему восстанавливаются из первичных записей.
            val source = mapOf((if (store && stock == null) "store" else "input") to records)
            if (stock != null) {
                val rule = if (stock.forbidDebt) " Списать ровно остаток до нуля. При превышении остатка " +
                    "отказать до записи и оставить остаток прежним." else ""
                parts += Part("logic", "Расчёт остатка", core, source, value,
                    "К начальному остатку прибавить приход и вычесть списание.$rule")
                if (store) parts += Part("store", "Хранение", ui, mapOf("logic" to value), value,
                    "После перезапуска сверить остаток с последним принятым значением.")
            } else {
                if (store) parts += Part("store", "Хранение", ui, mapOf("input" to records), records,
                    "Сверить записи после перезапуска.")
                parts += Part("logic", if (expenses) "Подсчёт" else "Обработка", core, source, value,
                    if (expenses) "Учесть каждую сумму один раз." else "Сверить с примером владельца.")
            }
            val display = linkedMapOf("logic" to value)
            if (chart) {
                parts += Part("chart", "Диаграмма", ui, source, Data.CHART,
                    "Сравнить значения с исходными записями.")
                display["chart"] = Data.CHART
            }
            parts += Part("result", "Вывод", ui, display, Data.SCREEN,
                if (chart) "Сверить диаграмму и результат." else "Сверить показанное с результатом обработки.")
            val required = linkedMapOf("result" to Data.SCREEN)
            if (store) required["store"] = if (stock != null) value else records
            val repeat = if (offline) "Отключить сеть и повторить весь сценарий." else "Повторить весь сценарий."
            parts += Part("check", "Приёмка", null, required, Data.VERDICT,
                listOfNotNull(stock?.challenge, repeat).joinToString(" "))
            return checkNotNull(ApplicationModules.connect(parts, acceptance))
        }
    }
}

/**
 * Один товар, одна операция каждого вида, целые количества. Доска А строит
 * переход от начального остатка, доска Б восстанавливает начало по итогу.
 * Совпадение говорит только о примере. Свидетельство испытания программы
 * по-прежнему может дать лишь внешний проверяющий.
 */
internal class StockReview private constructor(
    val forbidDebt: Boolean,
    val question: String?,
    private val pending: String? = null,
    private val correctEnd: String? = null,
    val challenge: String? = null,
) {
    // Короткое число относится только к явно запрошенному начальному остатку.
    // Повторный полный пример заменяет прежний целиком, без склейки двух задач.
    fun answer(phrase: String): String? {
        val text = TextFold.fold(phrase)
        if (pending != null) {
            val opening = when {
                count.matches(text.trimEnd('.')) -> "Было $phrase".trimEnd('.')
                start.matches(text.trimEnd('.')) -> phrase.trimEnd('.')
                else -> null
            }
            if (opening != null) return "$opening, $pending"
        }
        if (correctEnd != null && end.matches(text.trimEnd('.'))) return "$correctEnd, $phrase"
        return phrase.takeIf { lead.containsMatchIn(text) || startsExample.containsMatchIn(text) }
    }

    companion object {
        private val stock = Regex("""(?<!\p{L})(?:материал(?:ы|ов|а|ам|ами)?|склад(?:а|е|ской)?|товар(?:ы|ов|а)?|запас(?:ы|ов))(?!\p{L})""")
        private val movement = Regex("""(?<!\p{L})(?:приход\p{L}*|списан\p{L}*|остат(?:ок|к\p{L}*)|поступлени\p{L}*)(?!\p{L})""")
        private val materialUse = Regex("""(?<!\p{L})(?:расход(?:ы|ов|а)?|учета?)\s+материалов(?!\p{L})""")
        private val prohibition = Regex(
            """(?<!\p{L})(?:запрет(?:ить)?|запрещать|не допускай|не допускать|без)\s+ухода?\s+в\s+минус(?!\p{L})""")
        private val marker = Regex("""(?<!\p{L})например(?!\p{L})""", RegexOption.IGNORE_CASE)
        private val lead = Regex("""^(?:например|если)(?!\p{L})[,:]?\s*""", RegexOption.IGNORE_CASE)
        private const val OPEN = "(?:было|в начале|изначально|начальный остаток)"
        private const val IN = "(?:приход|пришло|поступило|получили)"
        private const val OUT = "(?:списано|списали|списание|списать|попытка списать|попытались списать|отказ в списании)"
        private const val END = "(?:остаток|осталось|итог)"
        private val startsExample = Regex("""^(?:$OPEN|$IN)\s+[0-9]""")
        // Не теряем знак, дробную часть, вторую операцию или название другого товара.
        // До 18 цифр в поле, поэтому суммы двух полей помещаются в Long.
        private const val NUMBER = "[0-9]{1,18}"
        private const val UNIT = """единиц(?:а|ы)?|ед\.?|шт\.?|штук(?:а|и)?|кг"""
        private val count = Regex(NUMBER)
        private val start = Regex("""$OPEN\s+$NUMBER(?:\s+(?:$UNIT))?""")
        private val field = Regex("""($OPEN|$IN|$OUT|$END)\s+($NUMBER)(?:\s+($UNIT))?""")
        private val end = Regex("""$END\s+$NUMBER(?:\s+(?:$UNIT))?""")
        private val ending = Regex(END)
        private val incoming = Regex(IN)
        private val outgoing = Regex(OUT)
        private val opening = Regex(OPEN)
        private val separator = Regex("""[,;]|→|->|(?<!\p{L})и(?!\p{L})""")
        private const val ASK = "Можешь указать по порядку, сколько было, сколько пришло, сколько списали и сколько осталось?"
        private const val FORMAT = "Нужен один товар и целые количества в одной единице измерения. $ASK"

        fun applies(text: String) = materialUse.containsMatchIn(text) ||
            (stock.containsMatchIn(text) && movement.containsMatchIn(text))

        // Только для распознавания проекта. Остальные запреты остаются в исходном тексте.
        fun withoutStockRule(text: String): String =
            if (applies(text)) prohibition.replace(text, " ") else text

        fun split(goal: String): Pair<String, String?> {
            val i = marker.find(goal)?.range?.first ?: return goal to null
            if (!applies(TextFold.fold(goal.take(i)))) return goal to null
            return goal.take(i).trimEnd(' ', ',', '.', ':', '\n') to goal.drop(i)
        }

        fun review(goal: String, sample: String?): StockReview? {
            if (!applies(goal)) return null
            val rule = prohibition.containsMatchIn(goal)
            if (sample == null) return StockReview(rule, ASK)
            val body = sample.trim().replaceFirst(lead, "").trimEnd('.')
            val fields = separator.split(TextFold.fold(body))
            if (fields.size !in 3..4) return StockReview(rule, FORMAT)
            val values = mutableListOf<Long>()
            val units = mutableSetOf<String>()
            var action = ""
            for ((index, item) in fields.withIndex()) {
                val match = field.matchEntire(item.trim()) ?: return StockReview(rule, FORMAT)
                val (label, amount, unit) = match.destructured
                when (index + 4 - fields.size) {
                    0 -> if (!opening.matches(label)) return StockReview(rule, FORMAT)
                    1 -> if (!incoming.matches(label)) return StockReview(rule, FORMAT)
                    2 -> {
                        if (!outgoing.matches(label)) return StockReview(rule, FORMAT)
                        action = label
                    }
                    // На последнем месте допустим только итог.
                    3 -> if (!ending.matches(label)) return StockReview(rule, FORMAT)
                }
                values += amount.toLong()
                if (unit.isNotEmpty()) units += if (unit == "кг") "кг" else "шт"
            }
            if (units.size > 1) return StockReview(rule, FORMAT)
            if (values.size == 3) return StockReview(rule,
                "Вторая доска. Без начального остатка итог неоднозначен. Сколько было до прихода?", body)
            val (before, received, issued, after) = values
            val available = before + received
            val attempted = action in setOf("попытка списать", "попытались списать", "списать")
            val rejected = action == "отказ в списании"
            if (issued > available) {
                if (!rule) return StockReview(false,
                    "Доступно $available, запрошено $issued. Как поступать при нехватке товара?")
                if (!attempted && !rejected) return StockReview(true,
                    "Вторая доска. Списано $issued при наличии $available, хотя уход в минус запрещён. " +
                        "Как выглядит пример с отказом в списании и неизменным остатком?")
                if (after != available) return StockReview(true,
                    "Вторая доска. После отказа должно остаться $available, указано $after. $ASK")
            } else {
                if (rejected) return StockReview(rule,
                    "Доступно $available, списание $issued укладывается в остаток. Чем вызван отказ?")
                val impliedStart = after + issued - received
                if (impliedStart != before) return StockReview(rule,
                    "Вторая доска. $before + $received − $issued = ${available - issued}, " +
                        "а в примере $after. Уточни итог словами «осталось …» или пришли пример целиком. Какой итог верен?",
                    correctEnd = fields.dropLast(1).joinToString(", ") { it.trim() })
            }
            // Обычное списание не отличает отказ от обнуления. Перебор на одну
            // единицу при положительном запасе различает эти два варианта.
            val balance = after.coerceAtLeast(1L)
            val probe = if (rule) "При остатке $balance запросить списание ${balance + 1}. " +
                "Проверить отказ и остаток $balance." else null
            return StockReview(rule, null, challenge = probe)
        }
    }
}
