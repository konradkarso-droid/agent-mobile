package com.uroboros.gate

import com.uroboros.llm.ChatLine
import com.uroboros.memory.nav.LemmaDictionary
import com.uroboros.memory.nav.WindowMap
import com.uroboros.util.TextFold
import kotlin.math.abs

/**
 * Наблюдение за своей речью. Ключи нужны на входе для установления связи
 * ответа. Измеряем только слова Александра, наружу идут числа, без цитат.
 * Связь со сменой окружения сама по себе не доказывает влияния ботов.
 */
internal object SpeechMonitor {
    private val words = Regex("""[\p{L}\p{N}]+""")
    private val stops = Regex("""[.!?…]+""")
    data class Sample(val bot: Boolean, val answer: String)
    data class Profile(val length: Int, val sentences: Int, val openings: Int, val vocabulary: Int, val density: Int) {
        // Объявленные допуски, до калибровки на отдельной выборке.
        fun changes(base: Profile) = listOf(
            abs(length - base.length) > maxOf(4, base.length / 2),
            abs(sentences - base.sentences) >= 1,
            abs(openings - base.openings) >= 30,
            abs(vocabulary - base.vocabulary) >= 20,
            abs(density - base.density) >= 20
        )
        fun meter() = "$length/$sentences/$openings/$vocabulary/$density"
    }

    /** Свои ответы людям до и после ответов ботам.
     * У каждого масштаба одинаковый объём сравнения. */
    enum class State(val label: String) {
        WAIT("мало ответов"), STEADY("без заметного сдвига"),
        SHIFT("сдвиг, жду ответов людям"), BACK("возврат"), DIFFERENT("различие сохраняется")
    }
    data class Reading(val size: Int, val state: State, val before: Profile? = null,
                       val during: Profile? = null, val after: Profile? = null) {
        fun meter() = "$size · " + state.label + listOfNotNull(before, during, after)
            .joinToString(" → ", prefix = " ") { it.meter() }.trimEnd()
    }

    private fun profile(batch: List<Sample>, dictionary: LemmaDictionary?): Profile {
        var count = 0
        var sentences = 0
        var content = 0
        val starts = mutableSetOf<String>()
        val vocabulary = mutableSetOf<String>()
        for (sample in batch) {
            val text = TextFold.fold(sample.answer.take(1200))
            val tokens = words.findAll(text).map { it.value }.toList()
            vocabulary += tokens
            count += tokens.size
            sentences += stops.split(text).count { words.containsMatchIn(it) }
            starts += tokens.take(2).joinToString(" ")
            // Доля разных тематических слов — только приближение к плотности,
            // не оценка истинности или качества ответа.
            content += WindowMap.topicWords(text, dictionary).size.coerceAtMost(tokens.size)
        }
        return Profile(count / batch.size, sentences / batch.size,
            100 * (batch.size - starts.size) / batch.size,
            100 * vocabulary.size / maxOf(1, count), 100 * content / maxOf(1, count))
    }

    fun read(samples: List<Sample>, size: Int, dictionary: LemmaDictionary? = null): Reading {
        require(size > 0)
        val end = samples.indexOfLast { it.bot } + 1
        if (end == 0) return Reading(size, State.WAIT)
        // Длинная шкала больше предела непрерывного разговора с ботами.
        // Короткие вставки ответов людям разделяют серии на малой шкале.
        // На большой исключаем их из замера, пока нет полной серии людям.
        val separation = if (size > ChatReply.MAX_BOT_ANSWERS_IN_A_ROW) size else 1
        var start = end
        var gap = 0
        for (i in end - 1 downTo 0) {
            if (samples[i].bot) {
                start = i
                gap = 0
            } else if (++gap >= separation) break
        }
        val before = samples.take(start).takeLastWhile { !it.bot }
        val during = samples.subList(start, end).filter { it.bot }
        if (minOf(before.size, during.size) < size) return Reading(size, State.WAIT)
        val neutral = profile(before.takeLast(size), dictionary)
        val exposed = profile(during.takeLast(size), dictionary)
        val later = samples.drop(end).takeLast(size).takeIf { it.size == size }?.let { profile(it, dictionary) }
        val state = when {
            exposed.changes(neutral).none { it } -> State.STEADY
            later == null -> State.SHIFT
            later.changes(neutral).none { it } -> State.BACK
            else -> State.DIFFERENT
        }
        return Reading(size, state, neutral, exposed, later)
    }

    fun samples(rows: List<ChatLine>, agent: String, installedAt: Long?): List<Sample> {
        val history = rows.takeLast(120)
        if (history.isEmpty()) return emptyList()
        val last = history.last()
        val episodes = ChatFeed.conversations(history.map { it.at }, installedAt)
        val sources = mutableMapOf<String, ChatLine>()
        val samples = mutableListOf<Sample>()
        for ((i, row) in history.withIndex()) {
            if (episodes[i] != episodes.last() || row.chat != last.chat || row.thread != last.thread) continue
            if (!row.isAgent) {
                val key = ChatAddress.responseReason(row.messageId) ?: continue
                if (row.ring == "TO_AGENT") sources[key] = row
                continue
            }
            if (row.sender != agent || row.text.isBlank()) continue
            val source = sources.remove(row.reason ?: continue) ?: continue
            if (source.sender == row.replyTo && row.id > source.id)
                samples += Sample(source.isBot, row.text)
        }
        return samples
    }

    fun meter(rows: List<ChatLine>, agent: String, installedAt: Long?, dictionary: LemmaDictionary?): String {
        val own = samples(rows, agent, installedAt)
        return "Своя речь · слов/фраз/повтор начала %/разных слов %/тематических слов % · " +
            listOf(2, 5).joinToString(" · ") { read(own, it, dictionary).meter() }
    }
}
