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

    // Подтверждение и выдача принадлежат окну на компьютере.
    val stockExample: StockExample? get() = review?.stockExample?.takeIf {
        target == Target.DESKTOP && offline && !researchRequested &&
            languages.all { it == "Kotlin" } && modules.acceptance.store &&
            !modules.acceptance.chart && example != null && review.question == null
    }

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

/** Начальный остаток можно назвать позже. Операции идут в порядке рассказа. */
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
        "От начального остатка выполнять операции по порядку. После каждой сверять остаток.",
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

/** Числа для проверки одного товара. Это не заказ и не начальные данные журнала. */
internal class StockExample(val initial: Long, val unit: String?, steps: List<Step>) {
    data class Step(val incoming: Boolean, val amount: Long, val refused: Boolean, val balance: Long)
    val steps: List<Step> = java.util.Collections.unmodifiableList(ArrayList(steps))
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
    val stockExample: StockExample? = null,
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
        val parts = ExampleFields.parts(ExampleFields.body(text))
        return phrase.takeIf {
            parts.size >= 2 && if (kind == Calculation.STOCK) {
                stockField(parts.first(), initial = true) != null
            } else {
                parts.size <= kind.roles.size && productPart(parts.first()) != null
            }
        }
    }

    private fun read(sample: String): ExampleReview {
        val body = ExampleFields.body(sample)
        val stock = kind == Calculation.STOCK
        val values = ExampleFields.formula(body, stock)
        val parts = values?.mapIndexed { i, n -> kind.roles[i].title + " " + n } ?: ExampleFields.parts(body)
        val format = if (stock) "Нужен один товар и целые количества в одной единице измерения."
            else "Нужны целые неотрицательные значения. " + kind.input
        fun unclear() = copy(question = "$format ${kind.ask}")
        if (stock) return readStock(parts, ::unclear)
        if (parts.size > kind.roles.size) return unclear()
        val fields = linkedMapOf<Role, ExampleFields.Field>()
        for (part in parts) {
            for (field in productPart(part) ?: return unclear()) {
                if (fields.put(field.role, field) != null) return unclear()
            }
        }
        if (fields.size < 2) return unclear()
        if (fields[Role.PRICE]?.text?.startsWith("по ") == true && Role.COUNT !in fields)
            return unclear()
        val absent = (kind.roles - fields.keys).singleOrNull()
        if (absent != null) return copy(question = "Какое значение у поля «${absent.title}»?",
            missing = absent, keep = parts)
        return product(kind.roles.map(fields::getValue),
            fields.filterKeys { it != kind.roles.last() }.values.map { it.text })
    }

    // Отдельная величина или связка двух исходных полей. Итог не участвует
    // в выборе ролей. В новых формах требуем единицу и проверяем всю подпись.
    private fun productPart(part: String): List<ExampleFields.Field>? {
        val purchase = kind == Calculation.PURCHASE
        fun single(text: String): ExampleFields.Field? {
            ExampleFields.field(text, kind.labels, lexicon)?.let { return it }
            fun measured(role: Role, amount: String): ExampleFields.Field? =
                ExampleFields.field("${role.title} $amount", listOf(role), lexicon)
                    ?.takeIf { it.unit != null }?.copy(text = text)
            return if (purchase) when {
                text.startsWith("по ") -> measured(Role.PRICE, text.removePrefix("по "))
                text.startsWith("получилось ") -> measured(Role.COST, text.removePrefix("получилось "))
                text.endsWith(" за штуку") -> measured(Role.PRICE, text.removeSuffix(" за штуку"))
                text.endsWith(" за единицу") -> measured(Role.PRICE, text.removeSuffix(" за единицу"))
                text.endsWith(" купили") -> measured(Role.COUNT, text.removeSuffix(" купили"))
                text.endsWith(" взяли") -> measured(Role.COUNT, text.removeSuffix(" взяли"))
                else -> measured(Role.COUNT, text)
            } else when {
                text.startsWith("со скоростью ") -> measured(Role.SPEED, text.removePrefix("со скоростью "))
                text.endsWith(" скорость") -> measured(Role.SPEED, text.removeSuffix(" скорость"))
                text.startsWith("ехали ") -> measured(Role.TIME, text.removePrefix("ехали "))
                text.startsWith("в пути ") -> measured(Role.TIME, text.removePrefix("в пути "))
                text.endsWith(" ехали") -> measured(Role.TIME, text.removeSuffix(" ехали"))
                else -> measured(Role.TIME, text)
            }
        }
        single(part)?.let { return listOf(it) }
        val link = if (purchase) " по " else " со скоростью "
        val at = part.indexOf(link)
        if (at < 0) return null
        val left = single(part.substring(0, at)) ?: return null
        val right = single(part.substring(at + 1)) ?: return null
        if (left.role != kind.roles[1] || left.unit == null || right.role != kind.roles[0]) return null
        return listOf(left, right)
    }

    // Переставляем только явную подпись внутри одного поля. Без временной
    // привязки «в наличии» после движения может означать промежуточный итог.
    private fun stockField(text: String, initial: Boolean): ExampleFields.Field? {
        ExampleFields.field(text, kind.labels, lexicon)?.let { return it }
        val tail = text.substringAfterLast(' ')
        val canonical = when {
            initial && text.startsWith("в наличии ") -> "было " + text.removePrefix("в наличии ")
            initial && text.startsWith("сначала было ") -> text.removePrefix("сначала ")
            tail in listOf("было", "получили", "привезли", "выдали", "списали") ->
                "$tail " + text.substringBeforeLast(' ')
            else -> return null
        }
        return ExampleFields.field(canonical, kind.labels, lexicon)
            ?.takeIf { it.unit != null }?.copy(text = text)
    }

    private fun readStock(parts: List<String>, unclear: () -> ExampleReview): ExampleReview {
        if (parts.size < 3) return unclear()
        val fields = mutableListOf<ExampleFields.Field>()
        val seen = mutableSetOf<Role>()
        for ((index, part) in parts.withIndex()) {
            val next = part.startsWith("затем ") || part.startsWith("потом ")
            val body = if (next) part.substringAfter(' ') else part
            val place = when {
                body.startsWith("на склад ") -> Role.IN
                body.startsWith("со склада ") -> Role.OUT
                else -> null
            }
            val label = if (place == null) body else body.substringAfter(' ').substringAfter(' ')
            val field = stockField(label, initial = index == 0) ?: run {
                if (next || place != null) return unclear()
                val hint = ExampleFields.hint(part, lexicon) ?: return unclear()
                return copy(question = hint, disputed = index, keep = parts)
            }
            if (place != null && place != field.role) return unclear()
            val key = when (field.role) {
                Role.REQUEST, Role.REFUSAL -> Role.OUT
                else -> field.role
            }
            // Без явного перехода повтор может быть поправкой или дублем.
            if (next && (key == Role.START || key == Role.BALANCE ||
                (Role.IN !in seen && Role.OUT !in seen))) return unclear()
            if (!seen.add(key) && !next) return unclear()
            // «Списано» в сводке до прихода может означать итог за весь период.
            if (key == Role.OUT && Role.IN !in seen && !next &&
                (label.startsWith("списано ") || label.startsWith("списание ")))
                return copy(question = "Списание указано раньше прихода. В каком порядке прошли операции?")
            fields += field.copy(text = part)
        }
        if (fields.mapNotNull { it.unit }.distinct().size > 1) return unclear()
        if (Role.IN !in seen || Role.OUT !in seen || Role.BALANCE !in seen) return unclear()
        if (Role.START !in seen) {
            val first = fields.first { it.role != Role.BALANCE }
            val whenText = if (first.role == Role.IN) "до прихода" else "до списания"
            return copy(question = "Вторая доска. Без начального остатка итог неоднозначен. Сколько было $whenText?",
                missing = Role.START, keep = parts)
        }
        return balance(fields)
    }

    private fun mismatch(calculation: String, actual: Long, prefix: List<String>): ExampleReview {
        val end = kind.roles.last()
        return copy(question = "Вторая доска. $calculation, а в примере $actual. " +
            "Уточни итог словами «${end.title} …» или пришли пример целиком. Какой итог верен?",
            missing = end, keep = prefix)
    }

    private fun balance(fields: List<ExampleFields.Field>): ExampleReview {
        var available = fields.single { it.role == Role.START }.value
        val initial = available
        val steps = mutableListOf<StockExample.Step>()
        val calculation = StringBuilder(available.toString())
        var received = false
        for (field in fields) {
            val n = field.value
            val refused = field.role != Role.IN && n > available
            when (field.role) {
                Role.START, Role.BALANCE -> continue
                Role.IN -> {
                    if (n > Long.MAX_VALUE - available) return copy(question =
                        "Промежуточный остаток слишком велик. Можешь привести пример с меньшими числами?")
                    available += n
                    calculation.append(" + $n")
                    received = true
                }
                Role.REQUEST, Role.REFUSAL, Role.OUT -> {
                    if (n > available) {
                        if (!forbidDebt) return copy(question =
                            "Доступно $available, запрошено $n. Как поступать при нехватке товара?")
                        if (field.role == Role.OUT) {
                            val order = if (!received) "Списание указано раньше прихода. " else ""
                            return copy(question = "Вторая доска. ${order}Списано $n при наличии $available, " +
                                "хотя уход в минус запрещён. Как выглядела операция с учётом отказа?")
                        }
                        calculation.append(" − 0 (отказ списать $n)")
                    } else {
                        if (field.role == Role.REFUSAL) return copy(question =
                            "Доступно $available, списание $n укладывается в остаток. Чем вызван отказ?")
                        available -= n
                        calculation.append(" − $n")
                    }
                }
                else -> error("Ожидалось движение одного товара")
            }
            steps += StockExample.Step(field.role == Role.IN, n, refused, available)
        }
        val after = fields.single { it.role == Role.BALANCE }.value
        if (after != available) return mismatch("$calculation = $available", after,
            fields.filter { it.role != Role.BALANCE }.map { it.text })
        val balance = after.coerceAtLeast(1L)
        val probe = if (forbidDebt) "При остатке $balance запросить списание ${balance + 1}. " +
            "Проверить отказ и остаток $balance." else null
        return copy(challenge = probe, stockExample = if (forbidDebt)
            StockExample(initial, fields.firstNotNullOfOrNull { it.unit }, steps) else null)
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
