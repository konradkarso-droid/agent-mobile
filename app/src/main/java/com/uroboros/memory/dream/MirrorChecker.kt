package com.uroboros.memory.dream

import com.uroboros.memory.RiskTrigger
import com.uroboros.memory.SentenceKind
import com.uroboros.memory.Sentences
import com.uroboros.memory.nav.Anchors
import com.uroboros.memory.nav.LemmaDictionary
import com.uroboros.memory.nav.LemmaHolder
import com.uroboros.memory.nav.Meaning
import com.uroboros.memory.nav.SemanticFeatures
import com.uroboros.util.TextFold
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Основной зачёт по трём репликам остаётся в таблице Зеркала.
 * Отдельный замер первой реплики не меняет прогнозы, память или вес любопытства. */
class MirrorChecker(
    private val mirror: MirrorDao,
    private val observe: ((String) -> Unit)? = null,
) {
    /** Возвращает число вариантов, сбывшихся по прежнему правилу. */
    suspend fun check(reply: String, at: Long): Int {
        var fulfilled = 0
        val rows = mirror.unsettled(Mirror.CHECK_WINDOW, at)
        for (variant in rows) {
            val checked = Mirror.check(
                variant.text, Mirror.splitStems(variant.excludedStems), variant.repliesSeen, reply,
            ) ?: continue
            val words = checked.fulfilledWords
            if (words == null) {
                mirror.markSeen(variant.id, checked.repliesSeen)
            } else {
                mirror.markFulfilled(variant.id, checked.repliesSeen, at, Mirror.joinStems(words), reply)
                fulfilled++
            }
        }
        // Сбой прибора не должен отменять уже записанную сверку.
        if (observe != null && rows.any { it.repliesSeen == 0 }) {
            try {
                withContext(Dispatchers.Default) {
                    MirrorLevels.measure(rows, reply, at)?.let(observe)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Пропуск наблюдения не записываем как промах.
            }
        }
        return fulfilled
    }
}

/** Одна реплика — один опыт для последнего набора прогнозов. Совпадения по
 * разным признакам могут дать разные варианты. Тип реплики лишь приближает
 * намерение, а близкие темы могут содержать противоположные утверждения. */
internal object MirrorLevels {
    const val LIMIT = 128
    private const val WIDTH = 5
    private const val MAX_CHARS = 1500
    private const val TERMS = 8

    private fun intent(text: String): SentenceKind.Kind? {
        val readings = Sentences.split(text).map(SentenceKind::of)
        val main = readings.filter { it.kind != SentenceKind.Kind.SOCIAL }.ifEmpty { readings }
        if (main.any { it.certainty != SentenceKind.Certainty.SURE }) return null
        return main.map { it.kind }.distinct().singleOrNull()
    }


    private fun newWords(text: String, excluded: Set<String>) = RiskTrigger.significantWords(text)
        .filterKeys { it !in excluded && it !in Mirror.socialStems }.values.flatten().mapTo(hashSetOf(), TextFold::fold)

    private fun topics(text: String, dictionary: LemmaDictionary?): List<String> =
        Anchors.of(text, dictionary).map { it.word }.take(TERMS)

    private fun flag(comparable: Boolean, hit: Boolean): Char = when {
        !comparable -> '-'
        hit -> '1'
        else -> '0'
    }

    fun measure(
        rows: List<MirrorVariant>, reply: String, at: Long,
        dictionary: LemmaDictionary? = LemmaHolder.loaded,
        semantic: SemanticFeatures? = SemanticFeatures.available(),
    ): String? {
        if (reply.isBlank() || reply.length > MAX_CHARS || reply.none { it.isLetterOrDigit() }) return null
        val night = rows.maxOfOrNull { it.nightAt } ?: return null
        val group = rows.filter { it.nightAt == night }
        if (night > at || group.size !in 1..Mirror.MAX_VARIANTS || group.any {
                it.repliesSeen != 0 || it.fulfilledAt != null || it.kind != Mirror.Kind.NEXT.name ||
                    it.excludedStems != group.first().excludedStems || it.text.isBlank() || it.text.length > MAX_CHARS
            }) return null
        val excluded = Mirror.splitStems(group.first().excludedStems)
        val guesses = group.map { it.text }
        val actual = topics(reply, dictionary)
        val predicted = guesses.flatMap { topics(it, dictionary) }.distinct()
        val byMeaning = if (semantic != null && actual.isNotEmpty() && predicted.isNotEmpty()) {
            val concepts = semantic.words(predicted)
            semantic.words(actual).any { semantic.matches(it, concepts, Meaning.NOUN_CLOSE) }
        } else false
        fun lemmas(words: List<String>) = words.map { dictionary?.analyze(it)?.firstOrNull()?.lemma ?: it }
        val actualType = intent(reply)
        val types = guesses.mapNotNull(::intent)
        val words = newWords(reply, excluded)
        val expected = guesses.flatMapTo(hashSetOf()) { newWords(it, excluded) }
        val priorTopic = actual.any { RiskTrigger.significantStems(it).any(excluded::contains) }
        return buildString {
            append(flag(actual.isNotEmpty() && predicted.isNotEmpty(),
                byMeaning || lemmas(actual).intersect(lemmas(predicted).toSet()).isNotEmpty()))
            append(flag(actualType != null && types.isNotEmpty(), actualType in types))
            append(flag(words.isNotEmpty() && expected.isNotEmpty(), words.any(expected::contains)))
            append(flag(true, guesses.any { Mirror.check(it, excluded, 0, reply)?.fulfilledWords != null }))
            append(flag(actual.isNotEmpty() && excluded.isNotEmpty(), priorTopic))
        }
    }

    // Вне проверки остаются только 0, 1 и «нет данных». Границы групп фиксированы.
    private fun valid(value: String) = value.length <= LIMIT * WIDTH && value.length % WIDTH == 0 &&
        value.all { it == '0' || it == '1' || it == '-' }

    fun add(history: String, sample: String): String {
        require(sample.length == WIDTH && valid(sample))
        return (history.takeIf(::valid).orEmpty() + sample).takeLast(LIMIT * WIDTH)
    }

    fun report(history: String): String {
        if (!valid(history) || history.isEmpty()) return "Для отдельной сверки пока нет новых реплик после прогноза."
        val trials = history.chunked(WIDTH)
        fun score(index: Int): String {
            val measured = trials.count { it[index] != '-' }
            return if (measured == 0) "нет данных" else "${trials.count { it[index] == '1' }} из $measured"
        }
        return "Только первая реплика · проверено ${trials.size}\n" +
            "Близкая тема — ${score(0)}. Тип реплики — ${score(1)}. Общее новое слово — ${score(2)}.\n" +
            "По строгому правилу в первой реплике — ${score(3)}. Повтор темы из контекста — ${score(4)}.\n" +
            "Считаю реплику один раз. Разные признаки могут совпасть у разных вариантов. Неясные признаки пропускаю. " +
            "Тип реплики различает вопрос, просьбу, утверждение и обычный отклик. Совпадение темы не означает согласия."
    }
}
