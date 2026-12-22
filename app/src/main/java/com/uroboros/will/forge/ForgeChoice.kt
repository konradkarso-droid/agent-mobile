package com.uroboros.will.forge

/**
 * Отчёт для агента до согласия владельца. Сравниваем только готовые
 * постановки. Время — активная работа, доля успехов — завершение прогона,
 * не вероятность правильного ответа и не приёмка программы.
 */
internal object ForgeChoice {
    data class Candidate(val id: String, val sources: Set<String>, val samples: Boolean,
                         val estimate: ForgeAdmission.Estimate)
    data class Report(val first: String?, val reason: String, val details: Map<String, String>)

    // Бюджет берём только из явно названного свободного времени.
    // Длительность теста, размер файла и относительный срок не подходят.
    private val available = Regex(
        """(?i)(?<![\p{L}\d])(?:у меня есть|у нас есть|в запасе|есть|осталось|осталась)\s+(?:всего\s+)?(\d{1,4})\s*(мин(?:ут[аыу]?)?|сек(?:унд[аыу]?)?|ч(?:ас(?:а|ов)?)?)(?![\p{L}\d])"""
    )
    private val duration = Regex("""\d+\s*(?:мин|сек|ч)""")
    private val word = Regex("""[a-zA-Z_][a-zA-Z_0-9]*""")

    fun budget(text: String): Long? {
        val folded = text.lowercase()
        if (duration.findAll(folded).count() != 1) return null
        val match = available.find(folded) ?: return null
        return match.groupValues[1].toLong() * when (match.groupValues[2].first()) {
            'ч' -> 3_600_000L
            'м' -> 60_000L
            else -> 1_000L
        }
    }

    /** Названный заказ не заменяем даже при нехватке ресурса. */
    fun plan(text: String, estimate: ForgeAdmission.Estimate): String = buildString {
        append(estimate.line)
        val limit = budget(text)
        val ms = estimate.millis
        if (limit != null && ms == null) append("\nПока не могу оценить, хватит ли указанного времени.")
        if (limit != null && ms != null && ms > limit) append("\nПо прогнозу понадобится больше указанного времени.")
        if (estimate.reserveRisk == true) append("\nПредлагаю сначала подключить питание.")
        if (estimate.rate == 0.0) append("\nПредлагаю сначала проверить причину прошлой остановки.")
    }

    fun assess(text: String, candidates: List<Candidate>): Report {
        val limit = budget(text)
        val details = candidates.associate { it.id to it.estimate.line.substringBefore('\n') }
        fun skip(why: String) = Report(null, why, details)
        if (candidates.isEmpty()) return skip("Нет готовых заказов для сравнения.")
        val names = word.findAll(text.replace(".kt", "", ignoreCase = true))
            .map { it.value.lowercase() }.filterNot { it == "kotlin" || it == "termux" }.toSet()
        val relevant = candidates.filter { it.sources.containsAll(names) }
        if (relevant.isEmpty()) return skip("Не удалось однозначно связать запрос с исходниками.")
        if (relevant.map { it.estimate.model }.distinct().size != 1)
            return skip("Во время сравнения сменилась модель.")
        val safe = relevant.filter { it.estimate.reserveRisk != true }
        if (safe.isEmpty()) return skip("По прошлым прогонам есть риск дойти до порога заряда. Лучше подключить питание.")
        val feasible = safe.filter { limit == null || (it.estimate.millis ?: Long.MAX_VALUE) <= limit }
        if (feasible.isEmpty()) return skip("Нет прогноза, который укладывается в указанное время.")
        // Польза для общей проверки — помимо сборки есть сверка примеров.
        // Неизвестную частоту не считаем ни нулём, ни безусловным успехом.
        val viable = feasible.filter { it.estimate.rate != 0.0 }
        if (viable.isEmpty()) return skip("Похожие попытки не завершились успехом. Предлагаю сначала разобрать остановку.")
        val useful = viable.filter { it.samples }.ifEmpty { viable }
        val measured = useful.filter { it.estimate.rate != null }
        val pool = measured.ifEmpty { useful }
        val best = pool.sortedWith(compareByDescending<Candidate> { it.estimate.rate }
            .thenBy { it.estimate.millis ?: Long.MAX_VALUE })
        val pick = best.first()
        val next = best.getOrNull(1)
        if (next != null && pick.estimate.rate == next.estimate.rate &&
            pick.estimate.millis == next.estimate.millis) return skip("Равные варианты. Выбор за вами.")
        val why = buildList {
            if (names.isNotEmpty()) add("совпадают исходники")
            if (pick.samples) add("есть сверка примеров")
            if (safe.size < relevant.size) add("учтён риск разряда")
            if (limit != null) add("по прогнозу хватает времени на работу")
            if (measured.isNotEmpty() && next != null && pick.estimate.rate != next.estimate.rate)
                add("выше доля успешных прогонов")
            if (next != null && pick.estimate.rate == next.estimate.rate)
                add(if (next.estimate.millis == null) "есть прогноз времени" else "меньше времени по прогнозу")
        }
        val reason = why.ifEmpty { listOf(if (measured.isEmpty()) "единственный доступный для сравнения" else "есть опыт проверки") }
        return Report(pick.id, "Предлагаю ${pick.id} · " + reason.joinToString(", "), details)
    }
}
