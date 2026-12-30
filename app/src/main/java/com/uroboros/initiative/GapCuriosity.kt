package com.uroboros.initiative

import com.uroboros.llm.ConversationJournal
import com.uroboros.llm.ReplyLanguage
import com.uroboros.memory.DolmenCircle
import com.uroboros.memory.nav.LemmaHolder

/**
 * Любопытство разрыва: чем дольше не говорили, тем больше неизвестного — что
 * изменилось у собеседника с прошлого раза. Давление растёт само, со временем,
 * и поэтому не пересыхает, как пересыхают сны. Чистая логика; входы собирает
 * [GapSource].
 *
 * ПОРОГ ЗАВИСИТ ОТ ТОГО, ЕСТЬ ЛИ ТЕМА, И ОТ ТОГО, У КОГО ХОД:
 *  - у прошлого разговора есть тема (слова реплик собеседника,
 *    DolmenCircle.themeWords) и ход остался у агента (InitiativeHolder) —
 *    [AGENT_MOVE_MS]: разговор оборвался на агенте, продолжить естественно ему;
 *  - тема есть, ход у собеседника — [TOPIC_MS];
 *  - темы нет — [NO_TOPIC_MS]: спросить можно только «что нового».
 * Числа объявлены, не подобраны; проверять по строке «Первым:» и счёту
 * «Первым за сутки».
 *
 * НЕ ЧАЩЕ РАЗА ЗА МОЛЧАНИЕ: это общее условие «одно сообщение без ответа»
 * (InitiativeDecision), здесь не повторяется.
 *
 * ТЕМА — НЕ ФАКТ. Строка называет слова прошлого разговора как то, о чём
 * говорили, а не как сказанное о собеседнике: «говорили о рубанке» — не «ты
 * любишь рубанок». Как спросить, решает модель.
 *
 * ЧЕГО НЕ УМЕЕТ:
 *  - тема — по словам реплик, а не по смыслу; служебные слова отсекаются тем
 *    же списком, что у отбора памяти;
 *  - не знает, изменилось ли у собеседника что-то на самом деле;
 *  - молчание считается от последней реплики собеседника, а не от того, когда
 *    он последний раз открывал экран.
 */
object GapCuriosity {

    /** Тема есть, ход у агента. Объявленное число. */
    const val AGENT_MOVE_MS = 6L * 60 * 60 * 1000

    /** Тема есть, ход у собеседника. Объявленное число. */
    const val TOPIC_MS = 12L * 60 * 60 * 1000

    /** Темы нет. Объявленное число. */
    const val NO_TOPIC_MS = 24L * 60 * 60 * 1000

    /** Сколько слов темы называть модели. Объявленное число. */
    const val TOPIC_WORDS = 3

    sealed class Decision {
        /** Спросить; [line] — строка модели, [what] — о чём, для прибора. */
        data class Ask(val line: String, val what: String) : Decision()

        /** Не спрашивать; [reason] — почему, словами для прибора. */
        data class Refuse(val reason: String) : Decision()
    }

    /** Слова темы прошлого разговора; пусто — темы нет. */
    fun topic(lastTalk: List<ConversationJournal.Turn>): List<String> =
        DolmenCircle.themeWords(lastTalk.map { it.question }, emptyList(), LemmaHolder.loaded).take(TOPIC_WORDS)

    /** Порог молчания (описание объекта). */
    fun threshold(hasTopic: Boolean, agentHasMove: Boolean): Long = when {
        !hasTopic -> NO_TOPIC_MS
        agentHasMove -> AGENT_MOVE_MS
        else -> TOPIC_MS
    }

    /**
     * @param silenceMs сколько молчит собеседник; null — ещё не писал.
     * @param lastTalk ходы прошлого разговора в порядке ленты.
     */
    fun decide(silenceMs: Long?, lastTalk: List<ConversationJournal.Turn>): Decision {
        if (silenceMs == null) return Decision.Refuse("разрыв — собеседник ещё не писал")
        val words = topic(lastTalk)
        val agentMove = InitiativeHolder.read(lastTalk)?.holder == InitiativeHolder.Holder.AGENT
        val need = threshold(words.isNotEmpty(), agentMove)
        if (silenceMs < need) {
            val kind = when {
                words.isEmpty() -> "темы нет"
                agentMove -> "тема есть, ход у агента"
                else -> "тема есть, ход у собеседника"
            }
            return Decision.Refuse("разрыв — молчание ${hours(silenceMs)} ч из ${hours(need)} ($kind)")
        }
        return Decision.Ask(line(words), if (words.isEmpty()) "что нового" else "разрыв: ${words.joinToString(", ")}")
    }

    /** Часы определяют допуск. Упоминание темы не объявляет её последним контактом во всех каналах. */
    private fun line(words: List<String>): String {
        val about = if (words.isEmpty()) "" else "В приложении говорили о: ${words.joinToString(", ") { "«$it»" }}. "
        return "${about}Спроси одним вопросом, что нового у собеседника. Оставь время за рамками вопроса."
    }

    private val space = Regex("""\s+""")
    private val boundary = Regex("""(?<=[.!?;])\s+|[\r\n]+""")
    private val salutation = Regex("""(?:привет|здравствуй(?:те)?|hi|hello|hey)[!.]*""")
    private fun phrase(pattern: String) = Regex("""(?<!\p{L})(?:$pattern)(?!\p{L})""")

    private val duration = phrase(
        """полу?\s*[-–]?\s*(?:год\p{L}*|месяц\p{L}*|дня|час\p{L}*)|года?|годами|лет|месяц\p{L}*|недел\p{L}*|суток|сутки|""" +
        """день|дн(?:я|ей|и|ями)|час(?:а|ов|ы|ами)?|минут\p{L}*|давно|давненько|долго|вечность|вчера|позавчера|""" +
        """с (?:января|февраля|марта|апреля|мая|июня|июля|августа|сентября|октября|ноября|декабря|\d{4})|""" +
        """\d{1,2}[./-]\d{1,2}[./-]\d{2,4}|years?|months?|weeks?|days?|hours?|minutes?|ages|forever|yesterday|since|long time|""" +
        """\d+\s*(?:ч|мес|мин|нед|hrs?|mins?)"""
    )
    private val conversation = phrase(
        """не\s+(?:говор|разговар|обща|переписыва|видел|слыш|связыва|болта|писа|пиш|выход\p{L}* на связь)\p{L}*|""" +
        """молча\p{L}*|тишин\p{L}*|без связи|(?:последн|прошл)\p{L}* (?:\p{L}+ )?(?:разговор|бесед|контакт|сообщени|общени|раз(?!\p{L}))\p{L}*|""" +
        """(?:last |haven['’]t |not |since we )(?:\p{L}+ )?(?:talk|spoke|chat|heard|seen|messag|wrote|contact)\p{L}*|silence|no see"""
    )

    /**
     * Только для хода первым. У нас есть отметка приёма в двух местах, но нет
     * доказательства отсутствия разговора везде. Поэтому даже при долгой паузе
     * общий вопрос обходится без срока. У других поводов проверяем сочетание
     * срока с утверждением о разрыве, сохраняя сроки работы и обещаний.
     * Это проверка распространённых оборотов, не разбор произвольного пересказа.
     */
    fun forPublication(answer: String, gapQuestion: Boolean): String {
        fun normalize(part: String) = part.trim().lowercase().replace('ё', 'е').replace(space, " ")
        val text = normalize(answer)
        if (gapQuestion) {
            if (!duration.containsMatchIn(text) && !conversation.containsMatchIn(text)) return answer
        } else {
            // Отчёт или обещание после ошибочного приветствия не должны исчезнуть.
            val parts = answer.split(boundary)
            val rest = parts.filterNot { part ->
                val sentence = normalize(part)
                duration.containsMatchIn(sentence) && conversation.containsMatchIn(sentence)
            }
            if (rest.size == parts.size) return answer
            val useful = rest.filterNot { normalize(it).let { line ->
                line.isEmpty() || salutation.matches(line) || "за это время" in line || "in that time" in line
            } }
            if (useful.isNotEmpty()) return useful.joinToString(" ")
        }
        return if (ReplyLanguage.english(answer)) "Hi! What's new with you?" else "Привет! Что у тебя нового?"
    }

    private fun hours(ms: Long): Long = ms.coerceAtLeast(0) / (60L * 60 * 1000)
}
