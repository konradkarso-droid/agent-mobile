package com.uroboros.memory.judge

import com.uroboros.memory.ConfidenceLevel
import com.uroboros.memory.HOT_LAYERS
import com.uroboros.memory.SourceKind
import com.uroboros.memory.Sticker
import com.uroboros.memory.judge.lab.ForgeReview
import com.uroboros.memory.judge.lab.ShadowCourt
import com.uroboros.memory.judge.lab.StreamKey
import com.uroboros.memory.nav.AddressSorter
import com.uroboros.memory.nav.ForeignSpeech
import com.uroboros.memory.nav.LemmaDictionary
import com.uroboros.memory.nav.LemmaHolder
import com.uroboros.memory.nav.Place
import com.uroboros.memory.nav.SemanticFeatures
import java.time.YearMonth
import java.util.concurrent.CancellationException

/**
 * Один наблюдатель на прогон или снимок экрана. Для вопросов берёт только
 * сохранённые решения. [selection] ведёт отдельный счёт до сита, без вопросов,
 * доступа к движку, DAO или учебному журналу.
 * В цикле суда только собирает ограниченную выборку. Доски включаются
 * после выхода из режима генерации. В диалог вопросы не передаются.
 */
internal class CourtShadow(private val early: ((CourtSelection) -> CourtSelection.Count)? = null) {
    var measured: CourtSelection.Count? = null
        private set
    private var usedNs = 0L

    /** В первом прогоне и после остановки берём ту же выборку до модели.
     * Даже при отказе прибора потраченное время не возвращается. */
    fun queueReady(clock: () -> Long = System::nanoTime) {
        val observe = early ?: return
        val start = clock()
        try {
            measured = observe(selection)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Отказ дополнительного измерения не меняет очередь и вердикты.
        } finally {
            usedNs = (clock() - start).coerceIn(0L, BUDGET_NS)
        }
    }

    val attemptedEarly get() = early != null

    val selection = CourtSelection()
    private data class Sample(val a: Sticker, val b: Sticker, val votes: String, val mark: String)
    private val disputes = ArrayList<Sample>()
    private val others = ArrayList<Sample>()
    private var candidates = 0
    private var excluded = 0
    var texts = 0
        private set
    // Отпечатки считаются отдельно, вне времени на подбор вопросов.
    private data class Pending(val a: Sticker, val b: Sticker, val check: ForgeReview.Check?, val owner: String?)
    private val observed = mutableListOf<Pending>()
    val hasObservations get() = observed.isNotEmpty()
    val observations get() = observed.mapNotNull { CourtLearning.candidate(it.a, it.b, it.check, it.owner) }

    fun textRequest() { texts++ }

    fun cost(layers: Int, skipped: Int): String =
        "Запросов текста $texts · чтений слоя $layers с учётом эталона\n" +
            "Пропущено обратных чтений слоя · $skipped. Текст проверяется в обоих порядках."

    /** Приоритет у споров. Другие поводы сверяются по четвёрке и форме
     * исключительности из PersonReview. Словарь в этот момент не вызывается. */
    fun saved(a: Sticker?, b: Sticker?, forward: Char?, backward: Char?, verdict: String,
              mark: String = HumanVerdict.UNREVIEWED.name) {
        if (forward == null || backward == null || forward !in '1'..'4' || backward !in '1'..'4' ||
            MemoryJudge.verdictOf(forward, backward).name != verdict ||
            a == null || b == null || a.id == b.id || !eligible(a) || !eligible(b)) {
            excluded++
            return
        }
        val dispute = forward == '1' && backward == '1'
        val target = when {
            dispute -> disputes
            forward == '4' || backward == '4' || (exclusive(a.content) && exclusive(b.content)) -> others
            else -> return
        }
        candidates++
        if (target.size < LIMIT) target.add(Sample(a, b, "$forward$backward", mark))
    }

    private fun eligible(row: Sticker) = row.id > 0 && !row.reviewPending && row.rejectedAt == null &&
        row.content.isNotBlank() && row.content.length <= JudgeRun.MAX_RECORD_CHARS

    private fun exclusive(text: String) = text.contains("единственн", true) || text.contains("только", true)

    data class Question(val first: Long, val second: Long, val link: Long?, val check: ForgeReview.Check)
    data class Result(
        val candidates: Int, val checked: Int, val excluded: Int, val repeats: Int,
        val questions: List<Question>, val misses: Int, val flaggedMisses: Int,
        val confirmed: Int, val flaggedConfirmed: Int, val elapsedMs: Long, val stop: String?,
    ) {
        /** Рядом со спором показываем только вопрос про эту пару. Уточнение
         * общей ссылки, оценка владельца и догадки о дате сюда не попадают. */
        fun prompt(first: Long, second: Long): String? {
            val q = questions.firstOrNull { it.first == first && it.second == second } ?: return null
            return when (q.check) {
                ForgeReview.Check.WHO, ForgeReview.Check.WHEN -> q.check.question
                else -> null
            }
        }

        // Только агрегаты. Номера записей и тексты не переживают сеанс.
        fun summary() = buildString {
            append("Проверено оснований $checked из $candidates · вопросов ${questions.size}")
            append(" · повторов снято $repeats · ${elapsedMs} мс")
            if (excluded > 0) append("\nПропущено пар из-за недоступных записей или неверных данных · $excluded.")
            stop?.let { append("\n$it") }
        }

        fun detail() = buildString {
            appendLine(summary())
            if (misses + confirmed == 0) appendLine("Среди проверенных пар нет споров с оценкой владельца.")
            if (misses > 0) appendLine("Предложено уточнение при промахе судьи · $flaggedMisses из $misses.")
            if (confirmed > 0) appendLine("Предложено уточнение при подтверждённом споре · $flaggedConfirmed из $confirmed.")
            for (q in questions) {
                val where = q.link?.let { "Запись №$it" } ?: "Пара №${q.first} и №${q.second}"
                appendLine("$where · ${q.check.question}")
            }
            append("Это подсказки для проверки. Вердикты и отметки не менялись.")
        }
    }

    /** Номера записей уникальны в одной базе. Две разные записи одного
     * автора не склеиваются. Предыдущий опыт не влияет на вопросы.
     * Общую дату событий по часам телефона не предполагаем. */
    fun review(words: LemmaDictionary?, ownerKey: String?, allowed: () -> Boolean,
               clock: () -> Long = System::nanoTime): Result {
        observed.clear()
        val started = clock()
        val questions = mutableListOf<Question>()
        var checked = 0
        var repeats = 0
        var misses = 0
        var flaggedMisses = 0
        var confirmed = 0
        var flaggedConfirmed = 0
        fun result(reason: String? = null) = Result(candidates, checked, excluded, repeats, questions,
            misses, flaggedMisses, confirmed, flaggedConfirmed, (clock() - started) / 1_000_000, reason)
        if (candidates == 0) return result("Нет подходящих пар.")
        if (words == null) return result("Словарь не загружен.")
        try {
            val review = ForgeReview(ShadowCourt(words, ownerKey))
            val key = StreamKey("снимок", "локально", "без переноса")
            val links = ForgeReview.Links()
            val sample = (disputes + others).take(LIMIT)
            for ((a, b) in sample) links.add(a.id, b.id, key)
            val month = YearMonth.now()
            for ((a, b, votes, mark) in sample) {
                if (!allowed()) return result("Проверка приостановлена защитой телефона.")
                if (clock() - started >= BUDGET_NS - usedNs) return result("Достигнут предел времени наблюдения.")
                val inquiry = review.open(a, b, votes, month, false, key, links.shared(a.id, b.id, key))
                val report = inquiry?.next()
                if (report?.previousQuestion == true) repeats++
                report?.question?.let { questions.add(Question(a.id, b.id, inquiry.link, it)) }
                // Метка используется только для подсчёта после выбора вопроса.
                val flagged = report?.question != null || report?.previousQuestion == true
                if (votes == "11" && mark == HumanVerdict.MISS.name) {
                    misses++
                    if (flagged) flaggedMisses++
                }
                if (votes == "11" && mark == HumanVerdict.CONFIRMED.name) {
                    confirmed++
                    if (flagged) flaggedConfirmed++
                }
                if (votes == "11" && mark == HumanVerdict.UNREVIEWED.name && report?.previousQuestion != true) {
                    observed.add(Pending(a, b, report?.question, ownerKey))
                }
                checked++
            }
            return result(if (checked < candidates) "Показана ограниченная выборка." else null)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return result("Разбор оснований прерван из-за ошибки.")
        }
    }

    companion object {
        // Объявленные ограничения опыта. Сверяем между парами, не внутри разбора фразы.
        const val LIMIT = 32
        const val SNAPSHOT_LIMIT = 3 * LIMIT
        const val BUDGET_NS = 150_000_000L
    }
}

/**
 * Только пары, отброшенные по словам. При заполнении оставляем каждую
 * вторую и удваиваем шаг для следующих. Так видны разные части обхода,
 * без второго прохода по всем парам. Это не случайная выборка. Нельзя
 * переносить долю совпадений на всю память или считать их спорами.
 */
internal class CourtSelection(private val words: () -> LemmaDictionary? = { LemmaHolder.loaded }) {
    // Объявленный предел сравнения со стендом. Не ограничивает выборку
    // и никогда не передаётся в рабочую очередь.
    private companion object { const val PLACES = CourtSeats.PLACES }

    var preview: List<CourtPreview> = emptyList()
        private set

    private val sample = ArrayList<Pair<Sticker, Sticker>>()
    private var total = 0L
    private var stride = 1L

    fun outside(a: Sticker, b: Sticker) {
        val index = total++
        if (index % stride != 0L) return
        if (sample.size == CourtShadow.SNAPSHOT_LIMIT) {
            val half = sample.size / 2
            for (i in 0 until half) sample[i] = sample[2 * i]
            sample.subList(half, sample.size).clear()
            stride *= 2
        }
        sample.add(a to b)
    }

    data class Count(
        val total: Long, val sampled: Int, val checked: Int, val excluded: Int,
        val shared: Int, val personal: Int, val other: Int, val millis: Long, val stop: String?,
        val unscored: Int, val common: Int, val budgetMs: Long,
        val questions: Int, val filled: Int, val displaced: Int, val local: Int,
    ) {
        fun summary() = buildString {
            append("Вне очереди по словам · $total. Взято $sampled · сверено $checked · исключено $excluded.")
            if (checked > 0) {
                append("\nКандидатов · ${shared + personal} (общее существительное $shared, сходство при «я» $personal).")
                append(" Широкий отбор добавил бы ещё $other.")
                append("\nБез оценки сходства · $unscored из $checked.")
                val narrow = shared + personal
                append("\nПри лимите $PLACES по порядку выборки · с учётом «я» ${minOf(narrow, PLACES)}" +
                    " · широкий ${minOf(narrow + other, PLACES)} · общих пар $common.")
                append("\nСостояния «мне» · поводов спросить о времени $questions. " +
                    "На свободных местах после широкого отбора · $filled. " +
                    "Приоритет состояний вытеснил бы пар · $displaced.")
                append("\nДля ручной сверки на экране · $local. Дополнительных вызовов модели нет.")
            }
            append("\nВремя отбора · $millis мс. Доступно в начале · $budgetMs мс.")
            if (sampled > checked + excluded) append(" Не разобрано · ${sampled - checked - excluded}.")
            if (stop != null) append(" $stop")
        }
    }

    /** До первого вызова модели либо после её освобождения.
     * Остаток времени общий с вопросами наблюдателя. */
    fun measure(semantic: SemanticFeatures?, usedNs: Long, allowed: () -> Boolean,
                clock: () -> Long = System::nanoTime): Count {
        val begin = clock()
        preview = emptyList()
        val seats = CourtSeats()
        var checked = 0
        var excluded = 0
        var shared = 0
        var personal = 0
        var other = 0
        var unscored = 0
        var common = 0
        val budget = (CourtShadow.BUDGET_NS - usedNs).coerceAtLeast(0L)
        fun result(reason: String? = null) = Count(total, sample.size, checked, excluded,
            shared, personal, other, (clock() - begin) / 1_000_000L, reason,
            unscored, common, budget / 1_000_000L, seats.questions, seats.fill.size - seats.wide.size,
            (seats.wide - seats.first).size, preview.size)
        if (sample.isEmpty()) return result("Нет пар для сравнения.")
        if (semantic == null) return result(if (allowed()) "Не загружены словарь или векторы." else "Остановлено защитой.")
        val topics = CourtTopics(semantic)
        val states = words()?.let(::CourtStates)
        val cache = mutableMapOf<Long, CourtTopics.Phrase?>()
        fun phrase(row: Sticker): CourtTopics.Phrase? {
            if (row.id !in cache) cache[row.id] =
                if (usable(row) && ForeignSpeech.allOwn(row.content)) topics.Phrase(row.content) else null
            return cache[row.id]
        }
        try {
            for ((index, pair) in sample.withIndex()) {
                val (a, b) = pair
                if (!allowed()) return result("Остановлено защитой.")
                if (clock() - begin >= budget) return result("Время наблюдения истекло.")
                if (a.id == b.id || a.place != b.place || a.chat != b.chat || a.speaker != b.speaker) {
                    excluded++
                    continue
                }
                val left = phrase(a)
                val right = phrase(b)
                if (left == null || right == null) {
                    excluded++
                    continue
                }
                val theme = topics.compare(left, right, ring = null)
                seats.offer(index, theme.extra, states?.match(a.content, b.content)?.person == "мне")
                checked++
                if (theme.similarity == null) unscored++
                if (!theme.extra) continue
                // Узкая очередь вложена в широкую. В первых PLACES широких
                // совпадений любая узкая пара входит в обе очереди.
                val early = shared + personal + other < PLACES
                if (theme.sameNoun || theme.bothFirstPerson) {
                    if (early) common++
                    if (theme.sameNoun) shared++ else personal++
                } else other++
            }
            // Только полностью завершённый замер. Не ищем замены среди
            // остальных пар, если одно из двух мест занято чужим каналом.
            if (seats.fill.isNotEmpty()) {
                if (!allowed()) return result("Остановлено защитой.")
                if (clock() - begin >= budget) return result("Время наблюдения истекло.")
                preview = seats.fill.mapNotNull { i ->
                    val (a, b) = sample[i]
                    CourtPreview.capture(a, b)
                }
            }
            return result()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return result("Ошибка при сравнении тем.")
        }
    }
}

// На экране нет ключей канала. В Telegram обязательны и ветка чата,
// и автор. Одинаковое «я» в двух чужих цитатах не связывает записи.
private fun usable(s: Sticker): Boolean {
    if (s.id <= 0 || s.source != SourceKind.USER_STATED.name || s.confidence != ConfidenceLevel.OBSERVED.name ||
        s.basedOnId != null || s.reviewPending || s.rejectedAt != null || s.content.isBlank() ||
        s.content.length > JudgeRun.MAX_RECORD_CHARS) return false
    return when (s.place) {
        null, Place.SCREEN.name -> s.speaker == null && s.chat == null && s.addressRing == null
        Place.DIRECT.name, Place.GROUP.name -> !s.speaker.isNullOrBlank() && !s.chat.isNullOrBlank() &&
            s.addressRing == AddressSorter.Ring.TO_AGENT.name
        else -> false
    }
}

/** Адреса только в памяти текущего процесса. Исходный текст не держим,
 * при открытии проверяем и происхождение, и саму редакцию. */
internal class CourtPreview private constructor(val first: Long, val second: Long, private val stamp: String) {
    companion object {
        private fun revision(s: Sticker) = CourtLearning.digest(s.id.toString(), s.createdAt.toString(),
            s.content, s.tag, s.place.orEmpty())

        /** Только чтение. Отзываем весь ответ при остановке даже после
         * успешной сверки первой пары. Решённые дела второй раз не открываем. */
        suspend fun inspect(pairs: List<CourtPreview>, dao: JudgeVerdictDao, fingerprint: String,
                            features: SemanticFeatures, words: LemmaDictionary, ready: () -> Boolean): List<String>? {
            if (pairs.size !in 1..CourtSeats.PLACES || !ready()) return null
            val ids = pairs.flatMap { listOf(it.first, it.second) }.distinct()
            val rows = dao.shadowTexts(ids, JudgeRun.MAX_RECORD_CHARS).associateBy { it.id }
            val results = mutableListOf<String>()
            for (pair in pairs) {
                if (!ready()) return null
                if (dao.judged(pair.first, pair.second, fingerprint) != 0) continue
                if (!ready()) return null
                pair.check(rows, features, words, System.currentTimeMillis())?.let(results::add)
            }
            return results.takeIf { ready() }
        }

        fun capture(a: Sticker, b: Sticker): CourtPreview? {
            if (a.id == b.id || a.place != b.place || a.place != null && a.place != Place.SCREEN.name ||
                !usable(a) || !usable(b)) return null
            if (a.id > b.id) return capture(b, a)
            return CourtPreview(a.id, b.id, CourtLearning.digest(revision(a), revision(b)))
        }
    }

    /** Никаких вымышленных голосов при отсутствии решения судьи. */
    fun check(rows: Map<Long, Sticker>, semantic: SemanticFeatures, words: LemmaDictionary, now: Long): String? {
        val a = rows[first] ?: return null
        val b = rows[second] ?: return null
        if (capture(a, b)?.stamp != stamp) return null
        if (listOf(a, b).any { it.layer !in HOT_LAYERS || (it.expiryTime ?: Long.MAX_VALUE) <= now ||
                !ForeignSpeech.allOwn(it.content) }) return null
        if (JudgeSieve.ring(a.content, b.content) != null) return null
        val states = CourtStates(words)
        val topics = CourtTopics(semantic)
        fun candidate(x: Sticker, y: Sticker) = states.match(x.content, y.content)?.person == "мне" ||
            topics.compare(topics.Phrase(x.content), topics.Phrase(y.content), null).extra
        if (!candidate(a, b) || !candidate(b, a)) return null
        val court = ShadowCourt(words)
        val month = YearMonth.now()
        val left = court.beforeTrial(a, b, month)
        if (left != court.beforeTrial(b, a, month)) return null
        val question = left ?: ForgeReview.Check.WHAT.question
        return "№$first · ${a.content}\n№$second · ${b.content}\n$question"
    }
}
