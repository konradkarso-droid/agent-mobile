package com.uroboros.util

/**
 * L1: библиотека наблюдавшихся типов лексем и счёт продолжений внутри
 * структурных единиц. Не лексер, не грамматика, не смысл/типизация/компиляция.
 * Лексемы и границы поставляет внешний анализатор. Размер контекста (два
 * предшествующих типа, иначе один) объявлен для первого опыта, не измерен.
 * Ничья и отсутствие контекста не считаются предсказанием. Начало и конец
 * единицы отделены, переходов через её границу нет. Снимок неизменяем:
 * проверочный материал не учит библиотеку, пока она его прогнозирует.
 */
class LexemeSpectrum private constructor(
    private val vocabulary: Map<String, Long>,
    private val transitions: Map<Context, Map<String, Long>>,
) {
    companion object {
        const val START = "<START>"
        const val END = "<END>"

        /** Восстановление только из собственной сборки, без обучения на проверяемом тексте. */
        fun restore(contexts: Map<Context,Map<String,Long>>): LexemeSpectrum {
            require(contexts.isNotEmpty())
            val vocab = mutableMapOf<String,Long>()
            for ((ctx, counts) in contexts) {
                require(counts.isNotEmpty() && counts.values.all { it > 0 })
                if (ctx.previous2 == null) for ((token,n) in counts) {
                    if (token != END) vocab[token] = vocab.getOrDefault(token,0L) + n
                }
            }
            require(vocab.isNotEmpty())
            return LexemeSpectrum(vocab, contexts.mapValues { it.value.toMap() })
        }
    }

    data class Context(val previous2: String?, val previous: String)
    data class Candidate(val token: String, val count: Long)
    data class Prediction(val contextLength: Int, val candidates: List<Candidate>) {
        /** Бюджет вариантов фиксируем до факта. Если на границе ничья,
         * не решаем её по алфавиту и не подглядываем в продолжение. */
        fun shortlist(limit: Int): List<Candidate> {
            require(limit > 0)
            val outside = candidates.getOrNull(limit)?.count ?: return candidates
            return candidates.takeWhile { it.count > outside }
        }
        val observations: Long get() = candidates.sumOf { it.count }
        val expected: String? get() = candidates.firstOrNull()?.takeIf {
            candidates.getOrNull(1)?.count != it.count
        }?.token
    }
    enum class Comparison { MATCH, DEVIATION, TIE, UNKNOWN }
    data class Point(val index: Int, val context: Context, val prediction: Prediction, val actual: String, val comparison: Comparison)
    data class Score(val matches: Long = 0, val deviations: Long = 0, val ties: Long = 0, val unknown: Long = 0) {
        val total get() = matches + deviations + ties + unknown
        operator fun plus(other: Score) = Score(matches + other.matches, deviations + other.deviations,
            ties + other.ties, unknown + other.unknown)
    }

    fun lexemes(): List<Candidate> = ranked(vocabulary)
    fun contexts(): List<Pair<Context, List<Candidate>>> =
        transitions.entries.sortedWith(compareBy({ it.key.previous2 ?: "" }, { it.key.previous }))
            .map { it.key to ranked(it.value) }

    fun predict(previous2: String, previous: String): Prediction {
        transitions[Context(previous2, previous)]?.let { return Prediction(2, ranked(it)) }
        transitions[Context(null, previous)]?.let { return Prediction(1, ranked(it)) }
        return Prediction(0, emptyList())
    }

    /** Сначала ставка по только уже виденным токенам, затем сверка с фактом.
     * END — отдельный наблюдаемый шаг, не лексема исходного файла. */
    fun evaluate(unit: List<String>, onPoint: (Point) -> Unit = {}): Score {
        require(unit.isNotEmpty() && unit.none { it == START || it == END || it.isBlank() })
        var score = Score()
        var p2 = START
        var p1 = START
        for ((index, actual) in (unit + END).withIndex()) {
            val prediction = predict(p2, p1)
            val comparison = when {
                prediction.candidates.isEmpty() -> Comparison.UNKNOWN
                prediction.expected == null -> Comparison.TIE
                prediction.expected == actual -> Comparison.MATCH
                else -> Comparison.DEVIATION
            }
            onPoint(Point(index, Context(p2, p1), prediction, actual, comparison))
            score += when (comparison) {
                Comparison.MATCH -> Score(matches = 1)
                Comparison.DEVIATION -> Score(deviations = 1)
                Comparison.TIE -> Score(ties = 1)
                Comparison.UNKNOWN -> Score(unknown = 1)
            }
            p2 = p1
            p1 = actual
        }
        return score
    }

    private fun ranked(counts: Map<String, Long>) =
        counts.map { Candidate(it.key, it.value) }.sortedWith(compareByDescending<Candidate> { it.count }.thenBy { it.token })

    class Trainer {
        private val vocabulary = mutableMapOf<String, Long>()
        private val transitions = mutableMapOf<Context, MutableMap<String, Long>>()

        fun accept(unit: List<String>) {
            require(unit.isNotEmpty() && unit.none { it == START || it == END || it.isBlank() })
            var p2 = START
            var p1 = START
            for (token in unit + END) {
                if (token != END) vocabulary[token] = (vocabulary[token] ?: 0) + 1
                for (context in listOf(Context(p2, p1), Context(null, p1))) {
                    val counts = transitions.getOrPut(context) { mutableMapOf() }
                    counts[token] = (counts[token] ?: 0) + 1
                }
                p2 = p1
                p1 = token
            }
        }

        fun snapshot(): LexemeSpectrum =
            LexemeSpectrum(vocabulary.toMap(), transitions.mapValues { it.value.toMap() })
    }
}
