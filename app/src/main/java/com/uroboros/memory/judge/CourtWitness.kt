package com.uroboros.memory.judge

import com.uroboros.memory.ConfidenceLevel
import com.uroboros.memory.SentenceKind
import com.uroboros.memory.SourceKind
import com.uroboros.memory.Sticker
import com.uroboros.memory.judge.lab.CourtBoards
import com.uroboros.memory.nav.AddressSorter
import com.uroboros.memory.nav.ForeignSpeech
import com.uroboros.memory.nav.LemmaDictionary
import com.uroboros.memory.nav.MeaningVectors
import com.uroboros.memory.nav.Place
import com.uroboros.util.TextFold
import java.time.LocalDate
import java.time.LocalTime
import java.time.Month
import java.time.format.TextStyle
import java.util.Locale
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle

/**
 * Прогнозируем наблюдаемую вещь. Повторится ли различие двух состояний
 * в новых обстоятельствах? Это не проверка истинности старых фраз.
 * Нет адреса ответа на экране, поэтому «да», соседство и дата сохранения
 * не связывают реплику со старым спором. Дословный пересказ без нового
 * номера или даты не даёт нового наблюдения.
 */
internal class CourtWitness(
    private val words: LemmaDictionary, private val owner: String?,
    originals: List<Sticker>, later: List<Sticker>, vectors: MeaningVectors? = null,
    private val allowed: () -> Boolean,
) {
    private data class Point(val kind: String, val value: String)
    private data class Phrase(
        val channel: String, val point: Point?, val tokens: List<String>?, val row: Sticker,
        val state: Pair<String, Boolean>?, val measure: CourtDirection.Item?,
    )
    private data class Reading(
        val point: Point, val yes: Boolean?, val row: Sticker, val measure: CourtDirection.Item? = null,
    )
    private data class Subject(
        val group: String, val channel: String, val excluded: Set<Point>, val kind: String?,
        val direction: CourtDirection.Pattern?, val compare: (Phrase) -> Reading?,
    )
    data class Proof(
        val varied: Boolean, val at: Long, val stamp: String, val relation: CourtDirection.Relation? = null,
    )
    data class Trial(val proof: Proof? = null, val veto: Boolean = false, val incomplete: Boolean = false)

    init {
        require(originals.size <= 2 * CourtShadow.SNAPSHOT_LIMIT && later.size <= CourtShadow.SNAPSHOT_LIMIT + 1)
    }
    private val phrases = CourtPhrases(words)
    private val spectrum = vectors?.let { CourtDirection(words, it) }
    val spectrumAvailable get() = spectrum != null
    private val sources = originals.associateBy { it.id }
    private val parsed = mutableMapOf<Long, Phrase?>()
    private data class Statement(
        val tokens: List<String>?, val state: Pair<String, Boolean>?, val measure: CourtDirection.Item?,
    )
    // Совпадение фразы не переносит автора, дату и разрешение на чтение.
    // Сохраняется лишь разбор слов до конца текущего снимка.
    private val statements = mutableMapOf<String, Statement>()
    private val window = later.sortedByDescending { it.id }.distinctBy { it.id }
    private val cutoff = window.getOrNull(CourtShadow.SNAPSHOT_LIMIT)?.id
    private val facts by lazy {
        window.take(CourtShadow.SNAPSHOT_LIMIT).asReversed().flatMap { row ->
            if (!allowed()) return@flatMap emptyList()
            val parts = TextFold.fold(row.content.trim()).removeSuffix(".").split(", а ")
            if (parts.size !in 1..2) return@flatMap emptyList()
            val all = parts.map { parse(row, it) ?: return@flatMap emptyList() }
            all.takeIf { readings -> readings.all { it.point != null && it.channel == readings.first().channel } }
                .orEmpty()
        }.groupBy { it.channel }
    }

    private fun subject(pair: JudgeVerdict): Subject? {
        fun read(id: Long): Phrase? {
            if (id !in parsed) parsed[id] = sources[id]?.let { parse(it, TextFold.fold(it.content.trim()).removeSuffix(".")) }
            return parsed[id]
        }
        val a = read(pair.firstId) ?: return null
        val b = read(pair.secondId) ?: return null
        if (a.row.createdAt !in 1..pair.judgedAt || b.row.createdAt !in 1..pair.judgedAt ||
            a.channel != b.channel || a.point?.kind != b.point?.kind) return null
        val excluded = setOfNotNull(a.point, b.point)
        fun subject(topic: String, direction: CourtDirection.Pattern? = null, compare: (Phrase) -> Reading?) = Subject(
            CourtLearning.digest("наблюдение-1", a.channel, topic, a.point?.kind.orEmpty()),
            a.channel, excluded, a.point?.kind, direction, compare)
        val state = a.state
        if (state != null && b.state?.first == state.first && b.state.second != state.second) {
            return subject("знак/${state.first}") { f ->
                if (f.point == null || f.state?.first != state.first) null else Reading(f.point, f.state.second, f.row)
            }
        }
        val contrast = if (a.tokens != null && b.tokens != null) phrases.compare(a.tokens, b.tokens) else null
        if (contrast == null) {
            val direction = spectrum?.match(a.measure, b.measure) ?: return null
            return subject(direction.key, direction) match@{ f ->
                val point = f.point ?: return@match null
                val item = f.measure?.takeIf(direction::relevant) ?: return@match null
                Reading(point, direction.side(item), f.row, item)
            }
        }
        return subject(contrast.key) match@{ f ->
            val point = f.point ?: return@match null
            val value = contrast.read(f.tokens ?: return@match null) ?: return@match null
            Reading(point, value.sign, f.row)
        }
    }

    /** Старые прогнозы сохраняют исходную область применимости. */
    fun group(pair: JudgeVerdict): String? = subject(pair)?.group

    /** Один ряд сообщений обслуживает только один прогноз. Заранее отданы
     * все исходные записи споров. Уроки воспроизводятся от старых к новым.
     * Предел источников исключает подбор удобной четвёрки задним числом. */
    fun assess(pair: JudgeVerdict, forecast: CourtLearning.Forecast, now: Long, reserved: MutableSet<Long>): Trial? {
        val subject = subject(pair) ?: return null
        if (subject.group != forecast.group) return null
        if (cutoff != null && cutoff > pair.secondId && window[CourtShadow.SNAPSHOT_LIMIT].createdAt > forecast.at)
            return Trial(incomplete = true)
        val readings = facts[subject.channel].orEmpty().filter {
            it.row.id > pair.secondId && it.row.createdAt > forecast.at && it.row.createdAt < now &&
                it.point !in subject.excluded && (subject.kind == null || it.point?.kind == subject.kind)
        }.mapNotNull(subject.compare)
        val available = readings.filter { it.row.id !in reserved }
        val kind = available.firstOrNull()?.point?.kind ?: return Trial()
        val byPoint = available.filter { it.point.kind == kind }.groupBy { it.point }
        val sample = byPoint.values.take(4).map { it.first() }
        // Даже ещё не законченная проверка не отдаёт свои входы второму спору.
        for (r in sample) reserved.addAll(byPoint.getValue(r.point).map { it.row.id })
        for (r in sample) {
            val conflict = readings.any { it.point == r.point && (it.yes != r.yes || it.measure != r.measure) }
            if (r.yes == null || conflict) return Trial(veto = true)
        }
        if (sample.size < 4) return Trial()
        val open = sample.take(2)
        val control = sample.drop(2)
        if (sample.zipWithNext().any { (x, y) -> x.row.id != y.row.id && x.row.createdAt >= y.row.createdAt } ||
            open.any { a -> control.any { it.row.id == a.row.id } }) return Trial(veto = true)
        val relation = subject.direction?.let {
            it.verify(sample.map { r -> checkNotNull(r.measure) }, sample.map { r -> r.row.id.toString() })
                ?: return Trial(veto = true)
        }
        val varied = if (relation != null) relation != CourtDirection.Relation.SAME
            else states(open, control) ?: return Trial(veto = true)
        val roots = listOf(sources.getValue(pair.firstId), sources.getValue(pair.secondId))
        val stamp = CourtLearning.digest(*(roots + sample.map { it.row }).map {
            "${it.id}/${it.createdAt}/${it.content}"
        }.toTypedArray())
        if (forecast.sample != null && stamp != forecast.sample) return Trial(veto = true)
        return Trial(Proof(varied, control.maxOf { it.row.createdAt }, stamp, relation))
    }

    private fun states(open: List<Reading>, control: List<Reading>): Boolean? {
        // Порядок знаков внутри двойки не важен. Контроль проверяет
        // различие либо повторение именно того же состояния. Из ответа
        // наблюдателя и чисел судьи в данные досок ничего не попадает.
        fun probes(rows: List<Reading>, offset: Int) = rows.sortedBy { it.yes }.mapIndexed { i, r ->
            CourtBoards.Fact(i + offset, checkNotNull(r.yes), r.row.id.toString())
        }
        val result = CourtBoards.examine(versions, listOf(0, 1), probes(open, 0), probes(control, 2))
        return if (result.stop == CourtBoards.Stop.FIT) result.remaining.single() == VARIED else null
    }

    private fun parse(row: Sticker, text: String): Phrase? {
        if (row.id <= 0 || row.source != SourceKind.USER_STATED.name || row.confidence != ConfidenceLevel.OBSERVED.name ||
            row.reviewPending || row.rejectedAt != null || row.basedOnId != null || row.tag.isBlank() ||
            row.content.length !in 1..MAX_TEXT || !AddressSorter.judgedRecord(row.addressRing)) return null
        when (row.place) {
            null, Place.SCREEN.name -> if (row.chat != null || row.speaker != null || row.addressRing != null) return null
            Place.DIRECT.name -> if (owner.isNullOrBlank() || row.speaker != owner || row.chat.isNullOrBlank() ||
                row.addressRing != AddressSorter.Ring.TO_AGENT.name) return null
            else -> return null
        }
        val dated = month.matchEntire(text)
        val period = dated?.let {
            val name = words.lemmas(it.groupValues[1]).intersect(months).singleOrNull() ?: return null
            Point("месяц", "${it.groupValues[2]}/$name")
        }
        val (date, time, version, body) =
            form.matchEntire(dated?.groupValues?.get(3) ?: text)?.destructured ?: return null
        val numbered = numberedSubject.matchEntire(body)
        val number = numbered?.groupValues?.get(2).orEmpty()
        val plain = if (numbered == null) body else numbered.groupValues[1] + " " + numbered.groupValues[3]
        val (tokens, state, measure) = statements.getOrPut(plain) {
            val tokens = phrases.tokens(plain)
            val measure = spectrum?.read(plain)
            if (tokens == null && measure == null) return null
            val state = tokens?.let(::state)
            val kind = SentenceKind.of(plain)
            // «Дверь» по одному окончанию похожа на просьбу. Существительное
            // и проверенное сказуемое разрешают только эту неоднозначность.
            if (kind.kind != SentenceKind.Kind.STATEMENT && !(state != null &&
                kind.kind == SentenceKind.Kind.REQUEST && kind.certainty == SentenceKind.Certainty.DOUBTFUL)) return null
            Statement(tokens, state, measure)
        }
        if (period != null && listOf(date, version, number).any { it.isNotEmpty() }) return null
        if (!ForeignSpeech.allOwn(row.content)) return null
        val point = when {
            period != null -> period
            number.isNotEmpty() -> {
                if (date.isNotEmpty() || version.isNotEmpty()) return null
                Point("номер", number)
            }
            version.isNotEmpty() -> Point("версия", version)
            date.isNotEmpty() -> {
                val day = try {
                    if ('-' in date) LocalDate.parse(date) else LocalDate.parse(date, russianDate)
                } catch (_: java.time.DateTimeException) { return null }
                if (time.isEmpty()) Point("дата", day.toString()) else {
                    val clock = try { LocalTime.parse(time) } catch (_: java.time.DateTimeException) { return null }
                    Point("момент", "$day/$clock")
                }
            }
            else -> null
        }
        val channel = CourtLearning.digest(row.place.orEmpty(), row.chat.orEmpty(), row.speaker.orEmpty(), row.tag)
        return Phrase(channel, point, tokens, row, state, measure)
    }

    private fun state(tokens: List<String>): Pair<String, Boolean>? {
        if (tokens.size != 2 && !(tokens.size == 3 && tokens[1] == "не")) return null
        val noun = tokens.first()
        val word = tokens.last()
        val names = words.analyze(noun)
        if (names.none { it.partOfSpeech == "NOUN" && it.lemma == noun && "sing" in it.tags } ||
            names.any { "Name" in it.tags || "Surn" in it.tags || "Geox" in it.tags }) return null
        val action = words.analyze(word).filter {
            "sing" in it.tags && (it.partOfSpeech in listOf("ADJS", "PRTS") ||
                it.partOfSpeech == "VERB" && ("past" in it.tags || "3per" in it.tags && "pres" in it.tags))
        }.map { opposite[it.lemma] ?: (it.lemma to true) }.distinct().singleOrNull() ?: return null
        if (!action.second && tokens.size == 3) return null
        return "$noun/${action.first}" to (action.second && tokens.size == 2)
    }

    companion object {
        // Объявленная граница короткой записи для одного или двух наблюдений.
        const val MAX_TEXT = 240
        private const val VARIED = "оба состояния"
        private val versions = listOf(CourtBoards.Version(VARIED, "0101"),
            CourtBoards.Version("только первое значение", "0000"), CourtBoards.Version("только второе значение", "1111"))
        private val russianDate = DateTimeFormatter.ofPattern("dd.MM.uuuu").withResolverStyle(ResolverStyle.STRICT)
        private val months = Month.values().map {
            it.getDisplayName(TextStyle.FULL_STANDALONE, Locale("ru"))
        }.toSet()
        private val month = Regex("""в ([а-я]+) ([1-9]\d{3}) года (.+)""")
        private val form = Regex(
            """(?:(?:(\d{4}-\d\d-\d\d|\d\d\.\d\d\.\d{4})(?: в (\d\d:\d\d))?|в версии ([1-9]\d{0,7}(?:\.\d{1,5}){0,3})) )?(.+)"""
        )
        private val numberedSubject = Regex("""([а-я]+) [№#] ?([1-9]\d{0,8}) (.+)""")
        // Если словарь допускает два разбора («открыт»), оба должны
        // означать одно и то же состояние. Двойное отрицание оставляем.
        private val opposite = mapOf(
            "открытый" to ("открыть" to true), "закрытый" to ("открыть" to false),
            "закрыть" to ("открыть" to false), "выключить" to ("включить" to false),
            "отключить" to ("подключить" to false), "недоступный" to ("доступный" to false),
        )
    }
}
