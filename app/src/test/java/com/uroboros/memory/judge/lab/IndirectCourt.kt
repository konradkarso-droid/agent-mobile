package com.uroboros.memory.judge.lab

import com.uroboros.memory.judge.CourtPhrases
import com.uroboros.memory.judge.lab.CourtBoards.Fact
import com.uroboros.memory.judge.lab.CourtBoards.Stop
import com.uroboros.memory.judge.lab.CourtBoards.Version
import com.uroboros.memory.nav.LemmaDictionary
import com.uroboros.util.TextFold

/**
 * Стенд. Сравниваем только явно связанные сообщения об одном эпизоде.
 * Ссылку на эпизод задаёт опыт. Восстанавливать её по соседству нельзя.
 * Даже опровержение не определяет, ошибочно правило или одна из реплик.
 */
internal class IndirectCourt(private val words: LemmaDictionary) {
    private val phrases = CourtPhrases(words)
    data class Scope(val author: String, val thread: String, val episode: String)
    data class Row(val id: Int, val text: String, val scope: Scope)
    data class Claim(val key: String, val positive: Boolean)

    // Два слова и возможное «не» при сказуемом. Правило не разрешает
    // считать отсутствие сообщения отрицанием или додумывать местоимение.
    fun claim(text: String): Claim? {
        val tokens = phrases.tokens(TextFold.fold(text).removeSuffix(".")) ?: return null
        if (tokens.size != 2 && !(tokens.size == 3 && tokens[1] == "не")) return null
        if (words.analyze(tokens.first()).none { it.partOfSpeech == "NOUN" }) return null
        val yes = listOf(tokens.first(), tokens.last())
        val no = listOf(tokens.first(), "не", tokens.last())
        val contrast = phrases.compare(yes, no) ?: return null
        return Claim(contrast.key, contrast.read(tokens)?.sign ?: return null)
    }

    private val condition = Regex("если ([а-я ]+), (?:то )?([а-я ]+)[.]?")
    private val trailing = Regex("([а-я ]+), если ([а-я ]+)[.]?")
    private val necessary = Regex("([а-я ]+),? только если ([а-я ]+)[.]?")

    fun implication(text: String): Pair<Claim, Claim>? {
        val plain = TextFold.fold(text)
        // «Б, если А» разрешает А → Б. «Б только если А» разрешает
        // Б → А. Из «после» или «поэтому» общего правила не выводим.
        val head = condition.matchEntire(plain) ?: necessary.matchEntire(plain)
        val parts = (head ?: trailing.matchEntire(plain))?.groupValues ?: return null
        val a = claim(parts[1]) ?: return null
        val b = claim(parts[2]) ?: return null
        if (a.key == b.key) return null
        return if (head != null) a to b else b to a
    }

    fun examine(rules: List<Row>, open: Row, control: Row?): Stop {
        val rows = rules + open + listOfNotNull(control)
        val context = open.scope
        if (rules.size !in 1..2 || rows.any { it.scope != context } ||
            listOf(context.author, context.thread, context.episode).any { it.isBlank() } ||
            rows.any { it.id <= 0 } || rows.distinctBy { it.id }.size != rows.size) return Stop.UNKNOWN
        val edges = rules.map { implication(it.text) ?: return Stop.UNKNOWN }
        // Непрерывная цепочка с разными звеньями. Не меняем направление
        // условия и не замыкаем цепочку доказательством через саму себя.
        if (edges.zipWithNext().any { (a, b) -> a.second != b.first }) return Stop.UNKNOWN
        val chain = listOf(edges.first().first) + edges.map { it.second }
        if (chain.distinctBy { it.key }.size != chain.size) return Stop.UNKNOWN

        // Доска А видит только условие и один край. Единица означает,
        // что звено истинно с учётом «не». Разрешены 00, 01, 11.
        val versions = (0..chain.size).map { zeros ->
            val bits = "0".repeat(zeros) + "1".repeat(chain.size - zeros)
            Version(bits, bits)
        }
        val fact = claim(open.text) ?: return Stop.UNKNOWN
        val from = chain.indexOfFirst { it.key == fact.key }
        if (from != 0 && from != chain.lastIndex) return Stop.UNKNOWN
        val to = chain.lastIndex - from
        val known = Fact(from, fact == chain[from], open.id.toString())
        val held = control?.let { row ->
            val last = claim(row.text) ?: return Stop.UNKNOWN
            if (last.key != chain[to].key) return Stop.UNKNOWN
            Fact(to, last == chain[to], row.id.toString())
        }
        return CourtBoards.examine(versions, listOf(from), listOf(known), listOfNotNull(held)).stop
    }
}
