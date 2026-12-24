package com.uroboros.memory.judge

import com.uroboros.memory.Sticker
import com.uroboros.memory.judge.lab.ForgeReview
import com.uroboros.memory.judge.lab.ShadowCourt
import com.uroboros.memory.judge.lab.StreamKey
import com.uroboros.memory.nav.LemmaDictionary
import java.time.YearMonth
import java.util.concurrent.CancellationException

/**
 * Один наблюдатель на прогон или снимок экрана. Получает только уже
 * сохранённые решения, не имеет движка, DAO и права отвечать на вопрос.
 * В цикле суда только собирает ограниченную выборку. Доски включаются
 * после выхода из режима генерации. В диалог вопросы не передаются.
 */
internal class CourtShadow {
    private data class Sample(val a: Sticker, val b: Sticker, val votes: String, val mark: String)
    private val disputes = ArrayList<Sample>()
    private val others = ArrayList<Sample>()
    private var candidates = 0
    private var excluded = 0
    private var texts = 0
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
                if (clock() - started >= BUDGET_NS) return result("Достигнут предел времени наблюдения.")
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
