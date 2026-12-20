package com.uroboros.project

/**
 * Проверяем узкий прогноз — встречается ли рядом с вызовом такой же
 * assert в тестах открытой папки. Наличие проверки ничего не говорит
 * о её результате. Порядок подбора не зависит от тестов целевого проекта.
 */
internal object TestAnalogy {
    private val assertions = setOf("assertEquals", "assertNotEquals", "assertTrue", "assertFalse",
        "assertNull", "assertNotNull", "assertThrows", "assertFailsWith", "assertArrayEquals")

    data class Evidence(val path: String, val line: Int, val name: String, val fileHash: String, val digest: String)
    data class Forecast(val source: String, val revision: String, val path: String, val symbol: String,
                        val line: Int, val test: Evidence, val calls: List<String>, val examples: Set<String>)
    enum class Outcome { FOUND, OTHER, UNKNOWN }
    data class Alternative(val guess: Forecast, val origin: String, val symbol: String, val check: Evidence)
    data class Result(val guess: Forecast, val outcome: Outcome, val actual: Evidence?,
                      val prior: Alternative?, val repeated: Evidence?) {
        fun report() = buildString {
            appendLine("Аналог в ${guess.source} · ${guess.revision.take(12)}")
            appendLine("${guess.symbol} · ${guess.path}:${guess.line}")
            appendLine("Совпали форма тела, явные типы и вызовы · ${guess.calls.joinToString()}")
            appendLine("Пример · ${guess.test.path}:${guess.test.line}")
            appendLine("Прогноз · рядом с вызовом в тестах вашей папки есть ${guess.test.name}.")
            if (prior != null) {
                appendLine("В этой папке у ${prior.symbol} была другая проверка · ${prior.check.name} " +
                    "в ${prior.check.path}:${prior.check.line}. Проверяю и её.")
            }
            when (outcome) {
                Outcome.UNKNOWN -> appendLine("Нет отдельной однозначной проверки в снимке. Исход неизвестен.")
                Outcome.FOUND -> appendLine("Совпало · ${actual!!.name} в ${actual.path}:${actual.line}")
                Outcome.OTHER -> appendLine("Нашлась другая проверка · ${actual!!.name} в ${actual.path}:${actual.line}. Прогноз не подтверждён.")
            }
            if (prior != null) {
                if (repeated == null) appendLine("Отдельной опоры для местного варианта не нашлось.")
                else appendLine("Местный вариант повторился · ${repeated.path}:${repeated.line}.")
            }
            append("Сравнены строки вызовов. Поведение кода не проверялось.")
        }
    }

    fun eligible(a: ProjectGraph.Address): Boolean = with(a.node) {
        !a.file.test && a.file.errors.isEmpty() && !partial && !shape.isNullOrBlank() &&
            !output.isNullOrBlank() && "?" !in inputs && calls.isNotEmpty()
    }

    private fun checks(graph: ProjectGraph, a: ProjectGraph.Address): List<Evidence> {
        val impact = graph.impact(a, depth = 1)
        if (impact.limited) return emptyList()
        return impact.steps.mapNotNull { link ->
            val test = link.origin
            if (!test.file.test || test.node.partial || test.file.errors.isNotEmpty()) return@mapNotNull null
            val line = link.site.line
            val sites = test.node.calls.filter { it.line == line }
            // На строке только проверка и один вызов. Даже это не доказывает
            // вложенность или принадлежность assert конкретной библиотеке.
            if (sites.size != 2 || link.site.name in assertions) return@mapNotNull null
            val assertion = sites.singleOrNull { it.name in assertions } ?: return@mapNotNull null
            Evidence(test.file.path, line, assertion.name, test.file.hash, test.node.digest)
        }.distinct()
    }

    /** Один кандидат с отличным текстом. Дубликат функции не даёт нового опыта.
     * При нескольких кандидатах не выбираем по результату будущей проверки. */
    fun forecast(source: ProjectGraph, target: ProjectGraph.Address, guard: () -> Unit): Forecast? {
        if (!eligible(target)) return null
        val b = target.node
        val calls = b.calls.map { it.name }
        var candidate: ProjectGraph.Address? = null
        // Объявленный шаг проверки допуска при обходе уже прочитанного ресурса.
        for ((index, file) in source.files.withIndex()) {
            if (index % 32 == 0) guard()
            if (file.test || file.errors.isNotEmpty() || file.hash == target.file.hash) continue
            for (node in file.functions) {
                if (node.partial || node.shape != b.shape || node.digest == b.digest ||
                    node.inputs != b.inputs || node.receiver != b.receiver || node.output != b.output ||
                    node.calls.map { it.name } != calls) continue
                if (candidate != null) return null
                candidate = ProjectGraph.Address(file, node)
            }
        }
        val a = candidate ?: return null
        guard()
        val examples = checks(source, a)
        if (examples.map { it.name }.distinct().size != 1) return null
        val example = examples.minWith(compareBy<Evidence> { it.path }.thenBy { it.line })
        return Forecast(source.project, source.revision, a.file.path, a.node.symbol, a.node.line,
            example, calls.distinct().take(4), examples.map { it.digest }.toSet())
    }

    fun verify(guess: Forecast, graph: ProjectGraph, target: ProjectGraph.Address, prior: Alternative?): Result {
        require(graph.project != guess.source)
        val alternative = prior?.takeIf { it.guess == guess && it.origin != target.id }
        val observations = checks(graph, target).filter {
            it.fileHash != guess.test.fileHash && it.digest !in guess.examples
        }
        val same = observations.firstOrNull { it.name == guess.test.name }
        val repeated = alternative?.let { old ->
            observations.firstOrNull { it.name == old.check.name && it.digest != old.check.digest }
        }
        val outcome = when {
            same != null -> Outcome.FOUND
            observations.isEmpty() -> Outcome.UNKNOWN
            else -> Outcome.OTHER
        }
        return Result(guess, outcome, same ?: repeated ?: observations.firstOrNull(), alternative, repeated)
    }
}
