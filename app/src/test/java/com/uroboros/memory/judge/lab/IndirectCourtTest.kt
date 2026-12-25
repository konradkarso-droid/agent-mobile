package com.uroboros.memory.judge.lab

import com.uroboros.memory.judge.CourtPhrases
import com.uroboros.memory.judge.lab.CourtBoards.Fact
import com.uroboros.memory.judge.lab.CourtBoards.Stop
import com.uroboros.memory.judge.lab.CourtBoards.Version
import com.uroboros.memory.nav.TestVerbs
import com.uroboros.util.TextFold
import org.junit.Test

/**
 * Стенд. Сравниваем только явно связанные сообщения об одном эпизоде.
 * Ссылку на эпизод задаёт опыт. Восстанавливать её по соседству нельзя.
 * Даже опровержение не определяет, ошибочно правило или одна из реплик.
 */
class IndirectCourtTest {
    private val phrases = CourtPhrases(TestVerbs.lemmas)
    private data class Scope(val author: String, val thread: String, val episode: String)
    private val scope = Scope("автор", "разговор", "испытание 7")
    private data class Row(val id: Int, val text: String, val scope: Scope)
    private fun row(id: Int, text: String) = Row(id, text, scope)
    private data class Claim(val key: String, val positive: Boolean)

    // Два слова и возможное «не» при сказуемом. Правило не разрешает
    // считать отсутствие сообщения отрицанием или додумывать местоимение.
    private fun claim(text: String): Claim? {
        val tokens = phrases.tokens(TextFold.fold(text).removeSuffix(".")) ?: return null
        if (tokens.size != 2 && !(tokens.size == 3 && tokens[1] == "не")) return null
        if (TestVerbs.lemmas.analyze(tokens.first()).none { it.partOfSpeech == "NOUN" }) return null
        val yes = listOf(tokens.first(), tokens.last())
        val no = listOf(tokens.first(), "не", tokens.last())
        val contrast = phrases.compare(yes, no) ?: return null
        return Claim(contrast.key, contrast.read(tokens)?.sign ?: return null)
    }

    private val condition = Regex("если (.+), то (.+)")
    private fun examine(rules: List<Row>, open: Row, control: Row?): Stop {
        val rows = rules + open + listOfNotNull(control)
        val context = open.scope
        if (rules.size !in 1..2 || rows.any { it.scope != context } ||
            listOf(context.author, context.thread, context.episode).any { it.isBlank() } ||
            rows.any { it.id <= 0 } || rows.distinctBy { it.id }.size != rows.size) return Stop.UNKNOWN
        val edges = rules.map { rule ->
            val (a, b) = condition.matchEntire(TextFold.fold(rule.text))?.destructured ?: return Stop.UNKNOWN
            (claim(a) ?: return Stop.UNKNOWN) to (claim(b) ?: return Stop.UNKNOWN)
        }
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

    private fun negate(s: String) = s.replaceFirst(" ", " не ")
    private fun rule(id: Int, a: String, b: String) = row(id, "Если $a, то $b.")

    @Test fun explicitRulesAndIndependentEndings() {
        val scenes = listOf(
            listOf("датчик включён", "насос работает", "индикатор горит"),
            listOf("тест завершён", "отчёт готов", "файл записан"),
            listOf("сервер работает", "архив создан", "копия сохранена"),
            listOf("звонок прозвучал", "урок начался", "дверь закрыта"),
        )
        val counts = mutableMapOf<Stop, Int>()
        for (scene in scenes) for (length in 2..3) {
            val words = scene.take(length)
            // Все знаки в каждом условии и оба порядка двух фактов.
            for (mask in 0 until (1 shl length)) {
                val signed = words.mapIndexed { i, s -> if (mask and (1 shl i) == 0) s else negate(s) }
                val rules = signed.zipWithNext().mapIndexed { i, (a, b) -> rule(i + 1, a, b) }
                for (left in listOf(false, true)) for (right in listOf(false, true)) {
                    val a = row(10, if (left) words.first() else negate(words.first()))
                    val b = row(11, if (right) words.last() else negate(words.last()))
                    val startTrue = left == (mask and 1 == 0)
                    val endTrue = right == (mask and (1 shl (length - 1)) == 0)
                    val conflict = startTrue && !endTrue
                    for ((x, y) in listOf(a to b, b to a)) {
                        val result = examine(rules, x, y)
                        val expected = when {
                            conflict -> Stop.VETO
                            (x == a && startTrue) || (x == b && !endTrue) -> Stop.FIT
                            else -> Stop.UNKNOWN
                        }
                        check(result == expected) { "$rules, $x, $y, $expected / $result" }
                        counts[result] = counts.getOrDefault(result, 0) + 1
                        check(examine(emptyList(), x, y) == Stop.UNKNOWN)
                    }
                }
            }
        }
        check(counts == mapOf(Stop.VETO to 96, Stop.FIT to 96, Stop.UNKNOWN to 192)) { counts }
    }

    @Test fun directionMattersAndAnIncorrectRuleCanMisleadBothBoards() {
        val x = "датчик включён"
        val y = "индикатор горит"
        val a = row(2, x)
        val b = row(3, negate(y))
        fun tokens(text: String) = checkNotNull(phrases.tokens(TextFold.fold(text)))
        check(phrases.compare(tokens(a.text), tokens(b.text)) == null)
        // Датчик может работать при погасшем индикаторе, если верно
        // лишь обратное правило. Подмена правила создаёт ложную тревогу.
        val reverse = listOf(rule(1, y, x))
        val forward = listOf(rule(1, x, y))
        for ((first, last) in listOf(a to b, b to a)) {
            check(examine(reverse, first, last) == Stop.UNKNOWN)
            check(examine(forward, first, last) == Stop.VETO)
        }
    }

    @Test fun rejectUnrelatedOrIncompleteEvidence() {
        val first = rule(1, "датчик включён", "насос работает")
        val second = rule(2, "насос работает", "индикатор горит")
        val rules = listOf(first, second)
        val a = row(3, "Датчик включён.")
        val b = row(4, "Индикатор не горит.")
        check(examine(rules, a, b) == Stop.VETO)
        check(examine(rules, a, null) == Stop.NO_CONTROL)
        for (other in listOf(scope.copy(author = "другой"), scope.copy(thread = "группа"),
            scope.copy(episode = "испытание 8"), scope.copy(episode = ""))) {
            check(examine(rules, a, b.copy(scope = other)) == Stop.UNKNOWN)
            check(examine(listOf(first.copy(scope = other), second), a, b) == Stop.UNKNOWN)
        }
        val missing = scope.copy(episode = "")
        check(examine(rules.map { it.copy(scope = missing) },
            a.copy(scope = missing), b.copy(scope = missing)) == Stop.UNKNOWN)
        for (bad in listOf(listOf(first), listOf(second), rules.reversed(),
            listOf(first, second.copy(id = 1)), listOf(first, rule(2, "насос не работает", "индикатор горит")),
            listOf(first, rule(2, "насос работает", "датчик включён")),
            listOf(first, row(2, "Обычно, если насос работает, то индикатор горит.")))) {
            check(examine(bad, a, b) == Stop.UNKNOWN)
        }
        for (bad in listOf(b.copy(id = a.id), b.copy(id = first.id), row(4, "Индикатор не горит?"),
            row(4, "Он не горит."), row(4, "Экран не горит."), row(4, "Кажется, индикатор не горит."))) {
            check(examine(rules, a, bad) == Stop.UNKNOWN)
        }
    }
}
