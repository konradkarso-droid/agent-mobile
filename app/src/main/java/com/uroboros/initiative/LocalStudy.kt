package com.uroboros.initiative

import com.uroboros.memory.RiskTrigger
import com.uroboros.memory.dream.Gaps
import com.uroboros.memory.dream.Mirror
import com.uroboros.memory.dream.MirrorVariant
import com.uroboros.memory.nav.Anchors
import com.uroboros.memory.nav.LemmaDictionary
import com.uroboros.util.TextFold

/**
 * В одном цикле проверяем критерий Зеркала и вопрос из ленты.
 * Третий шаг для новых разрешений описан в DreamStudy.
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
            appendLine("Зеркало · прогнозы твоих следующих реплик")
            if (closed == 0) {
                append("Пока нет завершённых проверок.")
                return@buildString
            }
            appendLine("Проверено вариантов — $closed. Совпадений — $hits.")
            if (hits > 0) appendLine("Разных моментов ответа с совпадением $replyEvents. " +
                "Одна реплика может подойти к нескольким вариантам.")
            appendLine("Ищу в одной из следующих ${Mirror.CHECK_WINDOW} реплик хотя бы ${Mirror.FULFIL_STEMS} новых слова из прогноза. " +
                "Сравниваю основы слов. Приветствия и слова из исходного отрывка пропускаю.")
            if (impossible > 0) appendLine("В $impossible из $closed вариантов не хватало новых слов. " +
                "Даже точный повтор не засчитался бы.")
            if (inconsistent > 0) {
                append("Сохранённые совпадения расходятся с нынешним правилом в $inconsistent случаях. Итоги нужно сверить.")
            } else {
                append("Пригодны для проверки — ${closed - impossible}. Из них не совпало — ${closed - impossible - hits}.")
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

    // Вопрос и признание незнания могут совпасть только по форме просьбы.
    // Отсекаем целые слова, чтобы «точность» не потерялась вместе с «точно».
    private val framing = setOf(
        "точно", "именно", "можешь", "можете", "скажи", "скажите", "сказать", "уточнить", "уточни",
        "такое", "такой", "такая", "такие", "находится", "находятся",
        "знаешь", "знаете", "помнишь", "пожалуйста", "случилось", "произошло", "называется",
    )

    /** Только экран. Берём общий предмет вопроса и фразы незнания, без личного
     * пробела, повторного вопроса и уже полученного пояснения. */
    fun topic(
        turns: List<Gaps.Turn>,
        dictionary: LemmaDictionary? = null,
        forbidden: (String) -> Boolean,
    ): Topic? {
        val recent = turns.takeLast(TURNS)
        val gaps = Gaps.of(recent)
        for (gap in gaps.asReversed()) {
            if (gap.state != Gaps.State.OPEN || gap.aboutOwner || gap.subject.isEmpty()) continue
            if (gap.question.length > 300 || forbidden(gap.question)) continue
            val words = RiskTrigger.significantWords(gap.question)
            val subject = words.filterKeys { it in gap.subject }.mapValues { (_, forms) -> forms - framing }
                .filterValues { it.isNotEmpty() }
            if (subject.size !in 1..6) continue
            // Предмет должен быть общим с признанием незнания. Без словаря
            // оставляем латинские имена и совпадения двух разных основ.
            val shared = subject.values.flatten().mapTo(hashSetOf(), TextFold::fold)
            val anchored = Anchors.of(gap.question, dictionary).any { it.word in shared }
            if (!anchored && (dictionary != null || subject.size < 2)) continue
            return Topic(gap.question, subject.keys, subject.values.map { it.first() })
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
            if (page.url.length > 480 || uri.scheme !in setOf("https", "http") || uri.userInfo != null) continue
            val host = uri.host?.lowercase()?.removePrefix("www.") ?: continue
            if (host in hosts) continue
            val quote = page.body.take(CHARS).splitToSequence(Regex("[.!?\\n]+"))
                .map { it.trim().replace(Regex("\\s+"), " ") }
                .firstOrNull { it.length in 12..350 && it.lowercase() !in quotes &&
                    RiskTrigger.significantStems(it).containsAll(topic.subject) } ?: continue
            hosts.add(host)
            quotes.add(quote.lowercase())
            result.add(Match(page.url, quote))
            if (result.size == 2) break
        }
        return result
    }

    fun report(topic: Topic, matches: List<Match>): String = buildString {
        appendLine("Открытый вопрос · ${topic.question}")
        appendLine("Слова для поиска в сохранённых страницах · ${topic.terms.joinToString(", ")}")
        append(when (matches.size) {
            0 -> "Подходящих отрывков в выборке нет."
            1 -> "Есть совпадение по словам на одном сайте."
            else -> "На двух сайтах нашлись разные отрывки с этими словами."
        })
        append(" Вопрос остаётся открытым.")
        for (match in matches) {
            append("\n\n«${match.quote}»\n${readableSource(match.url)}")
        }
    }

    // Показываем кириллицу в пути, только если кодирование обратно даёт тот же адрес.
    // Зарезервированные символы, границы пути и параметры ссылки не меняем.
    private fun readableSource(url: String): String {
        val uri = java.net.URI(url)
        val path = uri.path ?: return url
        if (uri.rawQuery != null || uri.rawFragment != null || path.any { it !in "/_-." && !it.isLetterOrDigit() }) return url
        val readable = "${uri.scheme}://${uri.rawAuthority}$path"
        return if (java.net.URI(readable).toASCIIString() == url) readable else url
    }
}
