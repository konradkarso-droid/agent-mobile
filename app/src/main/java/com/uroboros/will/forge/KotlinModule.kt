package com.uroboros.will.forge

/** Только объявления локального плана. У модели и у текста задания нет
 * доступа к именам файлов, пакету и списку зависимостей компилятора. */
internal sealed interface FunctionParts : FunctionPlan {
    val entry: String
    val helpers: List<String>
    override val code get() = entry + helpers.joinToString("") { "\n\nprivate $it" }
}

internal class KotlinModule private constructor(
    private val plan: FunctionParts, fileCount: Int, explain: Boolean
) : FunctionPlan {
    override val count = plan.count
    private fun file(functions: List<String>) = HEADER +
        functions.joinToString("\n\n") { "internal $it" }

    // Сохраняем старое расположение двух и трёх файлов. В более крупных
    // модулях части делятся по границам функций без перестановки шагов.
    private val otherFiles = buildList {
        when (fileCount) {
            2 -> add("Steps.kt" to file(plan.helpers))
            3 -> {
                add("Start.kt" to file(plan.helpers.take(1)))
                add("Steps.kt" to file(plan.helpers.drop(1)))
            }
            else -> {
                val groups = fileCount - 1
                repeat(groups) { i ->
                    val first = i * count / groups
                    val end = (i + 1) * count / groups
                    add("Steps${i + 1}.kt" to file(plan.helpers.subList(first, end)))
                }
            }
        }
    }
    val dependencies = otherFiles.map { it.second }

    // Объявления независимы. Вызовы находятся только в Transform.kt.
    // Это граф из двух уровней. Смена тела затрагивает группу и общий вход.
    val groups = if (fileCount > MAX_FILES) dependencies.chunked(MAX_FILES - 1) else emptyList()
    private fun fitsPlan(entry: String) = if (groups.isEmpty()) fitsBundle(entry, dependencies)
        else groups.all { fitsBundle(entry, it) }

    // В исходник попадают лишь известная форма расчёта и номера его узлов.
    // Комментарий входит в проверяемый текст до компиляции и в отпечаток ZIP.
    private val note = if (!explain) "" else {
        val shared = (plan as? FunctionGraph)?.order?.flatMap { it.inputs }
            ?.groupingBy { it }?.eachCount()?.entries?.firstOrNull { it.value > 1 }?.key
        val why = when {
            plan is FunctionGraph && plan.order.count { it is FunctionGraph.Merge } > 1 ->
                "Ветви используют вход n или результат указанного шага. Каждое слияние вычисляется один раз."
            shared != null -> {
                val value = if (shared == 0) "входное число n" else "значение v$shared"
                "Обе ветви получают $value. Каждая вычисляется независимо от результата другой."
            }
            plan.helpers.any { "coerceIn(" in it } ->
                "Обе границы входят в диапазон. Значение за его пределами заменяется ближайшей границей."
            else -> "Каждый шаг получает результат предыдущего. Порядок действий задаёт transform."
        }
        "/** $why\n * При переполнении Int значение переходит через границу диапазона. */\n"
    }.takeIf { comment ->
        fitsPlan(HEADER + comment + plan.entry)
    }.orEmpty()
    override val code = HEADER + note + plan.entry
    val files = listOf("Transform.kt" to code) + otherFiles
    override val description = plan.description + ". Модуль · " + files.joinToString { it.first }

    init {
        require(count >= 2 && count == plan.helpers.size)
        require(fitsPlan(code)) { SIZE_MESSAGE }
    }

    override fun check(source: String, spec: TaskExamples, hidden: Boolean): TaskExamples.Result? {
        if (source != code || spec !is IntExamples.Spec) return null
        // Восстанавливаем проверяемые объявления именно из частей модуля.
        val joined = source.removePrefix(HEADER + note) + dependencies.joinToString("") { part ->
            part.removePrefix(HEADER).split("\n\n").joinToString("") { "\n\nprivate " + it.removePrefix("internal ") }
        }
        return plan.check(joined, spec, hidden)
    }

    companion object {
        // На один вызов Termux исходники передаются в Base64. Ограничиваем и
        // каждый аргумент, и всю посылку до кодирования. В модель части не идут.
        const val MAX_FILES = 16
        // До трёх групп и одного общего входа. Ограничение относится только
        // к локальному плану. Для присланных исходников размеры не меняются.
        val maxGeneratedFiles get() = minOf(IntChain.limit + 1, 1 + 3 * (MAX_FILES - 1))
        val receipt = Regex("[0-9a-f]{64}:[0-9a-f]{64}")
        const val PART_BYTES = 8192
        const val TOTAL_BYTES = 64 * 1024
        const val SIZE_MESSAGE = "Для совместной сборки допустимо до 16 файлов и 64 КиБ исходников."

        fun fitsBundle(entry: String, parts: List<String>): Boolean {
            if (parts.size >= MAX_FILES || entry.length > ForgeRun.MAX_DRAFT_BYTES || entry.isBlank()) return false
            var total = entry.toByteArray().size
            if (total > ForgeRun.MAX_DRAFT_BYTES) return false
            for (part in parts) {
                if (part.length > PART_BYTES || part.isBlank()) return false
                val size = part.toByteArray().size
                total += size
                if (size > PART_BYTES || total > TOTAL_BYTES) return false
            }
            return true
        }

        const val HEADER = "package forge.generated\n\n"
        const val LIMIT = "Для модуля опиши несколько действий над целым числом или две ветки с общим результатом."
        private val subject = Regex("""^(?:мне )?(?:напиши|собери|создай|сделай|построй|реализуй|нужен|хочу) (?:мне )?(?:kotlin )?модуль(?: kotlin)?,? (?:который |чтобы )?""")
        private val layout = Regex("""(?<!\p{L})в (двух|трёх|трех|четырёх|четырех|пяти|нескольких|[0-9]+) файлах(?!\p{L})""")
        private val suffix = Regex("""[.,]? (?:раздели|разбей|разнеси) (?:код |её |ее )?на (два|три|четыре|пять|несколько|[0-9]+) файл(?:а|ов)\.?$""")
        private val spaces = Regex("""\s+""")
        private fun fold(text: String) = text.trim().lowercase().replace(spaces, " ")

        fun directRequest(text: String) = subject.containsMatchIn(fold(text))

        fun requested(goal: String): Boolean {
            val text = fold(goal)
            return subject.containsMatchIn(text) || layout.containsMatchIn(text) || suffix.containsMatchIn(text)
        }

        fun calculation(text: String) = fold(text).replace(suffix, "").replace(layout, "")
            .replace(" ,", ",").replace(spaces, " ").trim().replace(subject, "")

        fun examples(goal: String): FirstDraft.Preset? {
            val action = calculation(goal)
            return FunctionGraph.parse(action)?.examples() ?: IntChain.parse(action)?.examples()
                ?: IntChain.longExamples(action)
        }

        fun from(goal: String, explain: Boolean = true, compact: Boolean = false): KotlinModule? {
            if (!requested(goal)) return null
            val text = fold(goal)
            val action = calculation(text)
            val requested = layout.find(text)?.groupValues?.get(1) ?: suffix.find(text)?.groupValues?.get(1)
            val explicit = when (requested) {
                "двух", "два" -> 2
                "трёх", "трех", "три" -> 3
                "четырёх", "четырех", "четыре" -> 4
                "пяти", "пять" -> 5
                null, "несколько", "нескольких" -> null
                else -> requested.toIntOrNull() ?: return null
            }
            if (explicit != null && explicit !in 2..maxGeneratedFiles) return null
            val plan = FunctionGraph.parse(action) ?: StagePlan.module(action, (explicit ?: 3) - 1) ?: return null
            val files = explicit ?: if (compact || plan.count <= 4) 3 else minOf(MAX_FILES, plan.count + 1)
            if (files > plan.count + 1) return null
            return KotlinModule(plan, files, explain)
        }
    }
}
