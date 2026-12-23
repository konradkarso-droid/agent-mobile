package com.uroboros.project

import com.uroboros.util.FragmentContracts

/**
 * Прогноз делается только на вопрос об изменении. Цель сверки — непосредственно
 * наблюдаемое изменение файлов между снимками, а не утверждение о причине.
 * При пропущенных сборках в дельте будут и посторонние правки. Из этого сигнала
 * нельзя автоматически добавлять вызовы, менять код или объявлять тест пройденным.
 */
object ProjectStudy {
    data class Forecast(val project: String, val revision: String, val symbol: String,
                        val path: String, val digest: String, val expected: Set<String>,
                        val baseline: Map<String, String>, val limited: Boolean)
    data class Review(val from: String, val to: String, val hit: Set<String>,
                      val unchanged: Set<String>, val outside: Set<String>)
    data class Answer(val text: String, val forecast: Forecast? = null, val review: Review? = null)
    private val prediction = Regex("(?i)затрон|влия|если .*измен|последств|прогноз|проверить при")

    /**
     * Навигация по типам. Не запуск задачи. Не доказывает назначение, наличие
     * нужного значения или отсутствие эффектов. Объявленные пробные бюджеты
     * действуют на поиск после загрузки паспортов, не на чтение gzip.
     */
    fun route(index: FragmentContracts.Index, query: ProjectGraph.Route): String {
        val plan = index.plan(query.to, setOf(query.from), maxSteps = 4,
            maxInspections = 256, requireInput = true)
        return buildString {
            appendLine("Поиск по типам · ${query.from} → ${query.to} · " + index.compiler.substringAfter('@').take(12))
            appendLine("Паспортов ${index.size}, просмотрено кандидатов ${plan.inspected}.")
            when (plan.status) {
                FragmentContracts.PlanStatus.PRESENT -> appendLine("Тип уже дан. Нужное преобразование по типам не определить.")
                FragmentContracts.PlanStatus.LIMIT -> appendLine("Достигнут предел поиска. Возможность пути остаётся открытой.")
                FragmentContracts.PlanStatus.NO_CANDIDATE -> appendLine("В доступных паспортах подходящей цепочки не найдено.")
                FragmentContracts.PlanStatus.CANDIDATE -> {
                    appendLine("Возможная цепочка по записи типов")
                    plan.steps.forEachIndexed { i,c ->
                        val receiver = c.receiver?.let { "$it." }.orEmpty()
                        val args = c.parameters.joinToString { it.name + ": " + it.type + if (it.default) " = …" else "" }
                        appendLine("${i+1}. $receiver${c.name}($args) → ${c.output} · " +
                            c.path.substringAfterLast('/') + ", позиция ${c.start}")
                    }
                }
            }
            append("Только функции верхнего уровня с явным выходом. Назначение, значения и побочные эффекты требуют проверки. Код не запускался.")
        }
    }

    fun assess(old: Forecast, graph: ProjectGraph): Review? {
        require(old.project == graph.project) { "Другая библиотека проекта" }
        if (old.revision == graph.revision) return null
        val root = graph.find(old.symbol).singleOrNull() ?: return null
        if (root.node.partial || root.file.errors.isNotEmpty() || root.file.path != old.path ||
            root.node.digest == old.digest) return null
        val now = graph.files.associate { it.path to it.hash }
        val changed = (old.baseline.keys + now.keys).filterTo(mutableSetOf()) {
            it != old.path && old.baseline[it] != now[it]
        }
        return Review(old.revision, graph.revision, changed.intersect(old.expected),
            old.expected - changed, changed - old.expected)
    }

    private fun samples(items: Collection<String>) =
        items.take(4).joinToString { it.substringAfterLast('/') }.ifEmpty { "нет" }

    internal data class TestChange(val identity: String, val detail: String)

    /** Ищем два пути до одного узла. Отсутствие прямого вызова само по себе
     * ничего не доказывает. Сохраняем тест и предлагаем проверить его границу. */
    internal fun testChange(graph: ProjectGraph, owner: String, helper: String): TestChange? {
        val target = graph.find("$owner.$helper").singleOrNull() ?: return null
        if (target.file.test || target.node.partial || target.file.errors.isNotEmpty()) return null
        val impact = graph.impact(target, depth = 1)
        if (impact.limited || impact.uncertain != 0) return null
        val app = impact.steps.firstOrNull {
            !it.origin.file.test && it.origin.file != target.file && it.site.qualifier == owner &&
                it.origin.file.errors.isEmpty() && !it.origin.node.partial
        } ?: return null
        val via = impact.steps.filter { it.origin.file == target.file }.map { it.origin.id }.toSet()
        if (via.isEmpty()) return null
        val test = graph.reviewConnections().pending.singleOrNull { link ->
            link.candidate.id in via && link.candidate.node.owner == owner &&
                impact.steps.none { it.origin.id == link.origin.id }
        } ?: return null
        val id = listOf(graph.project, test.candidate.node.symbol, test.candidate.node.digest,
            test.origin.node.digest, target.node.digest, app.origin.node.symbol, app.origin.node.digest).joinToString("/")
        fun at(link: ProjectGraph.Link) = link.origin.file.path.substringAfterLast('/') + ":" + link.site.line
        val detail = "Предлагаю дополнить тест ${at(test)}. По графу сборки ${graph.revision.take(12)} " +
            "он идёт через ${test.candidate.node.symbol}, а ${app.origin.node.symbol} (${at(app)}) " +
            "вызывает ${target.node.symbol} напрямую. Стоит проверить рабочий путь на том же входе. "
        return TestChange(id, detail)
    }

    private fun review(graph: ProjectGraph): String = buildString {
        val result = graph.reviewConnections()
        appendLine("Проверил связи по снимку собственного кода. Код не запускал.")
        appendLine("Нашёл прямой вызов из теста у ${result.checked} функций. " +
            "Пропустил имён из-за неоднозначности, неполного разбора или лимита — ${result.skipped}.")
        appendLine("Функций без видимого прямого вызова из приложения — ${result.pending.size}. " +
            "Отдельно отложил ${result.referenced} имён со ссылками через ::.")
        for (link in result.pending.distinctBy { it.candidate.file.path }.take(3)) {
            appendLine("• ${link.candidate.title} ← ${link.origin.file.path.substringAfterLast('/')}, строка ${link.site.line}")
        }
        append("Граф может пропустить обработчик или внешний вызов. " +
            "Чтобы подтвердить разрыв, нужно проверить путь из приложения.")
    }

    fun answer(graph: ProjectGraph, question: String, old: Forecast? = null,
               history: List<Set<String>> = emptyList()): Answer {
        val symbols = requireNotNull(ProjectGraph.question(question))
        val meter = graph.summary()
        if (symbols.isEmpty() && ProjectGraph.selfRequest(question))
            return Answer("$meter\n" + review(graph))
        if (symbols.isEmpty()) return Answer(meter +
            "\nСпросите, кто вызывает ForgeTask.start, или где в твоём коде зеркало сверяет прогноз.")
        val found = symbols.map { name ->
            val rows = graph.find(name)
            if (rows.size != 1) return Answer("$meter\n$name: " + if (rows.isEmpty())
                "в снимке не найдено. Проверьте имя и охват." else
                "несколько объявлений (${rows.size}), выбор не сделан. " + rows.take(4).joinToString { it.title })
            rows.single()
        }
        val root = found.first()
        val impact = graph.impact(root)
        val info = graph.describe(root, impact)
        if (found.size == 2) {
            val other = found.last()
            val similarity = graph.compare(root, other)
            fun match(value: Boolean?) = when (value) { null -> "не хватает данных"; true -> "совпадают"; false -> "различаются" }
            return Answer(buildString {
                appendLine(meter)
                appendLine("Формы тел: " + match(similarity.sameShape))
                appendLine("Явные типы входа и выхода: " + match(similarity.sameContract))
                appendLine("Контекст роли: общие вызывающие файлы — " + samples(similarity.sharedConsumers) +
                    ", общие имена вызовов — " + samples(similarity.sharedCalls))
                appendLine("Эквивалентность поведения не установлена.")
                appendLine(info)
                append(graph.describe(other, graph.impact(other)))
            })
        }
        if (old != null) require(old.symbol == symbols.single())
        val review = old?.let { assess(it, graph) }
        val prior = (history + listOfNotNull(review?.hit)).flatten().groupingBy { it }.eachCount()
        val expected = impact.steps.map { it.origin.file.path }.distinct().filter { it != root.file.path }
            .sortedByDescending { prior[it] ?: 0 }.toSet()
        val requested = prediction.containsMatchIn(question.lowercase()) && symbols.single() in question
        val usable = root.file.errors.isEmpty() && !root.node.partial && !root.file.test
        val forecast = if (requested && usable && (old == null || review != null)) {
            Forecast(graph.project, graph.revision, symbols.single(), root.file.path, root.node.digest,
                expected, graph.files.associate { it.path to it.hash }, impact.limited)
        } else null
        return Answer(buildString {
            appendLine(meter)
            append(info)
            if (review != null) {
                append("\nСверка с " + review.from.take(10) + " при изменении функции: " +
                    "совпало ${review.hit.size}, без изменений ${review.unchanged.size}, вне прогноза ${review.outside.size}.")
                append("\nВне прогноза: " + samples(review.outside) + ". Совместная правка не доказывает причину.")
                if (old.limited) append(" Прежний обход ограничен.")
            } else if (old != null) append("\nПредыдущий прогноз сохранён. Нет сопоставимой смены функции.")
            if (requested && !usable) append("\nПрогноз не записан: тестовый файл или частичный разбор.")
            if (forecast != null) {
                val shown = ProjectContext(listOf(impact)).select(expected.toList(), 4, prior.keys,
                    review?.outside.orEmpty())
                append("\nПрогноз затронутых файлов: " + samples(shown) + " (всего ${expected.size}).")
                if (shown.firstOrNull() in prior.keys) append(" Сначала показаны ранее совпадавшие соседи.")
            }
        }, forecast, review)
    }
}
