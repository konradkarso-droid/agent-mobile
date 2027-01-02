package com.uroboros.will.forge

import com.uroboros.will.forge.ForkReview.Mode
import com.uroboros.will.forge.ForkReview.Result

/** Разбираем просьбу целиком. Неизвестный хвост может менять условия задачи.
 * Чужой текст видят только ограниченные разборщики выражений. */
internal object ForkRequest {
    private val request = Regex(
        """(?:кузница,? )?(разбери (?:функцию|код)|восстанови (?:исходник функции|функцию дословно|""" +
            """поведение функции|функционал функции|функцию)|(?:создай|сделай|напиши) функцию|кузница(?=[:,]? (?:прибавь|добавь) ))[.,:]? (.*)""",
        RegexOption.IGNORE_CASE)
    private const val options = "варианты: "
    private const val number = """-?(?:0|[1-9][0-9]{0,2})"""
    private val goal = Regex(
        """(?:которая |должна )?(?:прибавь|прибавить|прибавляет|добавь|добавить) ($number) """ +
            """(?:в|за) (?:два|2) шага(,? поровну)?(?:,? сначала (?:прибавь |прибавить )?($number))?""")
    private val split = Regex("""($number) *\+ *($number)""")
    private val two = Regex("""(?:в|за) (?:два|2) шага\b""")

    private fun read(text: String) = if (text.length in 1..1600)
        request.matchEntire(text.trim()) else null

    private fun mode(lead: String) = when (lead.lowercase()) {
        "разбери функцию", "разбери код" -> Mode.ANALYSE
        "восстанови исходник функции", "восстанови функцию дословно" -> Mode.ORIGINAL
        "восстанови поведение функции", "восстанови функционал функции" -> Mode.BEHAVIOUR
        "восстанови функцию" -> Mode.UNKNOWN
        else -> Mode.CREATE
    }

    /** Не перехватываем обсуждение кода и другие типы заказов. */
    fun requested(text: String): Boolean {
        val (_, lead, body) = read(text)?.groupValues ?: return false
        return body.startsWith(options, ignoreCase = true) || two.containsMatchIn(body.lowercase()) ||
            mode(lead) == Mode.ANALYSE && body.startsWith("fun ")
    }

    private fun chain(text: String): IntChain? {
        val (a, b) = split.matchEntire(text)?.destructured ?: return null
        return ForkReview.sum(a.toInt(), b.toInt())
    }

    private fun choices(text: String): List<StepPreference.Choice>? {
        val rows = text.split(", ", limit = 13)
        if (rows.size !in StepPreference.size) return null
        return rows.map { row ->
            val left = chain(row.substringBefore(" вместо ")) ?: return null
            val right = chain(row.substringAfter(" вместо ", "")) ?: return null
            StepPreference.Choice(left, right)
        }
    }

    // В свободном разборе выводим только различающий вход. Для ответа
    // нужен повтор с дополненными примерами. Заказ и допуск не создаются.
    private fun inspectExamples(code: String): Result {
        val spec = TaskExamples.parse(code) as? StringExamples.Spec
            ?: return Result("Не смог разобрать примеры строк. Код не запускал.")
        val function = spec.goal.removeSuffix(".")
        val original = StringExamples.parse(function)
            ?: return Result("Не смог разобрать выражение String. Код не запускал.")
        if (spec.count < 2) return Result("Для сравнения нужны два открытых примера.")
        if (spec.examples.all { original(it.input) == it.expected })
            return Result("Исходное выражение уже подходит под открытые примеры. Код не запускал.")
        val review = StringExamples.review(function, spec.examples, spec.controls.mapTo(hashSetOf()) { it.input })
        val note = when {
            review.question != null -> "Подходящих правок — ${review.choices}. Они дают разные ответы для «${review.question}». " +
                "Повтори разбор, добавив ожидаемый результат для этой строки."
            review.draft != null -> "Под открытые примеры подходит одна из проверенных правок."
            review.choices > 1 -> "Несколько правок. Не нашёл входа, различающего их все."
            else -> "Не нашёл подходящей одиночной правки."
        }
        return Result("Разбор без запуска. $note")
    }

    private fun inspect(code: String): Result {
        if (TaskExamples.marked(code)) return inspectExamples(code)
        SequenceReview.text(code)?.let { return Result(it) }
        val eval = IntExamples.operation(code)
        val observations = listOf(-1, 0, 1).map { x ->
            val output = eval?.invoke(x) ?: return Result("Не смог разобрать выражение Int или String. Код не запускал.")
            "$x → $output"
        }
        return Result("Разбор выражения без запуска. " + observations.joinToString(", ") +
            ". По трём примерам замысел автора неизвестен.")
    }

    fun review(text: String, selected: Boolean = false): Result? {
        val (_, lead, body) = read(text)?.groupValues ?: return null
        val mode = mode(lead)
        if (mode == Mode.ANALYSE && body.startsWith("fun ")) return inspect(body)
        val raw = body.lowercase().trimEnd('.', '!').replace('−', '-')
        if (raw.startsWith(options)) {
            val pair = raw.removePrefix(options).split(" или ", limit = 3)
            if (pair.size != 2) return Result("Укажи два варианта через «или».")
            val (left, right) = pair.map { variant ->
                IntChain.parse(variant) ?: return Result("Нужны два полных варианта по 2–4 действия над Int без дополнительных условий.")
            }
            return ForkReview.chains(mode, left, right, selected)
        }
        if (!two.containsMatchIn(raw)) return null
        val before = raw.substringBefore(". прежний выбор: ")
        val history = if (before == raw) emptyList() else choices(raw.substringAfter(". прежний выбор: "))
            ?: return Result("Укажи от 3 до 12 прошлых выборов парами «4+8 вместо 5+7» через запятую.")
        val task = before.substringBefore(". варианты: ")
        val match = goal.matchEntire(task)
            ?: return Result("Не разобрал все условия. Укажи сумму за два шага и при необходимости первое слагаемое.")
        val amount = match.groupValues[1].toInt()
        val equal = match.groupValues[2].isNotEmpty()
        val first = match.groupValues[3].toIntOrNull()
        val options = if (task != before) {
            val pair = before.substringAfter(". варианты: ").split(" или ", limit = 3)
            if (pair.size != 2) return Result("Укажи два варианта через «или».")
            pair.map { chain(it) ?: return Result("Для каждого варианта нужны два слагаемых.") }
        } else {
            // Два пробных разложения. Они не ограничивают поиск при заданном первом шаге.
            listOf(amount / 2, amount / 3).mapNotNull { ForkReview.sum(it, amount - it) }.distinctBy { it.steps }
        }
        return ForkReview.decide(ForkReview.Goal(mode, amount, first, equal), options, history, selected)
    }
}
