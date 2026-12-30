package com.uroboros.initiative

import com.uroboros.memory.dream.CuriosityFollowUp
import com.uroboros.memory.nav.Coordinates
import com.uroboros.memory.nav.PersonKey
import com.uroboros.memory.nav.ForeignSpeech
import com.uroboros.project.ProjectStudy
import com.uroboros.search.SearchIntent
import com.uroboros.will.forge.DebateOutcome
import com.uroboros.will.forge.DebateRound
import com.uroboros.will.forge.FirstDraft
import com.uroboros.will.forge.IntExamples
import com.uroboros.will.forge.TestStrength
import com.uroboros.will.forge.ForgeRepair
import com.uroboros.will.forge.ForgeIntake
import com.uroboros.will.forge.TaskExamples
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
    // Для повторной сверки ищем только прежний вопрос. Сначала строим
    // пробелы по всему окну, иначе потеряем ответ, закрывший старую тему.
    fun topic(
        turns: List<Gaps.Turn>,
        dictionary: LemmaDictionary? = null,
        reviewOf: String? = null,
        forbidden: (String) -> Boolean,
    ): Topic? {
        val recent = turns.takeLast(TURNS)
        val gaps = Gaps.of(recent)
        for (gap in gaps.asReversed()) {
            if (reviewOf != null && gap.question != reviewOf) continue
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

    data class Evidence(
        val matches: List<Match>, val blocked: String? = null, val recalled: Boolean = false,
        val order: String? = null, val reordered: Boolean = false, val inspected: Int = 0,
        val stalled: Boolean = false, val lead: Match? = null,
    )

    private data class Source(val host: String, val quotes: Iterator<Match>)
    private val spaces = Regex("\\s+")
    private val endings = Regex("[.!?\\n]+")

    private fun host(page: Page): String? {
        if (page.url.length > 480) return null
        val uri = runCatching { java.net.URI(page.url) }.getOrNull() ?: return null
        if (uri.scheme !in setOf("https", "http") || uri.userInfo != null) return null
        return uri.host?.lowercase()?.removePrefix("www.")?.removeSuffix(".")
    }

    private fun source(topic: Topic, page: Page, inspected: () -> Unit): Source? {
        val host = host(page) ?: return null
        val quotes = sequence {
            inspected()
            yieldAll(page.body.take(CHARS).splitToSequence(endings))
        }
            .map { it.trim().replace(spaces, " ") }
            .filter { it.length in 12..350 && RiskTrigger.significantStems(it).containsAll(topic.subject) }
            .map { Match(page.url, it) }
        return Source(host, quotes.iterator())
    }

    // Как в ProbeOrder, подсказка действует только в пределах исходной выборки.
    // Сверяем вопрос и редакцию обеих страниц. Положительный опыт не отменяет
    // известный тупик и не заменяет повторную проверку самих отрывков.
    fun compare(topic: Topic, pages: List<Page>, previous: String? = null,
                order: String? = null, previousBest: Int? = null, rememberOrder: Boolean = true): Evidence {
        if (topic.subject.isEmpty()) return Evidence(emptyList())
        val sample = pages.take(PAGES)
        // Объявленная граница для пробы на телефоне. Если повторно
        // пропустили бы меньше 1024 знаков, сохраняем обычный обход.
        // Учитываем только страницы до второй находки, без самих находок.
        fun worthwhile(a: Int, b: Int): Boolean {
            if (a !in sample.indices || b !in sample.indices || a == b || !rememberOrder) return false
            val skipped = (0 until maxOf(a, b)).filter { it != a && it != b }
                .sumOf { minOf(CHARS, sample[it].body.length) }
            return skipped >= 1024 && sample.map { it.url }.distinct().size == sample.size
        }
        // Проверяем только две прежние позиции за одно вычисление отпечатка.
        // Перестановка страниц или их правка возвращает обычный обход.
        fun receipt(a: Int, b: Int): String {
            val proof = ForgeIntake.checklistRef(buildString {
                append("${topic.question.length}/${topic.question}/${topic.subject.sorted()}/")
                for (page in listOf(sample[a], sample[b])) {
                    val text = page.body.take(CHARS)
                    append("${page.url.length}/${page.url}/${text.length}/$text")
                }
            })
            return "$a/$b/$proof"
        }
        val slots = order?.split('/', limit = 3)
        val a = slots?.getOrNull(0)?.toIntOrNull() ?: -1
        val b = slots?.getOrNull(1)?.toIntOrNull() ?: -1
        val useOrder = previous == null && worthwhile(a, b) && receipt(a, b) == order
        val ranked = if (useOrder) listOf(sample[a], sample[b]) +
            sample.filterIndexed { index, _ -> index != a && index != b } else sample
        var opened = 0
        val result = findPair(ranked.mapNotNull { source(topic, it) { opened++ } }, topic, previous)
        val next = when {
            !rememberOrder || result.blocked != null || result.matches.size != 2 -> null
            useOrder -> order
            opened <= 2 -> null
            else -> {
                val (left, right) = result.matches.map { hit -> sample.indexOfFirst { it.url == hit.url } }
                if (worthwhile(left, right)) receipt(left, right) else null
            }
        }

        // Две доски — какие свидетельства ещё нужны и какие найдены сейчас.
        // Когда остался тот же пробел, меняем масштаб один раз. Подсказка
        // из соседних предложений не увеличивает счётчик полных совпадений.
        fun gaps(hits: Int) = listOf("отрывок по теме", "другой текст с другого сайта").drop(hits.coerceIn(0, 2))
        val stalled = previousBest != null &&
            DebateRound.outcome(gaps(previousBest), gaps(result.matches.size)) == DebateOutcome.NO_PROGRESS
        val lead = if (stalled && topic.subject.size > 1) {
            val first = result.matches.firstOrNull()?.url
            val used = sample.firstOrNull { it.url == first }?.let(::host)
            sample.asSequence().filter { host(it)?.let { site -> site != used } == true }
                .mapNotNull { nearby(topic, it) }.firstOrNull()
        } else null
        return result.copy(order = next, reordered = ranked != sample, inspected = opened, stalled = stalled, lead = lead)
    }

    private fun nearby(topic: Topic, page: Page): Match? {
        // Только два соседних предложения одного абзаца с разными частями
        // вопроса. Точка сохраняется, чтобы две фразы не стали одной цитатой.
        for (line in page.body.take(CHARS).lineSequence()) {
            var prior: Pair<String, Set<String>>? = null
            for (raw in line.splitToSequence(sentenceBreak)) {
                val text = raw.trim().replace(spaces, " ")
                val stems = if (text.length in 1..350) RiskTrigger.significantStems(text).intersect(topic.subject)
                    else emptySet()
                if (stems.isEmpty() || stems == topic.subject) {
                    prior = null
                    continue
                }
                val last = prior
                if (last != null && last.second + stems == topic.subject) {
                    val quote = last.first + " " + text
                    if (quote.length in 12..350) return Match(page.url, quote)
                }
                prior = text to stems
            }
        }
        return null
    }

    private val sentenceBreak = Regex("""(?<=[.!?])\s+""")

    /** Проверяем узкую гипотезу о разных отрывках с разных сайтов. Если все другие
     * сайты повторили первый отрывок, пара возможна только при замене на первом
     * сайте. Продолжаем его с места остановки. Каждый отрывок читаем один раз.
     * Прошлый тупик меняет лишь порядок проверки при новой встрече с копией. */
    private fun findPair(sources: List<Source>, topic: Topic, previous: String?): Evidence {
        val origin = sources.firstOrNull { it.quotes.hasNext() } ?: return Evidence(emptyList())
        val first = origin.quotes.next()
        val text = first.quote.lowercase()
        val key by lazy {
            ForgeIntake.checklistRef("${topic.question.length}/${topic.question}/" +
                "${topic.subject.sorted()}/${origin.host}/$text")
        }
        fun quotes(sameHost: Boolean) = sources.asSequence()
            .filter { (it.host == origin.host) == sameHost }
            .flatMap { it.quotes.asSequence() }

        val replacement by lazy { quotes(true).firstOrNull { it.quote.lowercase() != text } }
        var copy: Match? = null
        for (other in quotes(false)) {
            if (other.quote.lowercase() != text) return Evidence(listOf(first, other))
            if (copy != null) continue
            copy = other
            if (previous != null && previous == key) {
                replacement?.let { return Evidence(listOf(it, other), key, recalled = true) }
            }
        }
        if (copy == null) return Evidence(listOf(first))
        val pair = replacement?.let { listOf(it, copy) } ?: listOf(first)
        return Evidence(pair, key, recalled = previous == key)
    }

    fun report(topic: Topic, evidence: Evidence): String = buildString {
        appendLine("Открытый вопрос · ${topic.question}")
        appendLine("Слова для поиска в сохранённых страницах · ${topic.terms.joinToString(", ")}")
        appendLine("Проверено страниц при поиске пары · ${evidence.inspected}. " +
            if (evidence.reordered) "Начал с ранее найденной пары и заново проверил тексты." else "Обычный порядок.")
        if (evidence.stalled) appendLine("Остался прежний пробел. " +
            if (evidence.lead == null) "Дополнительной зацепки нет." else "Нашёл слова вопроса в соседних предложениях.")
        if (evidence.blocked != null) {
            appendLine(if (evidence.recalled) "Вновь встретил тот же текст. Сразу поискал замену на первом сайте."
                else "На другом сайте текст повторился. Проверил, есть ли замена на первом сайте.")
        }
        append(when {
            evidence.matches.isEmpty() -> "Подходящих отрывков в выборке нет."
            evidence.matches.size == 2 -> "На двух сайтах нашлись разные отрывки с этими словами."
            evidence.blocked != null -> "Нашёл один отрывок и его копии. Второго отрывка нет."
            else -> "Есть совпадение по словам на одном сайте."
        })
        append(" Вопрос остаётся открытым.")
        evidence.lead?.let {
            append("\n\nЗацепка для проверки, отдельно от совпадений · «${it.quote}»\n${readableSource(it.url)}")
        }
        for (match in evidence.matches) {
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

/** Объявленный предел — один новый цикл за сутки и не более одного
 * повторного чтения по сводке обновления. Пауза не порождает работу. */
internal object StudyLoop {
    fun renew(start: Long, now: Long, ownerAt: Long?, auto: Boolean, failed: Boolean): Boolean =
        auto && !failed && start > 0 && now - start >= LocalStudy.TERM &&
            ownerAt != null && ownerAt > start && ownerAt <= now

    // Выбор адресов остаётся у веб-индекса. Для фонового ранжирования
    // разрешён только словарь публичных тем, без имён, чисел и цитат.
    private val categories = listOf("android", "kotlin", "python", "windows", "linux", "java",
        "telegram", "sqlite", "github", "gradle", "rust", "javascript", "falcon", "gguf")
    fun priorities(topic: LocalStudy.Topic?, matches: Int): List<String> {
        if (topic == null || matches >= 2) return emptyList()
        return publicTerms(topic.terms)
    }

    fun publicTerms(terms: Collection<String>): List<String> {
        val words = terms.map { it.lowercase() }.toSet()
        return categories.filter { it in words }.take(2)
    }

    /** Ищем дополнительный материал только один раз для того же вопроса.
     * Готовое расписание относится к конкретному согласию владельца. */
    fun mayFocus(start: Long, now: Long, approved: Long, schedule: Long, finished: Long,
                 auto: Boolean, failed: Boolean) =
        auto && !failed && start > 0 && now - start in 0 until 3 * LocalStudy.TERM &&
            approved > 0 && approved == schedule && finished != start

    /** Для одного вопроса пропажа страницы и её возвращение не дают нового
     * результата. Прежний максимум не заменяет свежие отрывки в самом отчёте. */
    data class Progress(val best: Int = 0, val notice: String? = null)
    fun progress(hits: Int, previous: Int) = Progress(maxOf(hits, previous), when {
        hits > previous && hits in 1..2 -> "По открытому вопросу появились выдержки из сохранённых страниц ($hits). " +
            "Они в исследованиях. Совпадение по теме ещё не подтверждает ответ."
        else -> null
    })
}

/** Объявленный предел — одна контрольная пара в приложении или одно
 * выражение из последнего хода. Не загружаем классы и не исполняем текст. */
internal object StudyProbe {
    enum class Outcome(val label: String) {
        MATCH("проверенные случаи совпали"),
        MISMATCH("найдено расхождение"),
        UNKNOWN("не смог проверить")
    }

    data class Result(val identity: String, val outcome: Outcome, val detail: String) {
        fun report() = "Кузница · ${outcome.label}. $detail"
        fun notice() = "В исследовании Кузница провела локальную проверку. Итог — ${outcome.label}. " +
            "Вывод касается только проверенных примеров. Код не менялся."
    }

    /** Проверяется код уже установленной версии, на синтетических данных.
     * Граф нужен как свидетельство конкретной связи, до вызова функций. */
    fun pair(topic: CuriosityFollowUp.Check, evidence: ProjectStudy.TestChange): Result {
        val text = "Я пишу код."
        val (left, right) = when (topic) {
            CuriosityFollowUp.Check.REPAIR -> {
                val draft = "fun plus(x: Int) = x + 1"
                (ForgeRepair.rejection("fun plus(x: Int) = x + 2", draft) == null) to
                    (ForgeRepair.rejection(draft, draft) != null)
            }
            CuriosityFollowUp.Check.SPEAKER -> {
                fun own(who: PersonKey) = Coordinates.aboutOf(text, who).let { !it.unclear && it.persons == setOf(who) }
                own(PersonKey.OWNER) to own(PersonKey.AGENT)
            }
            CuriosityFollowUp.Check.QUOTE -> {
                val own = ForeignSpeech.ofRecord(text).singleOrNull()
                val quote = ForeignSpeech.ofRecord("Клод: $text").singleOrNull()
                (own?.kind == ForeignSpeech.Kind.OWN) to
                    (quote?.kind == ForeignSpeech.Kind.DIRECT && quote.speaker == "Клод")
            }
        }
        fun flag(ok: Boolean) = if (ok) "совпало" else "расхождение"
        return Result(evidence.identity, if (left && right) Outcome.MATCH else Outcome.MISMATCH,
            evidence.detail + topic.example + " Проверил ${topic.owner}.${topic.helper} на двух учебных входах. " +
                "Первый — ${flag(left)}, второй — ${flag(right)}. Тест проекта не изменял.")
    }

    // Границы фрагмента должны быть однозначны. Никакого извлечения
    // примеров из ответа. Заданный владельцем контроль мог быть виден модели.
    // Свою проверку строим только при полном отсутствии ручной разметки.
    fun expression(turn: Gaps.Turn): Result? {
        val task = turn.question
        if (task.length !in 1..4096 || turn.answer.length !in 1..2048 ||
            SearchIntent.hasLink(task) ||
            refusal.containsMatchIn(task)) return null
        val raw = turn.answer.trim()
        val code = if (raw.startsWith("```")) {
            val lines = raw.lines()
            if (lines.size < 3 || lines.first().lowercase() !in setOf("```kotlin", "```kt", "```") ||
                lines.last() != "```") return null
            lines.drop(1).dropLast(1).joinToString("\n").trim()
        } else raw
        if (!code.startsWith("fun ") && !code.startsWith("public fun ")) return null
        val manual = TaskExamples.marked(task)
        val trial = if (manual) task else {
            if (!ForgeRepair.validTask(task)) return null
            val preset = FirstDraft.preset(task) ?: return null
            "$task\nПримеры: ${FirstDraft.strongerExamples(task, preset)}\nКонтроль: ${preset.held}"
                .takeIf(ForgeRepair::validTask) ?: return null
        }
        val spec = TaskExamples.parse(trial) ?: return null
        if (spec.count == 0 || spec.controlCount == 0) return null
        val identity = ForgeIntake.checklistRef("${trial.length}/$trial$code")
        if (spec is IntExamples.Spec && TestStrength.conflict(spec.goal, spec.examples + spec.controls) != null)
            return Result(identity, Outcome.UNKNOWN, "Описание и примеры расходятся. Сначала нужно уточнить условие.")
        val shown = spec.check(code, hidden = false)
        val control = spec.check(code, hidden = true)
        val outcome = when {
            listOfNotNull(shown, control).any { it.matched != it.total } -> Outcome.MISMATCH
            shown == null || control == null -> Outcome.UNKNOWN
            else -> Outcome.MATCH
        }
        fun count(row: TaskExamples.Result?) = if (row == null) "нет оценки" else "${row.matched}/${row.total}"
        val origin = if (manual) "Контроль был в задаче." else
            "Сам составил примеры по своему разбору задачи. Мог неверно понять условие."
        return Result(identity, outcome, "Последний ответ, выражение ${spec.type}. Примеры — ${count(shown)}, " +
            "контроль — ${count(control)}. $origin Проверил вычисление без сборки и запуска файла.")
    }

    private val refusal = Regex("""(?iu)\b(не\s+(проверя|запуска|изуча|исследу|дела)\p{L}*|без\s+провер\p{L}*|стоп|отмена)\b""")
}
