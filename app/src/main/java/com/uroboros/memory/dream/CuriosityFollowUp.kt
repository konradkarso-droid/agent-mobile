package com.uroboros.memory.dream

import com.uroboros.util.TextFold
import com.uroboros.memory.RiskTrigger
import com.uroboros.memory.SentenceKind
import com.uroboros.memory.Sentences
import com.uroboros.memory.desk.Promises
import com.uroboros.memory.nav.ForeignSpeech
import com.uroboros.memory.nav.SemanticFeatures

/** Дополнительные поводы: в разговоре сверить старое обещание, после поиска предложить следующий ход. */
internal object CuriosityFollowUp {
    const val SCREEN = "screen"

    fun ownSpeech(text: String) = ForeignSpeech.ofRecord(text).all { it.kind == ForeignSpeech.Kind.OWN }

    fun mayAsk(reply: String, previousAnswer: String?): Boolean =
        CuriosityAsk.replyRefusal(reply, previousAnswer) == null &&
            ownSpeech(reply) &&
            Sentences.split(reply).any { SentenceKind.of(it).kind == SentenceKind.Kind.STATEMENT }

    // От темы до предложения нужны две независимые опоры. Код сборки
    // должен подтвердить пути, а владелец сам должен назвать затруднение.
    enum class Check(val owner: String, val helper: String, val subject: Regex, val example: String) {
        REPAIR("ForgeRepair", "rejection", Regex("""(?<!\p{L})(?:ремонт|правк|исправл|черновик)"""),
            "Сравнить допустимую замену с повтором исходного черновика. Повтор должен получить отказ."),
        SPEAKER("Coordinates", "aboutOf", Regex("""(?<!\p{L})(?:автор(?:а|ов|ом)?(?!\p{L})|говорящ|местоимени|кто сказал|персон[уыа]|меня с собой)"""),
            "Поменять говорящего при том же тексте от первого лица и проверить, о ком получилась запись."),
        QUOTE("ForeignSpeech", "ofRecord", Regex("""цитат|пересказ|чуж\p{L}* (?:реч|слов)"""),
            "Сравнить собственные слова и те же слова в цитате. В цитате проверить автора.")
    }

    private fun words(options: String) = Regex("""(?<![\p{L}\d_])(?:$options)(?![\p{L}\d_])""")

    private val agent = words("""кузниц\p{L}*|александр|агент|ты|твой|твоя|тебя""")
    private val code = words("""кузниц\p{L}*|черновик\p{L}*|код(?:а|е|ом|у)?|kotlin|котлин\p{L}*""")
    private val trouble = words("""(?:пута|ошиба|ошибк|сбо|застр|лома)\p{L}*|неверно|неправильно|""" +
        """не (?:работа|различа|видит|видишь|удается)\p{L}*""")
    private val repeated = words("опять|снова|постоянно|повторно|по-прежнему")
    private val refuse = words("""не (?:пута|ошиба|предлагай|проверяй|меняй|исправляй|смотри|исследуй|трогай|делай|запускай)\p{L}*|""" +
        """без ошиб\p{L}*|ошибок нет|не надо|не нужно|не хочу|уже нет|больше не|""" +
        """(?:перестал|исчез|устран|исправлен)\p{L}*""")

    /** Объявленная шкала, не оценка вероятности. Оценка прошлой подсказки
     * меняет порог только для той же способности. Снять запрет она не может. */
    fun interest(text: String, previous: String?, recent: List<String>, weight: (Check) -> Int): Check? {
        fun problem(line: String, after: String?): Check? {
            if (line.length !in 1..com.uroboros.initiative.LocalTools.SCAN_LIMIT || line.any { it in "\n?«»\"“”`" } || "://" in line) return null
            val phrase = TextFold.fold(line)
            if (!agent.containsMatchIn(phrase) || !trouble.containsMatchIn(phrase) ||
                refuse.containsMatchIn(phrase) || !mayAsk(line, after)) return null
            val topic = Check.entries.singleOrNull { it.subject.containsMatchIn(phrase) } ?: return null
            if (topic == Check.REPAIR && !code.containsMatchIn(phrase))
                return null
            return topic
        }
        val topic = problem(text, previous) ?: return null
        val recurrence = repeated.containsMatchIn(TextFold.fold(text)) ||
            recent.takeLast(4).any { problem(it, null) == topic }
        val score = (if (recurrence) 1 else 0) + weight(topic).coerceIn(-1, 1)
        return topic.takeIf { score >= 1 }
    }

    /**
     * Предмет должен совпасть с репликой и с тем, о чём просили в исходном ходе.
     * Близость слов позволяет предложить сверку. Фактическое исполнение из неё не следует.
     */
    fun promise(
        reply: String, previousAnswer: String?, promises: List<Promises.Promise>,
        now: Long, semantic: SemanticFeatures? = SemanticFeatures.available(), seen: (Promises.Promise) -> Boolean,
    ): Promises.Promise? {
        if (!mayAsk(reply, previousAnswer)) return null
        val topic = RiskTrigger.significantStems(reply)
        if (topic.size < 2) return null
        val replyWords by lazy { semantic?.words(topicWords(reply)).orEmpty() }
        return promises.firstOrNull { promise ->
            val asked = promise.asked ?: return@firstOrNull false
            val age = now - promise.at
            if (age !in MIN_AGE_MS..Promises.TERM_MS || promise.together) return@firstOrNull false
            val shared = RiskTrigger.significantStems(promise.sentence).intersect(RiskTrigger.significantStems(asked))
            if (seen(promise)) return@firstOrNull false
            if (topic.count { it in shared } >= 2) return@firstOrNull true
            if (semantic == null) return@firstOrNull false
            val original = semantic.words(topicWords(asked))
            val promised = semantic.words(topicWords(promise.sentence))
            // Две разные опоры темы. Один расплывчатый синоним недостаточен.
            val usedPromise = mutableSetOf<String>()
            val usedReply = mutableSetOf<String>()
            original.count { anchor ->
                val before = promised.firstOrNull {
                    it.lemma !in usedPromise && semantic.score(anchor, it) >= TOPIC_SIMILARITY
                } ?: return@count false
                val now = replyWords.firstOrNull {
                    it.lemma !in usedReply && semantic.score(anchor, it) >= TOPIC_SIMILARITY
                } ?: return@count false
                usedPromise.add(before.lemma)
                usedReply.add(now.lemma)
                true
            } >= 2
        }
    }

    private fun topicWords(text: String): List<String> = RiskTrigger.significantWords(text).values.flatten()
    private const val TOPIC_SIMILARITY = 0.56

    fun promiseLine(promise: Promises.Promise): String {
        val words = promise.sentence.replace(Regex("""[\r\n\[\]«»]"""), " ").trim()
            .take(200).trimEnd { it.isHighSurrogate() }
        return "По теме реплики на доске есть моё обещание «$words». " +
            "Если уместно, предложи сверить, где мы остановились. Об исполнении пока нет подтверждения."
    }

    /** Только предложение после завершённого поиска с наблюдаемым пробелом в выдаче. */
    fun afterSearch(usableSources: Boolean, hits: Int, sourceSpecified: Boolean): String? =
        if (!usableSources || hits > 0) null
        else if (sourceSpecified) "Можно расширить поиск по этой теме и посмотреть другие источники."
        else "Можно уточнить тему другими словами или указать конкретный источник."

    // Объявленная пауза: позднее возвращение к теме, а не повтор только что данного обещания.
    internal const val MIN_AGE_MS = 60 * 60_000L
}
