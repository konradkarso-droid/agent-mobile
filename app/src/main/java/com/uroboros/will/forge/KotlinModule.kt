package com.uroboros.will.forge

/** Только объявления локального плана. У модели и у текста задания нет
 * доступа к именам файлов, пакету и списку зависимостей компилятора. */
internal sealed interface FunctionParts : FunctionPlan {
    val entry: String
    val helpers: List<String>
    override val code get() = entry + helpers.joinToString("") { "\n\nprivate $it" }
}

internal class KotlinModule private constructor(
    private val plan: FunctionParts, twoFiles: Boolean, explain: Boolean
) : FunctionPlan {
    override val count = plan.count
    private fun file(functions: List<String>) = HEADER +
        functions.joinToString("\n\n") { "internal $it" }

    // В Termux можно передать до двух зависимостей. Отделяем общий
    // первый шаг от остальных, сохраняя исходный порядок функций.
    private val otherFiles = buildList {
        if (twoFiles) add("Steps.kt" to file(plan.helpers))
        else {
            add("Start.kt" to file(plan.helpers.take(1)))
            add("Steps.kt" to file(plan.helpers.drop(1)))
        }
    }
    val dependencies = otherFiles.map { it.second }
    private val otherBytes = dependencies.sumOf { it.toByteArray().size }

    // В исходник попадают лишь известная форма расчёта и номера его узлов.
    // Комментарий входит в проверяемый текст до компиляции и в отпечаток ZIP.
    private val note = if (!explain) "" else {
        val shared = (plan as? FunctionGraph)?.order?.flatMap { it.inputs }
            ?.groupingBy { it }?.eachCount()?.entries?.firstOrNull { it.value > 1 }?.key
        val why = when {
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
        (HEADER + comment + plan.entry).toByteArray().size + otherBytes <= ForgeRun.MAX_DRAFT_BYTES
    }.orEmpty()
    override val code = HEADER + note + plan.entry
    val files = listOf("Transform.kt" to code) + otherFiles
    override val description = plan.description + ". Модуль · " + files.joinToString { it.first }

    init {
        require(count >= 2 && count == plan.helpers.size)
        require(code.toByteArray().size + otherBytes <= ForgeRun.MAX_DRAFT_BYTES) {
            "Весь модуль должен помещаться в бюджет одного черновика"
        }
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
        const val HEADER = "package forge.generated\n\n"
        const val LIMIT = "Для модуля опиши несколько действий над целым числом или две ветки с общим результатом."
        private val subject = Regex("""^(?:мне )?(?:напиши|собери|создай|сделай|построй|реализуй|нужен|хочу) (?:мне )?(?:kotlin )?модуль(?: kotlin)?,? (?:который |чтобы )?""")
        private val layout = Regex("""(?<!\p{L})в (двух|2|трёх|трех|3|нескольких) файлах(?!\p{L})""")
        private val suffix = Regex("""[.,]? (?:раздели|разбей|разнеси) (?:код |её |ее )?на (два|три|несколько) файл(?:а|ов)\.?$""")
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

        fun from(goal: String, explain: Boolean = true): KotlinModule? {
            if (!requested(goal)) return null
            val text = fold(goal)
            val action = calculation(text)
            val plan = FunctionGraph.parse(action) ?: StagePlan.module(action) ?: return null
            val two = layout.find(text)?.groupValues?.get(1) in setOf("двух", "2") ||
                suffix.find(text)?.groupValues?.get(1) == "два"
            return KotlinModule(plan, two, explain)
        }
    }
}
