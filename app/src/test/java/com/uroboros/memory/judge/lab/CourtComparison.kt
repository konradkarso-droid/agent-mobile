package com.uroboros.memory.judge.lab

import com.uroboros.llm.LayerRead
import com.uroboros.memory.RiskTrigger
import com.uroboros.memory.SourceKind
import com.uroboros.memory.STOP_WORDS
import com.uroboros.memory.judge.DirectJudgeDirections
import com.uroboros.memory.judge.DirectSieve
import com.uroboros.memory.judge.JudgeRing
import com.uroboros.memory.judge.JudgeSieve
import com.uroboros.memory.judge.JudgeSieveDao
import com.uroboros.memory.judge.JudgeSieveRow
import com.uroboros.memory.judge.MemoryJudge
import com.uroboros.memory.judge.SieveDecision
import com.uroboros.memory.nav.LemmaDictionary
import com.uroboros.memory.nav.Meaning
import com.uroboros.memory.nav.MeaningVectors
import com.uroboros.memory.nav.SemanticFeatures
import com.uroboros.memory.nav.PersonForm
import java.time.YearMonth

internal typealias LayerReader = suspend (String, String, String, Int) -> LayerRead

/** Сравнение на одной учебной паре одного автора. Воспроизводим именно
 * сито и печатный суд. Даже если сито отбросило бы пару, в опыте интересны
 * обе цифры. Никакой связи с очередью или хранилищем Александра. */
internal class CourtComparison(
    dictionary: LemmaDictionary, vectors: MeaningVectors,
    internal val direction: DirectJudgeDirections.Parsed,
) {
    companion object {
        const val TRAINED = "a607b6650e887345c825ed8b3b9bc354742a6ae758366736ee90d464b0246c80"
        private val token = Regex("""[\p{L}]+""")
    }

    private val semantic = SemanticFeatures(vectors, dictionary)
    internal val shadow = ShadowCourt(dictionary)

    data class Theme(val ring: JudgeRing?, val similarity: Double?, val words: String?,
                     val sameNoun: Boolean, val bothFirstPerson: Boolean) {
        val extra get() = ring == null && similarity != null && similarity >= Meaning.NOUN_CLOSE
    }

    fun theme(a: String, b: String): Theme {
        fun nouns(text: String) = semantic.words(token.findAll(text.lowercase()).map { it.value }
            .filter { it.length >= 3 && it !in STOP_WORDS }.asIterable()).filter { it.noun }
        val left = nouns(a)
        val right = nouns(b)
        var best: Double? = null
        var words: String? = null
        for (x in left) for (y in right) {
            if (x.lemma != y.lemma && (x.vector == null || y.vector == null)) continue
            val score = semantic.score(x, y)
            if (score.isFinite() && (best == null || score > best)) {
                best = score
                words = "${x.surface} / ${y.surface}"
            }
        }
        fun firstPerson(text: String) = PersonForm.of(text).let {
            it.aboutSpeaker && !it.aboutAddressee && !it.unclear
        }
        val shared = left.any { x -> right.any { it.lemma == x.lemma } }
        return Theme(JudgeSieve.ring(a, b), best, words, shared,
            best != null && best >= Meaning.NOUN_CLOSE && !shared && firstPerson(a) && firstPerson(b))
    }

    data class Result(
        val theme: Theme?,
        val fast: SieveDecision? = null,
        val row: JudgeSieveRow? = null,
        val trained: Boolean = false,
        val judgement: MemoryJudge.Judgement? = null,
        val reading: ShadowCourt.Reading? = null,
        val stop: String? = null,
        val timeQuestion: String? = null,
        val person: PersonReview.Note? = null,
    ) {
        val missed get() = fast is SieveDecision.Drop && judgement?.verdict == MemoryJudge.Verdict.DISPUTE
        val uncertain get() = judgement?.let {
            it.verdict == MemoryJudge.Verdict.NO_DISPUTE && (it.forward == '4' || it.backward == '4')
        } == true
    }

    /** Модель предоставляет вызывающий стенд в пределах уже разрешённого
     * сеанса. Отмена и ошибка вызова выходят наружу без повторной генерации. */
    suspend fun compare(
        a: String, b: String, month: YearMonth, model: String?, llm: MemoryJudge.Llm?,
        read: LayerReader? = null,
    ): Result {
        if (listOf(a, b).any { text -> text.isBlank() || text.length > 1500 ||
                text.any { it.isISOControl() || it == '\u2028' || it == '\u2029' } ||
                "<|" in text || "|>" in text || "Запись А:" in text || "Запись Б:" in text || "Ответ:" in text })
            return Result(null, stop = "Нужны две отдельные записи до 1500 знаков без разметки судьи.")
        if (RiskTrigger.assertsNothing(a) || RiskTrigger.assertsNothing(b))
            return Result(null, stop = "Вопрос, просьба или приветствие без утверждения.")
        val theme = theme(a, b)
        if (llm == null) return Result(theme, stop = "Нет ответа модели. Вердикта нет.")
        val first = CourtStudy.row(1, a)
        val second = CourtStudy.row(2, b)
        val scratch = Scratch()
        val trained = model == TRAINED
        val fast = when {
            read == null -> null
            model != TRAINED && model != ForkMeter.MODEL -> SieveDecision.Off("неизвестные веса")
            else -> DirectSieve(direction, scratch, model, read).decide(first, second)
        }
        if (fast is SieveDecision.Stop) return Result(theme, fast, stop = "Остановка при чтении слоя. ${fast.end}")
        val judgement = MemoryJudge.judge(llm, a, b)
        return explain(Result(theme, fast, scratch.row, trained, judgement), a, b, month, false)
    }

    /** Повтор меняет только известного автора второй фразы. Сам запрос
     * MemoryJudge содержит лишь текст. Новых вызовов модели здесь нет. */
    fun explain(result: Result, a: String, b: String, month: YearMonth, reply: Boolean): Result {
        val judgement = result.judgement ?: return result
        val first = CourtStudy.row(1, a)
        val second = if (reply) CourtStudy.row(2, b).copy(source = SourceKind.AGENT_INFERRED.name)
            else CourtStudy.row(2, b)
        val votes = "${judgement.forward}${judgement.backward}"
        val dispute = judgement.verdict == MemoryJudge.Verdict.DISPUTE
        return result.copy(
            reading = if (result.uncertain) shadow.read(first, second, votes, month) else null,
            timeQuestion = if (dispute) shadow.timeChallenge(first, second, month) else null,
            person = shadow.personNote(first, second, votes),
        )
    }

    /** В серии известен один день записи. Из обычной памяти эту гарантию не получаем. */
    fun context(result: Result, a: String, b: String, reply: Boolean): List<ContextReview.Axis> {
        val vote = result.judgement ?: return emptyList()
        val second = CourtStudy.row(2, b)
        return shadow.questions(CourtStudy.row(1, a),
            if (reply) second.copy(source = SourceKind.AGENT_INFERRED.name) else second,
            "${vote.forward}${vote.backward}", sameDay = true)
    }

    /** На каждый вызов своя пустая ячейка. Из неё нельзя получить старое решение. */
    internal class Scratch : JudgeSieveDao {
        var row: JudgeSieveRow? = null
        override suspend fun putRow(row: JudgeSieveRow) { check(this.row == null); this.row = row }
        override suspend fun get(firstId: Long, secondId: Long, fingerprint: String) = null
        override suspend fun countFor(fingerprint: String) = if (row?.sieveFingerprint == fingerprint) 1 else 0
        override suspend fun passedForward(fingerprint: String, threshold: Double): Int =
            error("счёт архива не должен вызываться при проверке пары")
        override suspend fun countDropped(fingerprint: String) = if (row?.kept == false) countFor(fingerprint) else 0
        override suspend fun forgetOtherSieves(fingerprint: String) = 0
        override suspend fun forgetSievesOfDeletedStickers() = 0
        override suspend fun carry(from: String, to: String) = 0
    }
}
