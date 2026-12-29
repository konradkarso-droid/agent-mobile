package com.uroboros.llm

import com.uroboros.memory.ProvenanceLabels
import com.uroboros.memory.Sentences
import com.uroboros.memory.nav.Episodes
import com.uroboros.util.TextFold

/**
 * Перехват повтора: готовый ответ агента повторяет его же прошлый ответ —
 * решить, нужна ли вторая попытка и без каких ходов её собирать.
 * Чистая логика — без Android и без состояния, чтобы закрепляться тестами.
 *
 * ПОЧЕМУ ВТОРАЯ ПОПЫТКА БЕЗ ОБРАЗЦА, А НЕ ПРОСТО ЗАНОВО. Малая модель
 * копирует ближайший готовый текст — свой прошлый ответ. Та же лента с другим
 * зерном даёт ту же копию; служебная строка «ты повторился» рождает эхо самой
 * строки (см. [ConversationJournal.composeUserContent]). Меняется то, что
 * модель видит: ход, чей ответ скопирован, выкидывается из запроса целиком
 * ([ConversationJournal.messagesFor], `without`). Сама лента не меняется.
 *
 * ОБРАЗЕЦ — И ЗАПИСЬ СВОЕЙ РЕЧИ. Прошлый ответ агента приходит не только
 * ходом ленты, но и записью памяти этого хода «Я говорил …: «…»»
 * ([ownSpeech]). Рядом с записью реплики владельца, на которую он тогда
 * отвечал, такая запись складывается в готовый кусок прошлого разговора, и
 * модель проигрывает свою реплику заново слово в слово. Мера та же, сверка —
 * с текстом в кавычках; вторая попытка — без скопированной строки
 * вспоминания ([recallWithout]). Строки сверяются только своей речи: пересказ
 * записи о мире или слов владельца — законный ответ (см. [EchoCheck]).
 *
 * МЕРА — ПРИБОРА ЭХА ([EchoCheck]): те же предложения, основы, доля и те же
 * три прошлых ответа. Своей меры здесь нет намеренно: строка «Эхо:» на
 * экране и решение о перехвате должны говорить об одном.
 *
 * ПЕРЕХВАТ — ТОЛЬКО КОГДА ПОВТОР НЕСЁТ ОТВЕТ. Повторённые предложения должны
 * нести не меньше [EchoCheck.INTERCEPT_SHARE] основ ответа: короткое
 * подтверждение уже сказанного внутри ответа по делу — не копия ответа, и
 * вторая попытка стоит дорого (у модели с Mamba-слоями — пересчёт всей ленты).
 *
 * ЧЕГО НЕ УМЕЕТ:
 *  - мера — основы слов, а не смысл. Законный пересказ своего прошлого ответа
 *    с теми же словами будет перехвачен; перефраз без общих слов — нет;
 *  - копия записи своей речи ловится, только если запись подана на этом
 *    ходе: в ленту прошлых ходов записи не подаются вовсе;
 *  - образец ищется только среди трёх последних ходов, поэтому выкидывается
 *    всегда близкое к концу ленты и пересчёт короткий. Копия ответа,
 *    стоящего дальше, не ловится вовсе (как и строкой «Эхо:»);
 *  - не лечит ход, где модели нечего сказать иначе: без образца она находит
 *    другой готовый текст. Поэтому вторая попытка одна, а что делать, если
 *    и она повтор, решает вызывающий;
 *  - предложение кончается знаком конца и пробелом (см. [Sentences]);
 *    последнее предложение законченным становится только с концом ответа,
 *    поэтому проверяется готовый ответ, а не пишущийся.
 */
object EchoIntercept {

    // Читаем всю просьбу. «Повтори поиск», цитата, отрицание и просьба о
    // другой подаче не разрешают вернуть старый ответ. Не угадываем
    // предмет по голому «ещё раз». Граница длины объявлена.
    private val request = Regex(
        """(?:(?:пожалуйста|please),? )?(?:""" +
            """(?:повтори(?:те)?|можешь повторить|можете повторить)(?:,? пожалуйста,?)? """ +
            """(?:дословно(?: (?:свой )?(?:(?:последний|предыдущий) )?ответ)?|""" +
            """(?:свой |свой последний |свой предыдущий |последний |предыдущий )?ответ(?: дословно)?|что ты (?:только что )?сказал)|""" +
            """(?:(?:can|could) you )?(?:please )?repeat (?:your (?:last |previous )?(?:answer|reply)|what you just said)(?: verbatim)?""" +
            """)(?:,? (?:пожалуйста|please))?[.!?]?"""
    )

    internal fun asksForLast(question: String): Boolean =
        question.length <= 120 && request.matches(TextFold.fold(question.trim()))

    /** Пригодный образец — уже показанный ответ в текущей личной беседе.
     * Это только образец для сравнения. Сам по себе в выдачу не попадает. */
    internal fun screenTarget(last: ConversationJournal.Turn?, question: String, now: Long): String? {
        if (last == null || last.at == null || last.question.isBlank() || last.agentContent.isBlank() ||
            now < last.at || Episodes.startsNew(last.at, now, false) || !asksForLast(question)) return null
        return last.agentContent
    }

    internal fun exact(answer: String, requested: String?): Boolean =
        requested != null && answer.trim() == requested.trim()

    /**
     * Нужна вторая попытка. [sentence] — первое предложение ответа, найденное
     * повтором (для прибора на экране); [without] — номера ходов ленты, в
     * чьих ответах найдены повторённые предложения, — их нет в запросе
     * второй попытки; [withoutRecall] — строки вспоминания своей речи, в чьих
     * кавычках найдены повторённые предложения, — их нет во вспоминании второй
     * попытки. Хотя бы одно из двух не пусто: повтор всегда где-то найден.
     */
    data class Retry(val sentence: String, val without: Set<Int>, val withoutRecall: Set<String> = emptySet())

    /**
     * Повтор себя в готовом ответе, или null — перехватывать нечего.
     *
     * @param answer готовый ответ, ещё не легший в ленту.
     * @param question реплика владельца этого хода (для меры, как у [EchoCheck.check]).
     * @param history ходы ленты ДО этого ответа, от старых к новым.
     * @param ownSpeech строки вспоминания этого хода со своей речью ([ownSpeech]).
     * @param requested последний ответ, который этот собеседник явно попросил повторить.
     * Лишь дословное совпадение снимает перехват. Прочие проверки лестницы остаются.
     */
    fun decide(
        answer: String,
        question: String,
        history: List<ConversationJournal.Turn>,
        ownSpeech: List<String> = emptyList(),
        requested: String? = null,
    ): Retry? {
        if (exact(answer, requested) && history.lastOrNull()?.agentContent == requested && asksForLast(question)) return null
        val recent = EchoCheck.recentIndices(history)
        val quoted = ownSpeech.map { it to quoteOf(it) }
        if (recent.isEmpty() && quoted.isEmpty()) return null
        val earlier = recent.map { history[it].agentContent } + quoted.map { it.second }
        if (EchoCheck.check(answer, question, earlier).selfRepeat == null) return null
        // Ответ режется так же, как в EchoCheck.check, и каждое предложение
        // меряется той же мерой: образцом считается ход, где нашлось хоть одно
        // повторённое предложение, а не только первое.
        val repeated = Sentences.split(answer).filter {
            EchoCheck.check(it, question, earlier).selfRepeat != null
        }
        val without = recent.filter { index ->
            repeated.any { EchoCheck.check(it, question, listOf(history[index].agentContent)).selfRepeat != null }
        }.toSet()
        val withoutRecall = quoted.filter { (_, quote) ->
            repeated.any { EchoCheck.check(it, question, listOf(quote)).selfRepeat != null }
        }.map { it.first }.toSet()
        // Пусто быть не может: повтор найден в одном из этих же текстов. Если
        // разрезка разошлась с EchoCheck.check — перехватывать не на чем.
        if (repeated.isEmpty() || (without.isEmpty() && withoutRecall.isEmpty())) return null
        if (EchoCheck.share(answer, repeated) < EchoCheck.INTERCEPT_SHARE) return null
        return Retry(repeated.first(), without, withoutRecall)
    }

    /**
     * Строки вспоминания [recall] со своей речью агента — записи, поданные
     * формой ProvenanceLabels.OWN_SPEECH_FOR_MODEL. Порядок — как во вспоминании.
     */
    fun ownSpeech(recall: String?): List<String> =
        recall?.lines()?.filter { it.startsWith(ProvenanceLabels.OWN_SPEECH_FOR_MODEL) }.orEmpty()

    /** Вспоминание без строк [lines]; null — от него ничего не осталось. */
    fun recallWithout(recall: String?, lines: Set<String>): String? {
        if (recall == null || lines.isEmpty()) return recall
        return recall.lines().filterNot { it in lines }.joinToString("\n").takeIf { it.isNotBlank() }
    }

    /** Сказанное в записи своей речи — текст в кавычках, без подписи «Я говорил …». */
    fun quoteOf(line: String): String {
        val open = line.indexOf('«')
        val close = line.lastIndexOf('»')
        return if (open >= 0 && close > open) line.substring(open + 1, close) else line
    }
}

/**
 * Теневая проверка в приложении. Гипотеза из опыта Кузницы: неудачная
 * попытка и ошибка, оставшаяся в ленте, по-разному предсказывают следующий
 * ход. Ничего не подставляет в запрос, не просит повторной генерации.
 * Измеряем ровно эхо ленты, без записей памяти и проверки истинности.
 */
internal class EchoForecast {
    enum class Past { CLEAR, KEPT, REPLACED, BOTH, REQUEST }
    private class Count(var total: Long = 0, var first: Long = 0, var kept: Long = 0)
    private val counts = Past.entries.associateWith { Count() }
    private var forecasts = 0L
    private var forecastNs = 0L
    private var checkNs = 0L
    private var failures = 0L

    // Ни одна строка не переживает ход в приборе. Для трёх последних
    // ответов нужны ещё три, с которыми их сравнивали. Пауза обрывает
    // окно, недатированные старые ходы не смешиваем с измеряемыми.
    fun before(history: List<ConversationJournal.Turn>, question: String, now: Long): Past? {
        if (question.isBlank()) return null
        val start = System.nanoTime()
        return try {
            if (EchoIntercept.screenTarget(history.lastOrNull(), question, now) != null) return Past.REQUEST
            val depth = EchoCheck.EARLIER_ANSWERS
            var later = now
            val window = ArrayList<ConversationJournal.Turn>(depth * 2)
            for (i in history.indices.reversed()) {
                val turn = history[i]
                if (turn.isLegacyHome) continue
                val at = turn.at ?: return null
                if (Episodes.startsNew(at, later, false)) break
                window += turn
                later = at
                if (window.size == depth * 2) break
            }
            if (window.isEmpty()) return null
            window.reverse()
            var kept = false
            var replaced = false
            for (i in maxOf(1, window.size - depth) until window.size) {
                val turn = window[i]
                val prior = window.subList(0, i)
                val target = EchoIntercept.screenTarget(prior.last(), turn.question, turn.at ?: return null)
                if (!kept && EchoIntercept.decide(turn.agentContent, turn.question, prior, requested = target) != null)
                    kept = true
                val rejected = turn.rejected
                if (!replaced && rejected != null && EchoIntercept.decide(rejected, turn.question, prior, requested = target) != null)
                    replaced = true
            }
            when {
                kept && replaced -> Past.BOTH
                kept -> Past.KEPT
                replaced -> Past.REPLACED
                else -> Past.CLEAR
            }
        } catch (_: Exception) {
            synchronized(this) { failures++ }
            null
        } finally {
            synchronized(this) {
                forecasts++
                forecastNs += System.nanoTime() - start
            }
        }
    }

    /** Только после закрытия хода. Оба ответа меряем по той же ленте,
     * что видел первый проход, включая исходные номера после снятия. */
    fun after(past: Past?, history: List<ConversationJournal.Turn>, question: String, first: String, kept: String) {
        if (past == null) return
        val start = System.nanoTime()
        try {
            fun hit(text: String): Boolean = if (past == Past.REQUEST)
                EchoIntercept.exact(text, history.lastOrNull()?.agentContent)
            else EchoIntercept.decide(text, question, history) != null
            val initial = hit(first)
            val final = if (first == kept) initial else hit(kept)
            synchronized(this) {
                val count = counts.getValue(past)
                count.total++
                if (initial) count.first++
                if (final) count.kept++
            }
        } catch (_: Exception) {
            synchronized(this) { failures++ }
        } finally {
            synchronized(this) { checkNs += System.nanoTime() - start }
        }
    }

    @Synchronized fun summary(): String {
        fun row(past: Past, name: String): String {
            val c = counts.getValue(past)
            return "$name · ходов ${c.total}, повторов сначала ${c.first}, в итоге ${c.kept}"
        }
        return listOf(
            "Прогноз эха в приложении за запуск · наблюдение",
            row(Past.CLEAR, "Ранее без эха"),
            row(Past.KEPT, "Повтор остался"),
            row(Past.REPLACED, "Повтор заменён"),
            row(Past.BOTH, "Оба случая"),
            row(Past.REQUEST, "Просили повторить дословно"),
            "Проб $forecasts · всего на прогноз ${forecastNs / 1_000_000} мс, на сверку ${checkNs / 1_000_000} мс · сбоев $failures"
        ).joinToString("\n")
    }

    companion object { val screen = EchoForecast() }
}
