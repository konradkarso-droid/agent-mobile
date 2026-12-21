package com.uroboros.initiative

import com.uroboros.memory.Layer
import com.uroboros.memory.SourceKind
import com.uroboros.memory.Sticker
import com.uroboros.memory.dream.Dream
import com.uroboros.memory.dream.DreamWeaver
import com.uroboros.util.TextFold

/** У сна A–Б–В проверяем, встречались ли обе темы ещё где-то без Б.
 * Сначала выбираем тройку, только потом ищем свидетельство. Отсутствие
 * совпадения сохраняется наравне с находкой. Ни одна запись не прогревается. */
internal object DreamStudy {
    // Объявленные пределы на один цикл.
    const val NIGHTS = 3
    const val LIMIT = 192
    const val MAX_CHARS = 2048

    data class Trial(val night: Long, val chain: List<Long>, val witness: Long?) {
        val key get() = chain.sorted().joinToString(",")
        fun encode() = (listOf(night) + chain + (witness ?: 0L)).joinToString(",")
    }

    fun decode(value: String): Trial? {
        val ids = value.split(',').map { it.toLongOrNull() ?: return null }
        if (ids.size != 5 || ids.take(4).any { it <= 0 } || ids.last() < 0 ||
            ids.drop(1).distinct().size != 4) return null
        return Trial(ids.first(), ids.subList(1, 4), ids.last().takeIf { it > 0 })
    }

    fun allowed(s: Sticker) = s.source == SourceKind.USER_STATED.name && s.basedOnId == null &&
        s.speaker == null && s.place == null && s.chat == null && s.addressRing == null &&
        s.layer != Layer.RED.name && s.content.length in 1..MAX_CHARS && !Dream.silences(s)

    // Частицы могут связать любые две записи. Не меняем сами сны и их историю.
    private val weak = setOf("даже", "ведь", "лишь", "тоже", "также", "именно", "просто", "потом", "только")
    private fun forms(s: Sticker) = DreamWeaver.wordForms(s.content).filterNot { it in weak }
    private fun words(s: Sticker) = forms(s).mapTo(linkedSetOf()) { it.take(DreamWeaver.WORD_PREFIX) }
    private fun copyKey(s: Sticker) = TextFold.fold(s.content).replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    private fun themes(chain: List<Sticker>): Pair<Set<String>, Set<String>>? {
        val (left, middle, right) = chain.map(::words)
        if (left.intersect(right).isNotEmpty()) return null
        val a = left.intersect(middle)
        val b = right.intersect(middle)
        return if (a.isEmpty() || b.isEmpty()) null else a to b
    }

    private fun supports(row: Sticker, themes: Pair<Set<String>, Set<String>>, copies: Set<String>): Boolean {
        if (copyKey(row) in copies) return false
        val words = words(row)
        return themes.first.any { it in words } && themes.second.any { it in words }
    }

    private fun bridges(dreams: List<Dream>) = dreams
        .filter { it.kind == DreamWeaver.Kind.BRIDGE.name && it.askedAt == null }
        .sortedWith(compareBy<Dream> { it.servedCount != 0 }.thenByDescending { it.nightAt }.thenBy { it.recordIds })

    // Треть мест для самих связей, в том числе со старыми записями.
    // Остальные места оставляем для проверки вне тройки.
    fun anchors(dreams: List<Dream>) = bridges(dreams).take(LIMIT / 9)
        .flatMap { it.ids().take(3) }.distinct()

    fun study(dreams: List<Dream>, records: List<Sticker>, previous: String?): Trial? {
        val pool = records.take(LIMIT).filter(::allowed)
        val byId = pool.associateBy { it.id }
        for (dream in bridges(dreams)) {
            val ids = dream.ids()
            if (ids.size != 3 || ids.distinct().size != 3 || ids.joinToString(",") != dream.recordIds) continue
            val trial = Trial(dream.nightAt, ids, null)
            if (trial.key == previous) continue
            val chain = ids.mapNotNull(byId::get)
            if (chain.size != 3) continue
            val themes = themes(chain) ?: continue
            val copies = chain.mapTo(mutableSetOf(), ::copyKey)
            val found = pool.firstOrNull { it.id !in ids && supports(it, themes, copies) }
            return trial.copy(witness = found?.id)
        }
        return null
    }

    /** На диске только номера. Перед показом заново проверяем все звенья. */
    fun report(trial: Trial, rows: Map<Long, Sticker>): String? {
        val chain = trial.chain.map { id -> rows[id]?.takeIf(::allowed) ?: return null }
        val other = trial.witness?.let { id -> rows[id]?.takeIf(::allowed) ?: return null }
        val themes = themes(chain) ?: return "Сон · в старой цепочке нет двух различимых тем по нынешнему правилу."
        if (other != null && !supports(other, themes, chain.mapTo(mutableSetOf(), ::copyKey))) return null
        val witnessWords = other?.let(::words)
        val middle = forms(chain[1])
        fun linkWord(group: Set<String>): String {
            val prefix = group.first { witnessWords == null || it in witnessWords }
            val term = middle.first { it.take(DreamWeaver.WORD_PREFIX) == prefix }
            return "«${term.take(48).trimEnd { it.isHighSurrogate() }}»"
        }
        return buildString {
            appendLine("Сон · в трёх записях нашлась цепочка слов")
            appendLine("Первую и вторую связывает ${linkWord(themes.first)}, вторую и третью — ${linkWord(themes.second)}.")
            if (other == null) append("Ещё одной записи с обеими темами в выборке не нашлось.")
            else {
                appendLine("В другой записи совпали начала обоих слов. Связь по смыслу ещё не проверена.")
                append("«${other.content.trim().replace(Regex("\\s+"), " ").take(160).trimEnd { it.isHighSurrogate() }}»")
            }
        }
    }
}
