package com.uroboros.initiative

import com.uroboros.memory.RiskTrigger
import com.uroboros.memory.dream.Gaps
import com.uroboros.memory.dream.Mirror
import com.uroboros.memory.dream.MirrorVariant

/**
 * Две проверяемые задачи на один допуск владельца. Сначала качество самого
 * критерия, затем один вопрос из ленты. Пределы объявлены, не подобраны.
 * Отчёт не меняет ни исходные прогнозы, ни память фактов.
 */
internal object LocalStudy {
    const val TERM = 24 * 60 * 60_000L
    const val VARIANTS = 128
    const val TURNS = 96
    const val PAGES = 6
    const val CHARS = 6000

    enum class Step { MIRROR, GAP, DREAM }

    fun next(start: Long, now: Long, mirrorDone: Boolean, gapDone: Boolean, dreamDue: Boolean = false): Step? = when {
        start <= 0 || now < start || now - start >= TERM -> null
        !mirrorDone -> Step.MIRROR
        !gapDone -> Step.GAP
        dreamDue -> Step.DREAM
        else -> null
    }

    data class Score(val closed: Int, val impossible: Int, val hits: Int, val inconsistent: Int,
                     val replyEvents: Int = hits) {
        fun report(): String = buildString {
            appendLine("Мог ли каждый прогноз Зеркала сбыться по правилу проверки?")
            if (closed == 0) {
                append("Нет завершённых проверок. Вывода нет.")
                return@buildString
            }
            appendLine("Завершено $closed. Совпадений $hits. Повтор собственного текста не прошли $impossible.")
            if (hits > 0) appendLine("Разных моментов ответа с совпадением $replyEvents. " +
                "Совпадения из одной реплики учитываю вместе.")
            when {
                inconsistent > 0 -> append("Есть расхождения с сохранённым итогом ($inconsistent). Проверьте версию правила.")
                impossible > 0 -> append("Для части вариантов не хватает новых основ даже при дословном повторе. " +
                    "Стоит проверять их до ожидания ответа. Число реальных совпадений от этого не вырастет.")
                else -> append("Для каждого варианта дословный повтор проходит. Это не гарантирует совпадения с ответом.")
            }
        }
    }

    /** Пересечение основ с любой репликой не больше пересечения с самим собой.
     * Незакрытое окно не считается промахом. Прошлое решение хранится отдельно. */
    fun mirror(rows: List<MirrorVariant>): Score {
        var closed = 0
        var impossible = 0
        var hits = 0
        val events = mutableSetOf<Long>()
        var inconsistent = 0
        for (row in rows.take(VARIANTS)) {
            val hit = row.fulfilledAt != null
            if (!hit && row.repliesSeen < Mirror.CHECK_WINDOW) continue
            closed++
            row.fulfilledAt?.let { hits++; events.add(it) }
            val replay = Mirror.check(row.text, Mirror.splitStems(row.excludedStems), 0, row.text)
            if (replay?.fulfilledWords == null) {
                impossible++
                if (hit) inconsistent++
            }
        }
        return Score(closed, impossible, hits, inconsistent, events.size)
    }

    data class Topic(val question: String, val subject: Set<String>, val terms: List<String>)
    data class Page(val url: String, val body: String)
    data class Match(val url: String, val quote: String)

    /** Только экран. Берём общий предмет вопроса и фразы незнания, без личного
     * пробела, повторного вопроса и уже полученного пояснения. */
    fun topic(turns: List<Gaps.Turn>, forbidden: (String) -> Boolean): Topic? {
        val recent = turns.takeLast(TURNS)
        val gaps = Gaps.of(recent)
        for (gap in gaps.asReversed()) {
            if (gap.state != Gaps.State.OPEN || gap.aboutOwner || gap.subject.isEmpty()) continue
            if (gap.question.length > 300 || forbidden(gap.question)) continue
            val words = RiskTrigger.significantWords(gap.question)
            val terms = gap.subject.mapNotNull { words[it]?.firstOrNull() }
            if (terms.size != gap.subject.size || terms.size > 6) continue
            return Topic(gap.question, gap.subject, terms)
        }
        return null
    }

    /** Гипотеза узкая — на разных сайтах есть фрагменты со всеми основами
     * предмета. Не доказывает верность утверждения или независимость сайтов. */
    fun matches(topic: Topic, pages: List<Page>): List<Match> {
        val result = mutableListOf<Match>()
        val hosts = mutableSetOf<String>()
        val quotes = mutableSetOf<String>()
        for (page in pages.take(PAGES)) {
            val uri = runCatching { java.net.URI(page.url) }.getOrNull() ?: continue
            if (uri.scheme !in setOf("https", "http") || uri.userInfo != null) continue
            val host = uri.host?.lowercase()?.removePrefix("www.") ?: continue
            if (host in hosts) continue
            val quote = page.body.take(CHARS).splitToSequence(Regex("[.!?\\n]+"))
                .map { it.trim().replace(Regex("\\s+"), " ") }
                .firstOrNull { it.length in 12..350 && it.lowercase() !in quotes &&
                    RiskTrigger.significantStems(it).containsAll(topic.subject) } ?: continue
            hosts.add(host)
            quotes.add(quote.lowercase())
            result.add(Match(page.url.take(450), quote))
            if (result.size == 2) break
        }
        return result
    }

    fun report(topic: Topic, matches: List<Match>): String = buildString {
        appendLine("Вопрос из разговора · ${topic.question}")
        appendLine("Есть ли на двух сайтах в местном индексе разные выдержки по теме?")
        append(when (matches.size) {
            0 -> "В просмотренной выборке подходящих фрагментов нет."
            1 -> "Есть одна выдержка. Второй опоры пока нет."
            else -> "Нашлись два фрагмента с совпадением по словам. Смысл и источник требуют сверки."
        })
        for (match in matches) append("\n\n${match.url}\n«${match.quote}»")
        append("\nПробел остаётся открытым.")
    }
}
