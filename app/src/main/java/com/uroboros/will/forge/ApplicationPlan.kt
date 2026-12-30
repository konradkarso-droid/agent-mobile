package com.uroboros.will.forge

import com.uroboros.util.TextFold
import com.uroboros.will.forge.ExampleFields.Role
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
    val review: ExampleReview?,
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
        if (review?.question != null) append("\n" + review.question)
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

        fun design(goal: String, example: String? = null,
                   lexicon: ExampleFields.Words? = null): ApplicationPlan {
            val (subject, inline) = ExampleReview.split(goal)
            val text = TextFold.fold(subject)
            val sample = example ?: inline
            val review = ExampleReview.review(text, sample, lexicon)
            val accepted = sample.takeIf { review?.question == null }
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
            val expenses = review == null && words.any { it in setOf("расходы", "расходов", "трат", "траты") }
            val chart = words.any { it.startsWith("диаграмм") || it in setOf("график", "графиками", "графики") } &&
                !Regex("""(?<!\p{L})без\s+(диаграмм|график)""").containsMatchIn(text)
            val store = (expenses || words.any { it.startsWith("сохран") || it.startsWith("заметк") || it == "заметок" }) &&
                "без сохранения" !in text && "не сохраня" !in text
            val proposed = if (expenses) "120 и 80 дают итог 200" +
                (if (store) " и после перезапуска" else "") + "." else null
            val value = when {
                review != null -> review.kind.value
                expenses -> Data.TOTAL
                else -> Data.VALUE
            }
            val acceptance = ApplicationModules.Acceptance(value, store, chart, offline,
                accepted ?: proposed, review?.question)
            val modules = parts(target, languages, acceptance, review)
            return ApplicationPlan(subject, target, languages, offline, research, modules, accepted, proposed, review)
        }

        // Для известной пары предлагаем интерфейс на Kotlin и обработку на Python.
        // Остальные сочетания требуют распределения ролей при уточнении заказа.
        private fun parts(target: Target, languages: List<String>,
                          acceptance: ApplicationModules.Acceptance, review: ExampleReview?): ApplicationModules {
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
                review != null -> review.kind.input
                expenses -> "Отличить пустое поле от нуля."
                else -> "Проверить пустой ввод."
            })
            // Результат расчёта проверяем до записи. Суммы расходов и заметки
            // по-прежнему восстанавливаются из первичных записей.
            val source = mapOf((if (store && review == null) "store" else "input") to records)
            if (review != null) {
                val rule = if (review.forbidDebt) " Списать ровно остаток до нуля. При превышении остатка " +
                    "отказать до записи и оставить остаток прежним." else ""
                parts += Part("logic", review.kind.title, core, source, value, review.kind.test + rule)
                if (store) parts += Part("store", "Хранение", ui, mapOf("logic" to value), value,
                    "После перезапуска сверить ${value.label} с последним принятым значением.")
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
            if (store) required["store"] = if (review != null) value else records
            val repeat = if (offline) "Отключить сеть и повторить весь сценарий." else "Повторить весь сценарий."
            parts += Part("check", "Приёмка", null, required, Data.VERDICT,
                listOfNotNull(review?.challenge, repeat).joinToString(" "))
            return checkNotNull(ApplicationModules.connect(parts, acceptance))
        }
    }
}

/** Одна операция каждого вида. Роль начального остатка не зависит от
 * места фразы, но порядок реальных операций изменять нельзя. */
internal object StockReview {
    private val stock = Regex("""(?<!\p{L})(?:материал(?:ы|ов|а|ам|ами)?|склад(?:а|е|ской)?|товар(?:ы|ов|а)?|запас(?:ы|ов))(?!\p{L})""")
    private val movement = Regex("""(?<!\p{L})(?:приход\p{L}*|списан\p{L}*|остат(?:ок|к\p{L}*)|поступлени\p{L}*)(?!\p{L})""")
    private val materialUse = Regex("""(?<!\p{L})(?:расход(?:ы|ов|а)?|учета?)\s+материалов(?!\p{L})""")
    private val prohibition = Regex(
        """(?<!\p{L})(?:запрет(?:ить)?|запрещать|не допускай|не допускать|без)\s+ухода?\s+в\s+минус(?!\p{L})""")

    fun applies(text: String) = materialUse.containsMatchIn(text) ||
        (stock.containsMatchIn(text) && movement.containsMatchIn(text))

    fun forbidden(text: String) = prohibition.containsMatchIn(text)

    // Только для распознавания проекта. Остальные запреты остаются в исходном тексте.
    fun withoutStockRule(text: String): String =
        if (applies(text)) prohibition.replace(text, " ") else text
}

/** Какой расчёт заказан, определяет цель. Подгонять тип расчёта под
 * ожидаемый ответ нельзя. Распознаём только явно названные величины. */
internal enum class Calculation(
    val value: Data, val title: String, val input: String, val test: String,
    val ask: String, val roles: List<Role>,
) {
    STOCK(Data.BALANCE, "Расчёт остатка", "Отличить начальный остаток, приход и списание одного товара.",
        "К начальному остатку прибавить приход и вычесть списание.",
        "Сколько было, сколько пришло, сколько списали и сколько осталось?",
        listOf(Role.START, Role.IN, Role.OUT, Role.BALANCE)),
    PURCHASE(Data.COST, "Расчёт стоимости", "Указать цену за штуку в рублях и количество штук.",
        "Умножить цену за штуку на количество. При нулевом количестве проверить нулевую стоимость.",
        "Какие цену за штуку, количество и стоимость взять для проверки?",
        listOf(Role.PRICE, Role.COUNT, Role.COST)),
    TRIP(Data.DISTANCE, "Расчёт расстояния", "Указать постоянную скорость в км/ч и время в часах.",
        "Умножить постоянную скорость на время. При нулевом времени проверить нулевой путь.",
        "Какие скорость в км/ч, время в часах и расстояние в км взять для проверки?",
        listOf(Role.SPEED, Role.TIME, Role.DISTANCE));

    val labels = if (value == Data.BALANCE) roles + listOf(Role.REQUEST, Role.REFUSAL) else roles

    companion object {
        private val price = Regex("""(?<!\p{L})цен(?:а|е|у|ы|ой)(?!\p{L})""")
        private val count = Regex("""(?<!\p{L})количеств(?:о|у|а|ом)(?!\p{L})""")
        private val total = Regex("""(?<!\p{L})стоимост(?:ь|и)(?!\p{L})""")
        private val speed = Regex("""(?<!\p{L})скорост(?:ь|и|ью)(?!\p{L})""")
        private val duration = Regex("""(?<!\p{L})(?:время|времени|временем)(?!\p{L})""")
        private val distance = Regex("""(?<!\p{L})(?:расстояни[еяю]|путь|пути)(?!\p{L})""")
        private val other = Regex("""(?<!\p{L})(?:скидк|налог|доставк|ускорени|остановк|средн|заметк|расходов|расходы|трат)""")

        fun of(text: String): Calculation? {
            if (StockReview.applies(text)) return STOCK
            if (other.containsMatchIn(text)) return null
            val buy = listOf(price, count, total).all { it.containsMatchIn(text) }
            val trip = listOf(speed, duration, distance).all { it.containsMatchIn(text) }
            return when {
                buy == trip -> null
                buy -> PURCHASE
                else -> TRIP
            }
        }
    }
}

/** Проверка исходных данных до кода. Уточнение живёт в черновике одной
 * беседы. Проба другой ветви попадает в план, свидетельств запуска не даёт. */
internal data class ExampleReview(
    val kind: Calculation,
    val forbidDebt: Boolean,
    private val lexicon: ExampleFields.Words?,
    val question: String? = null,
    private val missing: Role? = null,
    private val keep: List<String> = emptyList(),
    private val disputed: Int? = null,
    val challenge: String? = null,
) {
    fun answer(phrase: String): String? {
        val text = ExampleFields.normalize(phrase)
        // Даже при сходстве с глаголом прихода знак определяет владелец.
        if (disputed != null && text in setOf("приход", "списание")) {
            return keep.mapIndexed { i, part ->
                if (i == disputed) "$text " + part.substringAfter(' ') else part
            }.joinToString(", ")
        }
        if (missing != null) {
            val addition = when {
                ExampleFields.number(text, lexicon) != null -> missing.title + " " + phrase.removeSuffix(".")
                ExampleFields.field(text, kind.labels, lexicon)?.role == missing -> phrase.removeSuffix(".")
                else -> null
            }
            if (addition != null) return (keep + addition).joinToString(", ")
        }
        // Реплику постороннего разговора не удерживаем. Явный полный
        // пример заменяет спорный целиком, не наследуя его числа.
        if (ExampleFields.formula(text, kind == Calculation.STOCK) != null) return phrase
        val parts = ExampleFields.parts(text)
        return phrase.takeIf { parts.size in 2..4 && ExampleFields.field(parts.first(), kind.labels, lexicon) != null }
    }

    private fun read(sample: String): ExampleReview {
        val body = ExampleFields.body(sample)
        val stock = kind == Calculation.STOCK
        val values = ExampleFields.formula(body, stock)
        val parts = values?.mapIndexed { i, n -> kind.roles[i].title + " " + n } ?: ExampleFields.parts(body)
        val format = if (stock) "Нужен один товар и целые количества в одной единице измерения."
            else "Нужны целые неотрицательные значения. " + kind.input
        fun unclear() = copy(question = "$format ${kind.ask}")
        if (parts.size !in kind.roles.size - 1..kind.roles.size) return unclear()
        val fields = linkedMapOf<Role, ExampleFields.Field>()
        for ((index, part) in parts.withIndex()) {
            val field = ExampleFields.field(part, kind.labels, lexicon) ?: run {
                val hint = if (stock) ExampleFields.hint(part, lexicon) else null
                return if (hint == null) unclear() else copy(question = hint, disputed = index, keep = parts)
            }
            val key = when (field.role) {
                Role.REQUEST, Role.REFUSAL -> Role.OUT
                else -> field.role
            }
            if (key in fields) return unclear()
            if (key == Role.OUT && Role.IN !in fields) return copy(question =
                "Списание указано раньше прихода. Можешь привести пример с приходом до списания?")
            fields[key] = field
        }
        if (stock && fields.values.mapNotNull { it.unit }.distinct().size > 1) return unclear()
        val absent = (kind.roles - fields.keys).singleOrNull()
        if (absent != null) {
            if (stock && absent != Role.START) return unclear()
            val prompt = if (stock) "Вторая доска. Без начального остатка итог неоднозначен. Сколько было до прихода?"
                else "Какое значение у поля «${absent.title}»?"
            return copy(question = prompt, missing = absent, keep = parts)
        }
        val ordered = kind.roles.map(fields::getValue)
        val prefix = fields.filterKeys { it != kind.roles.last() }.values.map { it.text }
        return if (stock) balance(ordered, prefix) else product(ordered, prefix)
    }

    private fun mismatch(calculation: String, actual: Long, prefix: List<String>): ExampleReview {
        val end = kind.roles.last()
        return copy(question = "Вторая доска. $calculation, а в примере $actual. " +
            "Уточни итог словами «${end.title} …» или пришли пример целиком. Какой итог верен?",
            missing = end, keep = prefix)
    }

    private fun balance(fields: List<ExampleFields.Field>, prefix: List<String>): ExampleReview {
        val (before, received, issued, after) = fields.map { it.value }
        // Сумма двух полей до 18 цифр помещается в Long.
        val available = before + received
        val action = fields[2].role
        if (issued > available) {
            if (!forbidDebt) return copy(question =
                "Доступно $available, запрошено $issued. Как поступать при нехватке товара?")
            if (action == Role.OUT) return copy(question =
                "Вторая доска. Списано $issued при наличии $available, хотя уход в минус запрещён. " +
                    "Как выглядит пример с отказом в списании и неизменным остатком?")
            if (after != available) return copy(question =
                "Вторая доска. После отказа должно остаться $available, указано $after. ${kind.ask}")
        } else {
            if (action == Role.REFUSAL) return copy(question =
                "Доступно $available, списание $issued укладывается в остаток. Чем вызван отказ?")
            if (after + issued - received != before)
                return mismatch("$before + $received − $issued = ${available - issued}", after, prefix)
        }
        val balance = after.coerceAtLeast(1L)
        val probe = if (forbidDebt) "При остатке $balance запросить списание ${balance + 1}. " +
            "Проверить отказ и остаток $balance." else null
        return copy(challenge = probe)
    }

    private fun product(fields: List<ExampleFields.Field>, prefix: List<String>): ExampleReview {
        val (rate, count, result) = fields.map { it.value }
        // Обратный ход требует и частного, и нулевого остатка. При нуле
        // деление не определено. Для объяснения перемножаем без переполнения.
        val agrees = if (count == 0L) result == 0L else result / count == rate && result % count == 0L
        if (!agrees) {
            val expected = rate.toBigInteger() * count.toBigInteger()
            return mismatch("$rate × $count = $expected", result, prefix)
        }
        val probe = if (kind == Calculation.PURCHASE)
            "При цене $rate руб. проверить стоимость одной штуки и двух штук."
        else "При скорости $rate км/ч проверить путь за один час и за два часа."
        return copy(challenge = "$probe Ожидаемые значения — $rate и ${rate * 2}.")
    }

    companion object {
        private val marker = Regex("""(?<!\p{L})например(?!\p{L})""", RegexOption.IGNORE_CASE)

        fun split(goal: String): Pair<String, String?> {
            val i = marker.find(goal)?.range?.first ?: return goal to null
            if (Calculation.of(TextFold.fold(goal.take(i))) == null) return goal to null
            return goal.take(i).trimEnd(' ', ',', '.', ':', '\n') to goal.drop(i)
        }

        fun review(goal: String, sample: String?,
                   lexicon: ExampleFields.Words?): ExampleReview? {
            val kind = Calculation.of(goal) ?: return null
            val review = ExampleReview(kind, kind == Calculation.STOCK && StockReview.forbidden(goal), lexicon)
            return if (sample == null) review.copy(question = kind.ask) else review.read(sample)
        }
    }
}
