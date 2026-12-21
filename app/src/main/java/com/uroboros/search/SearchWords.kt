package com.uroboros.search

import com.uroboros.memory.nav.LemmaDictionary
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.ln

internal fun searchTerms(query: String): List<String> = searchGroups(query, null).flatten()

private val word = Regex("[\\p{L}\\p{N}]+")
private val filler = setOf(
    "как", "где", "что", "это", "когда", "какой", "какие", "для", "или", "при",
    "во", "на", "по", "из", "об", "от", "за", "про", "такое",
    "почему", "зачем", "сколько", "чем", "можно", "ли",
    "the", "and", "how", "is", "to", "what", "when", "where", "which", "does", "with",
)

private fun searchGroups(query: String, dictionary: LemmaDictionary?): List<Set<String>> =
    linkedMapOf<String, MutableSet<String>>().apply {
        val tokens = word.findAll(query.lowercase(Locale.ROOT)).map { it.value }
            .filter { it.length in 2..48 && it !in filler }.distinct().take(12)
        for (token in tokens) {
            val analyses = dictionary?.analyze(token).orEmpty()
            val lemma = analyses.firstOrNull()?.lemma?.lowercase(Locale.ROOT)
                ?.takeIf(word::matches)
            val forms = getOrPut(lemma ?: token) { linkedSetOf() }
            forms.add(token)
            if (lemma != null && lemma.length >= 5) {
                forms.add(lemma)
                forms.add(lemma.dropLast(1) + "*")
            } else if (dictionary != null && lemma != null && lemma.length == 4 && lemma.endsWith('ь') &&
                analyses.onlyNoun(lemma)) {
                // «Сет*» захватило бы и «сетку». Проверяем точные формы один раз
                // для запроса. Не расширяем омонимы, например «соли» от «солить».
                for (ending in listOf("ь", "и", "ью")) {
                    val candidate = lemma.dropLast(1) + ending
                    if (candidate !in forms && dictionary.analyze(candidate).onlyNoun(lemma)) forms.add(candidate)
                }
            }
        }
    }.values.toList()

private fun List<LemmaDictionary.Analysis>.onlyNoun(lemma: String): Boolean =
    isNotEmpty() && all { it.lemma == lemma && "NOUN" in it.tags }

internal fun semanticTokens(text: String): Sequence<String> = word.findAll(text)
    .map { it.value }.filter { it.length in 3..48 && it !in filler }

internal data class MatchScore(val missingWords: List<String>, val weight: Double)

/**
 * Связи для отбора текста. По одной группе на понятие, сколько бы склонений,
 * переводов и времён ни нашлось. Цитату, адрес обхода и исходный код не меняем.
 * Таблица двуязычных связей мала и независима от таблицы словоизменения.
 */
internal class EnglishLinks(private val forms: LemmaDictionary, lines: Sequence<String>) {
    private val toEnglish = mutableMapOf<String, MutableSet<String>>()
    private val toRussian = mutableMapOf<String, MutableSet<String>>()
    private val context = mutableMapOf<Pair<String, String>, Set<String>>()

    init {
        for (line in lines) {
            val fields = line.split(' ')
            val (ru, en) = fields
            val roots = ru.split(',')
            val equivalents = en.split(',')
            require(roots.all { word.matches(it) } && equivalents.all { word.matches(it) })
            for (root in roots) toEnglish.getOrPut(root) { linkedSetOf() }.addAll(equivalents)
            for (term in equivalents) {
                toRussian.getOrPut(term) { linkedSetOf() }.add(roots.first())
                if (fields.size == 3) context[term to roots.first()] = fields[2].split(',').toSet()
            }
        }
    }

    private fun base(token: String): String? {
        if (token in toRussian) return token
        val lemmas = forms.lemmas(token)
        return if (lemmas.isEmpty()) token else lemmas.singleOrNull()
    }

    // Для разных значений bank нужна подсказка именно этой реплики или этого
    // фрагмента. При равенстве, в том числе при двух нулях, перевода нет.
    private fun russian(term: String, nearby: Set<String>): String? {
        val meanings = toRussian[term] ?: return null
        meanings.singleOrNull()?.let { return it }
        return meanings.singleOrNull { root -> context[term to root].orEmpty().any { it in nearby } }
    }

    fun expand(groups: List<Set<String>>, dictionary: LemmaDictionary?): List<Set<String>> {
        val result = linkedMapOf<String, MutableSet<String>>()
        val candidates = groups.map { group ->
            val token = group.first()
            if (token.all { it in 'a'..'z' }) setOfNotNull(base(token))
            else dictionary?.lemmas(token).orEmpty().ifEmpty { setOf(token) }
        }
        // Только однозначные слова могут быть подсказками другим. Два
        // сомнительных разбора не должны взаимно подтвердить друг друга.
        val nearby = candidates.mapNotNull { it.singleOrNull() }
            .flatMap { toEnglish[it] ?: setOf(it) }.toSet()
        for ((index, group) in groups.withIndex()) {
            val token = group.first()
            val latin = token.all { it in 'a'..'z' }
            val roots = candidates[index]
            val key = roots.singleOrNull() ?: roots.singleOrNull { root ->
                toEnglish[root].orEmpty().any { term ->
                    (term to root) in context && russian(term, nearby) == root
                }
            }
            val variants = result.getOrPut(key ?: token) { linkedSetOf() }
            variants += group
            if (key == null) continue // Например, saw может быть и пилой, и формой see.
            val english = if (latin) setOf(key) else toEnglish[key].orEmpty()
            val extra = linkedSetOf<String>()
            for (lemma in english) {
                // На русском запросе также не добавляем двусмысленное английское
                // слово, если запасной смысл текстом не исключён.
                if (!latin && (toRussian[lemma]?.size ?: 0) > 1 && russian(lemma, nearby) != key) continue
                extra += lemma
                extra += forms.englishForms(lemma)
            }
            if (latin) russian(key, nearby)?.let { root ->
                extra += searchGroups(root, dictionary).flatten()
            }
            variants += extra.take(10)
        }
        return result.values.toList()
    }

    // Короткое представление только для русского спектрометра. Не показываем его
    // модели как факт. Число разборов на раздел ограничено длиной пробы.
    fun spectrum(text: String): String {
        val nearby = semanticTokens(text.take(500).lowercase(Locale.ROOT))
            .filter { token -> token.all { it in 'a'..'z' } }.distinct().take(48)
            .mapNotNull(::base).toSet()
        val aliases = nearby.asSequence().mapNotNull { russian(it, nearby) }
            .distinct().take(12).joinToString(" ")
        return if (aliases.isEmpty()) text else "$aliases $text"
    }
}

internal class SearchWords(
    query: String, dictionary: LemmaDictionary? = null, private val english: EnglishLinks? = null,
) {
    private val original = searchGroups(query, dictionary)
    val crawlTerms = original.flatten().distinct()
    private val groups = english?.expand(original, dictionary) ?: original
    fun spectrum(text: String): String = english?.spectrum(text) ?: text
    val terms = groups.flatten().distinct()
    private val termGroups = terms.map { term -> groups.indices.filter { term in groups[it] } }

    private val prefixes = groups.map { forms -> forms.filter { it.endsWith('*') }.map { it.dropLast(1) } }

    fun matchingGroups(text: String): Set<Int> {
        val tokens = word.findAll(text.lowercase(Locale.ROOT)).map { it.value }.toSet()
        return groups.indices.filterTo(mutableSetOf()) { group ->
            groups[group].any { it in tokens } ||
                prefixes[group].any { prefix -> tokens.any { it.startsWith(prefix) } }
        }
    }

    /** Выдержка должна показывать совпадение, даже когда оно далеко от начала абзаца.
     * Для каждой группы достаточно помнить последнее вхождение. Повторы не добавляют веса. */
    fun excerpt(line: String, limit: Int): String {
        if (line.length <= limit) return line
        val room = limit - 2 // место для многоточий по краям
        val last = IntArray(groups.size) { -1 }
        var bestCount = 0
        var start = 0
        var end = 0
        for (hit in word.findAll(line)) {
            val token = hit.value.lowercase(Locale.ROOT)
            var found = false
            for (group in groups.indices) {
                if (token in groups[group] || prefixes[group].any { token.startsWith(it) }) {
                    last[group] = hit.range.first
                    found = true
                }
            }
            if (!found) continue
            val right = hit.range.last + 1
            var left = right
            var count = 0
            for (offset in last) {
                if (offset >= 0 && right - offset <= room) {
                    count++
                    left = minOf(left, offset)
                }
            }
            if (count > bestCount || (count == bestCount && count > 1 && right - left < end - start)) {
                bestCount = count
                start = left
                end = right
            }
        }
        if (bestCount == 0) return line.take(limit).trimEnd { it.isHighSurrogate() }
        val from = (start - (room - (end - start)) / 2).coerceIn(0, line.length - room)
        val until = from + room
        val text = line.substring(from, until).trimStart { it.isLowSurrogate() }.trimEnd { it.isHighSurrogate() }
        return (if (from > 0) "…" else "") + text + (if (until < line.length) "…" else "")
    }

    fun missingGroups(text: String): List<String> {
        val found = matchingGroups(text)
        return groups.indices.filterNot { it in found }.map { groups[it].first() }
    }

    fun scoreIndexMatch(blob: ByteArray): MatchScore {
        val data = ByteBuffer.wrap(blob).order(ByteOrder.nativeOrder())
        val phrases = data.int
        val columns = data.int
        check(phrases == terms.size)
        val weights = DoubleArray(groups.size * columns)
        repeat(phrases) { phrase ->
            repeat(columns) { column ->
                val hits = data.int
                data.int // Число совпадений с этой фразой во всём индексе.
                val documents = data.int
                if (hits > 0) {
                    val weight = (if (column == 0) 2 else 1) * (1 + ln(1.0 + hits)) / ln(2.0 + documents)
                    // У каждой лексемы одна прибавка на колонку, даже если совпало несколько её форм.
                    for (group in termGroups[phrase]) {
                        val offset = group * columns + column
                        weights[offset] = maxOf(weights[offset], weight)
                    }
                }
            }
        }
        val missing = groups.indices.mapNotNull { group ->
            if ((0 until columns).all { column -> weights[group * columns + column] == 0.0 }) {
                groups[group].first()
            } else null
        }
        return MatchScore(missing, weights.sum())
    }
}
