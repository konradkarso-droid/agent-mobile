package com.uroboros.memory.judge.lab

import com.uroboros.memory.nav.LemmaDictionary
import com.uroboros.util.TextFold

/** Только дополнения к широкому отбору на стенде. Сходство формы не
 * устанавливает непротиворечивость или спор. Границы эпизода и адресат
 * приходят от вызывающего кода, из «сейчас» и «тебе» их не восстановить. */
internal class PredicateStudy(private val words: LemmaDictionary) {
    data class Line(val text: String, val stream: StreamKey, val listener: String? = null)
    enum class Pick { PASS, WHO, WHEN, CANDIDATE }

    private val frame = Regex("""(мне|тебе) (?:сейчас )?([а-я]+)[.!]?""")
    private fun read(text: String): Pair<String, String>? {
        if (text.length > 1500) return null
        val (person, state) = frame.matchEntire(TextFold.fold(text))?.destructured ?: return null
        return person to state
    }

    // Одного совпадения букв после «не» мало. Обе словарные статьи
    // должны иметь и наречие, и согласованные краткие прилагательные.
    // Мобильная таблица хранит число без рода, окончание проверяем отдельно.
    private fun adjective(value: String): String? {
        val forms = words.analyze(value)
        if (forms.none { it.partOfSpeech == "ADVB" }) return null
        return forms.filter { it.partOfSpeech == "ADJS" && "sing" in it.tags }
            .map { it.lemma }.distinct().singleOrNull()
    }

    fun pick(a: Line, b: Line, sameMoment: Boolean?): Pick {
        if (a.stream != b.stream || sameMoment == false) return Pick.PASS
        val (who, x) = read(a.text) ?: return Pick.PASS
        val (other, y) = read(b.text) ?: return Pick.PASS
        if (who != other) return Pick.PASS
        val (plain, negative) = if (x.length < y.length) x to y else y to x
        if (!plain.endsWith("о") || plain.startsWith("не") || negative != "не$plain") return Pick.PASS
        val lemma = adjective(plain) ?: return Pick.PASS
        if (adjective(negative) != "не$lemma") return Pick.PASS
        if (who == "тебе") {
            if (a.listener.isNullOrBlank() || b.listener.isNullOrBlank()) return Pick.WHO
            if (a.listener != b.listener) return Pick.PASS
        }
        if (sameMoment == null) return Pick.WHEN
        return Pick.CANDIDATE
    }

    /** Проверяем оба порядка, но учитываем каждую пару лишь один раз.
     * Прежний отбор и широкий вариант считаем до новой проверки. */
    suspend fun report(court: CourtComparison): String = buildString {
        val stream = StreamKey("автор", "диалог", "одна ситуация")
        val cases = listOf(
            "Мне сейчас удобно." to "Мне сейчас неудобно.",
            "Тебе уютно." to "Тебе неуютно.",
            "Мне весело." to "Мне невесело.",
            "Тебе приятно." to "Тебе неприятно.",
            "Мне спокойно." to "Мне неспокойно.",
            "Тебе комфортно." to "Тебе некомфортно.",
            "Мне интересно." to "Мне неинтересно.",
            "Тебе легко." to "Тебе нелегко.",
            "Мне хорошо." to "Мне плохо.",
            "Тебе холодно." to "Тебе жарко.",
            "Я бодрствую." to "Я сплю.",
            "Я слева." to "Я справа.",
        )
        val controls = listOf(
            "Мне сейчас удобно." to "Тебе сейчас неудобно.",
            "Тебе уютно." to "Мне неуютно.",
            "Мне весело." to "Мне несложно.",
            "Тебе приятно." to "Тебе нелегко.",
            "Мне спокойно." to "Мне неинтересно.",
            "Тебе комфортно." to "Тебе комфортно.",
            "Мне интересно." to "Мне сейчас интересно.",
            "Тебе легко." to "Мне легко.",
            "Мне хорошо." to "Тебе плохо.",
            "Тебе холодно." to "Мне жарко.",
            "Я бодрствую." to "Я не сплю.",
            "Я слева." to "Ты справа.",
        )
        suspend fun rules(x: String, y: String) = CourtTransfer.rules(
            checkNotNull(court.compare(x, y, CourtStudy.may, null, null).theme)
        )
        suspend fun measure(row: Pair<String, String>): Route {
            val (first, second) = row
            val previous = rules(first, second)
            check(previous == rules(second, first))
            val a = Line(first, stream, "адресат")
            val b = Line(second, stream, "адресат")
            val result = pick(a, b, true)
            check(result == pick(b, a, true))
            return Route(CourtTransfer.Rule.CURRENT in previous, CourtTransfer.Rule.WIDE in previous,
                result == Pick.CANDIDATE)
        }
        val disputes = cases.map { measure(it) }
        val compatible = controls.map { measure(it) }
        for ((label, rows) in listOf("Споры" to disputes, "Совместимые" to compatible)) {
            val wide = rows.count { it.wide }
            val added = rows.indices.filter { !rows[it].wide && rows[it].state }.map { it + 1 }
            val missing = rows.indices.filter { !rows[it].wide && !rows[it].state }.map { it + 1 }
            appendLine("$label · из ${rows.size} широкий $wide · дополнительно ${added.size} $added · вне отбора $missing")
        }

        // Перемежаем строки двух групп. В отбор передаются только признаки,
        // разметка восстанавливается по исходным позициям после выбора.
        // Чтобы за места действительно конкурировали разные виды пар,
        // добавляем три прежние группы без пересечения с короткими состояниями.
        val background = CourtTransfer.book.filterKeys { it != CourtTransfer.Group.NOUNLESS }.values.flatten()
        check(background.size == disputes.size * 2)
        val pool = mutableListOf<Route>()
        for (i in disputes.indices) {
            pool.add(disputes[i])
            pool.add(compatible[i])
            for (row in background.subList(2 * i, 2 * i + 2)) {
                pool.add(measure(row.base to row.conflict))
                pool.add(measure(row.base to row.compatible))
            }
        }
        val regular = pool.count { it.current }
        appendLine("Штатных пар $regular, дополнительных мест 2. Сдвигов ${pool.size}.")
        for (mode in Mode.entries) {
            var lost = 0
            var gained = 0
            val scores = pool.indices.map { start ->
                val order = pool.indices.map { (it + start) % pool.size }
                val options = order.filterNot { pool[it].current }
                val extras = when (mode) {
                    Mode.WIDE -> options.filter { pool[it].wide }
                    Mode.UNION -> options.filter { pool[it].wide || pool[it].state }
                    Mode.FIRST -> options.filter { pool[it].state } +
                        options.filter { pool[it].wide && !pool[it].state }
                }.take(2)
                check(extras.size == 2 && extras.distinct() == extras)
                val before = options.filter { pool[it].wide }.take(2)
                lost += (before - extras).count { it % 2 == 0 }
                gained += (extras - before).count { it % 2 == 0 }
                (order.filter { pool[it].current } + extras).count { it % 2 == 0 }
            }
            appendLine("${mode.title} · споров от ${scores.min()} до ${scores.max()}, всего ${scores.sum()}" +
                " · добавлено $gained, вытеснено $lost")
        }
    }

    private data class Route(val current: Boolean, val wide: Boolean, val state: Boolean)
    private enum class Mode(val title: String) {
        WIDE("Широкий"), UNION("Общий порядок"), FIRST("Состояния первыми"),
    }
}
