package com.uroboros.memory.dream

import com.uroboros.util.TextFold
import com.uroboros.will.forge.RepairMirror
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

    enum class PromiseMark { NEW, SEEN, UNRESOLVED }

    data class PromiseChoice(val promise: Promises.Promise?, val changed: Boolean = false) {
        val reason get() = when {
            !changed -> null
            promise == null -> "Сверка без итога, нет новой детали для вопроса"
            else -> "После сверки нет итога, выбрано другое обещание по новой детали"
        }
    }

    /** Личные сверки не меняют инициативу в чатах. */
    fun screenPromise(
        reply: String, previousAnswer: String?, promises: List<Promises.Promise>,
        now: Long, semantic: SemanticFeatures? = SemanticFeatures.available(), mark: (Promises.Promise) -> PromiseMark,
    ): PromiseChoice = choose(reply, previousAnswer, promises, now, semantic) {
        if (it.to == null) mark(it) else PromiseMark.SEEN
    }

    /**
     * Предмет должен совпасть с репликой и с тем, о чём просили в исходном ходе.
     * Близость слов позволяет предложить сверку. Фактическое исполнение из неё не следует.
     */
    fun promise(
        reply: String, previousAnswer: String?, promises: List<Promises.Promise>,
        now: Long, semantic: SemanticFeatures? = SemanticFeatures.available(), seen: (Promises.Promise) -> Boolean,
    ): Promises.Promise? = choose(reply, previousAnswer, promises, now, semantic) {
        if (seen(it)) PromiseMark.SEEN else PromiseMark.NEW
    }.promise

    private fun choose(
        reply: String, previousAnswer: String?, promises: List<Promises.Promise>,
        now: Long, semantic: SemanticFeatures?, mark: (Promises.Promise) -> PromiseMark,
    ): PromiseChoice {
        if (!mayAsk(reply, previousAnswer)) return PromiseChoice(null)
        val topic = RiskTrigger.significantStems(reply)
        if (topic.size < 2) return PromiseChoice(null)
        val replyWords by lazy { semantic?.words(topicWords(reply)).orEmpty() }
        fun similar(asked: String, promise: Promises.Promise): Boolean {
            if (semantic == null) return false
            val original = semantic.words(topicWords(asked))
            val promised = semantic.words(topicWords(promise.sentence))
            // Две разные опоры темы. Один расплывчатый синоним недостаточен.
            val usedPromise = mutableSetOf<String>()
            val usedReply = mutableSetOf<String>()
            return original.count { anchor ->
                val before = promised.firstOrNull {
                    it.lemma !in usedPromise && semantic.score(anchor, it) >= TOPIC_SIMILARITY
                } ?: return@count false
                val current = replyWords.firstOrNull {
                    it.lemma !in usedReply && semantic.score(anchor, it) >= TOPIC_SIMILARITY
                } ?: return@count false
                usedPromise.add(before.lemma)
                usedReply.add(current.lemma)
                true
            } >= 2
        }

        // Доска идёт от новых к старым. Если свежий вопрос по этой теме
        // остался без ясного итога, старую запись поднимаем лишь по новой
        // детали сразу в трёх текстах. Статус соседних обещаний не меняем.
        var unresolved: Set<String>? = null
        for (promise in promises) {
            val asked = promise.asked?.takeIf { it.isNotBlank() } ?: continue
            if (now - promise.at !in MIN_AGE_MS..Promises.TERM_MS || promise.together) continue
            val state = mark(promise)
            if (state == PromiseMark.SEEN) continue
            val shared = RiskTrigger.significantStems(promise.sentence)
                .intersect(RiskTrigger.significantStems(asked)).intersect(topic)
            val earlier = unresolved
            if (earlier != null) {
                if (shared.size < 2) continue
                if (state == PromiseMark.UNRESOLVED) unresolved = earlier + shared
                else if (shared.any { it !in earlier }) return PromiseChoice(promise, changed = true)
                continue
            }
            if (shared.size < 2 && !similar(asked, promise)) continue
            if (state == PromiseMark.NEW) return PromiseChoice(promise)
            unresolved = shared
        }
        return PromiseChoice(null, changed = unresolved != null)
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


/** Прогноз только для прямого вопроса с личной доски. Два одинаковых
 * явных ответа подряд — объявленный минимум для ставки. Уточнения и
 * молчание не становятся голосами. Прогноз не участвует в закрытии. */
internal object PromiseMirror {
    enum class Fact(val confirmed: Boolean?) {
        WAIT(null), UNCLEAR(null), DONE(true), RELEASED(false)
    }

    data class Entry(val id: String, val at: Long, val prediction: Boolean?, val fact: Fact = Fact.WAIT)

    fun forecast(recent: List<Entry>): Boolean? {
        val known = recent.filter { it.fact.confirmed != null }.sortedByDescending { it.at }.take(2)
        return known.firstOrNull()?.fact?.confirmed?.takeIf {
            known.size == 2 && known[0].at != known[1].at && it == known[1].fact.confirmed
        }
    }

    fun line(recent: List<Entry>): String {
        if (recent.isEmpty()) return "Обещания · прямых сверок пока нет"
        val checked = recent.filter { it.fact.confirmed != null }.map {
            RepairMirror.Check(it.prediction, it.fact.confirmed).verdict
        }
        return "Обещания · жду ответа ${recent.count { it.fact == Fact.WAIT }}, " +
            "неясно ${recent.count { it.fact == Fact.UNCLEAR }}, " +
            "выполнено со слов владельца ${recent.count { it.fact == Fact.DONE }}, " +
            "снято ${recent.count { it.fact == Fact.RELEASED }}. " +
            "Прогноз · совпало ${checked.count { it == "MATCH" }}, " +
            "промахов ${checked.count { it == "MISS" }}, без прогноза ${checked.count { it == "ABSTAIN" }}"
    }
}
