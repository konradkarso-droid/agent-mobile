package com.uroboros.memory.judge.lab

import com.uroboros.memory.SentenceKind
import com.uroboros.memory.Sentences
import com.uroboros.memory.Sticker
import com.uroboros.memory.judge.MemoryJudge
import com.uroboros.memory.nav.Coordinates
import com.uroboros.memory.nav.ForeignSpeech
import com.uroboros.memory.nav.LemmaDictionary
import com.uroboros.memory.nav.PersonKey
import com.uroboros.memory.nav.Place
import com.uroboros.util.TextFold
import java.time.DayOfWeek
import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Locale
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters.dayOfWeekInMonth

/** На входе копии пары и двух уже прочитанных цифр. Ошибка чтения,
 * чужое высказывание и несравнимые темы не становятся «четвёркой». */
internal class ShadowCourt(private val lexicon: LemmaDictionary, private val ownerKey: String? = null) {
    enum class Reason(val message: String) {
        PASS("Эта пара не требует разбора четвёрки."),
        SKIP("Недостаточно данных для сравнения."),
        WHO("В обеих записях речь об одном человеке?"),
        SOURCE("Это собственные слова одного человека или пересказ чужих?"),
        PART("Речь идёт о целом или только об одной его части?"),
        PLACE("Речь об одном и том же месте?"),
        SUBJECT("Речь об одном и том же предмете?"),
        TIME("За какой период верно каждое утверждение?"),
    }

    data class Reading(val reason: Reason, val schedule: Schedule? = null)

    private val words = Regex("""[\p{L}]+""")
    private val weekdays = listOf("понедельник", "вторник", "среда", "четверг", "пятница", "суббота", "воскресенье")
    private val parts = setOf("часть", "пункт", "строчка", "строка", "фрагмент", "раздел", "глава")
    private val places = setOf("дома", "дача", "город", "офис", "улица", "квартира", "школа")
    private val times = setOf("сейчас", "раньше", "вчера", "теперь", "завтра", "утром", "вечером", "сегодня",
        "неделя", "вечер", "месяц", "ночь", "позавчера", "потом", "пока", "уже", "недавно")

    private fun tokens(text: String) = words.findAll(TextFold.fold(text)).map { it.value }.toList()
    private fun terms(text: String) = tokens(text).flatMap { word ->
        lexicon.analyze(word).filter { it.partOfSpeech in setOf("NOUN", "VERB", "ADJF", "ADJS") }
            .map { it.lemma } + word
    }.toSet()

    private fun speaker(s: Sticker) = Coordinates.speakerOf(s, ownerKey)
    private fun statement(s: Sticker) = s.content.length in 1..1500 && !s.reviewPending && s.rejectedAt == null &&
        Sentences.split(s.content).size == 1 && '?' !in s.content &&
        SentenceKind.of(s.content).kind == SentenceKind.Kind.STATEMENT

    /** Узкая форма «я [не] делаю по …». Прочие слова не отбрасываем,
     * иначе «работаю над отчётом за май» превратится в график на май. */
    private val simple = Regex("""[\p{L} ]+[.!]?""")
    private val event = Regex("""я (не )?([а-я]+) (\d{4}-\d{2}-\d{2})[.!]?""")
    private val period = Regex("""в ([а-я]+) (\d{4}) года (я [а-я ]+)[.!]?""")
    private data class Action(val verb: String, val day: DayOfWeek, val positive: Boolean)
    private fun action(text: String): Action? {
        val w = tokens(text)
        if (!simple.matches(text.trim())) return null
        if (w.size !in 4..5 || w.first() != "я" || w[w.size - 2] != "по") return null
        if (w.size == 5 && w[1] != "не") return null
        val verb = lexicon.analyze(w[w.size - 3]).filter { it.partOfSpeech == "VERB" && "1per" in it.tags && "sing" in it.tags && "pres" in it.tags }
            .map { it.lemma }.distinct().singleOrNull() ?: return null
        val day = lexicon.lemmas(w.last()).intersect(weekdays.toSet()).singleOrNull() ?: return null
        return Action(verb, DayOfWeek.of(weekdays.indexOf(day) + 1), w.size == 4)
    }

    fun read(a: Sticker, b: Sticker, votes: String, beginning: YearMonth): Reading {
        if (votes.length != 2 || votes.any { it !in '1'..'4' } || '4' !in votes ||
            MemoryJudge.verdictOf(votes[0], votes[1]) != MemoryJudge.Verdict.NO_DISPUTE)
            return Reading(Reason.PASS)
        return inspect(a, b, beginning)
    }

    private val people = PersonReview(lexicon, ownerKey)

    fun personNote(a: Sticker, b: Sticker, votes: String): PersonReview.Note? {
        // Если модель сама запросила сведения, работает её отдельный
        // разбор. При двух прочитанных цифрах проверяем исключительность
        // даже при расхождении порядков. Вердикт от этого не меняется.
        if (votes.length != 2 || votes.any { it !in '1'..'3' }) return null
        if (!statement(a) || !statement(b)) return null
        val note = people.inspect(a, b) ?: return null
        if (votes == "11") return note
        return if (note == PersonReview.Note.DIFFERENT && people.soleClaim(a, b))
            PersonReview.Note.UNIQUE else null
    }

    private val context = ContextReview(lexicon)

    fun questions(a: Sticker, b: Sticker, votes: String, sameDay: Boolean): List<ContextReview.Axis> {
        if (votes != "11" || !statement(a) || !statement(b)) return emptyList()
        return context.alternatives(a, b, people, sameDay)
    }

    /** Общая дата не установлена. Выбираем только вопрос, не утверждаем,
     * что дни разные, и не подставляем день сохранения записи или сообщения.
     * Координаты участников проверяются до сравнения действия. */
    fun missingContext(a: Sticker, b: Sticker, votes: String): ContextReview.Axis? {
        if (votes != "11" || !statement(a) || !statement(b) ||
            a.place !in listOf(null, Place.SCREEN.name)) return null
        return when (people.inspect(a, b)) {
            PersonReview.Note.DIFFERENT -> ContextReview.Axis.WHO.takeIf { context.sameAction(a, b) }
            PersonReview.Note.SAME -> ContextReview.Axis.WHEN.takeIf {
                actionTime.split(a.content, b.content) != null
            }
            else -> null
        }
    }

    /** Проверяем основание уже заявленного спора. Смена даты может
     * сделать обе фразы верными, но не доказывает, что так и случилось.
     * Поэтому единственный выход здесь — вопрос на стенде. */
    fun timeChallenge(a: Sticker, b: Sticker, beginning: YearMonth): String? {
        val x = status(a.content) ?: return null
        val y = status(b.content) ?: return null
        if (x.subject != y.subject || x.property != y.property || x.positive == y.positive ||
            x.time == y.time || (x.time in current && y.time in current)) return null
        if (inspect(a, b, beginning).reason != Reason.TIME) return null

        return compareMoments(a, b, x.positive to y.positive)
    }

    private val actionTime = ActionTime(lexicon)

    /** Отдельная проверка в опыте диалога. Сигнал Развилки к этому
     * вопросу отношения не имеет. */
    fun actionTimeChallenge(a: Sticker, b: Sticker, votes: String, sameDay: Boolean): String? {
        if (!sameDay || votes != "11" || !statement(a) || !statement(b)) return null
        if (a.place !in listOf(null, Place.SCREEN.name) ||
            people.inspect(a, b) != PersonReview.Note.SAME) return null
        return compareMoments(a, b, actionTime.split(a.content, b.content) ?: return null)
    }

    /** По запросу владельца проверяем ещё не судившуюся пару.
     * Здесь нет ни одной цифры модели. Вопрос не попадает в обучение. */
    fun beforeTrial(a: Sticker, b: Sticker, month: YearMonth): String? {
        val form = com.uroboros.memory.judge.CourtStates(lexicon).match(a.content, b.content)
        if (form?.person == "мне") {
            if (a.id == b.id || a.place != b.place || a.chat != b.chat ||
                speaker(a) == null || speaker(a) != speaker(b)) return null
            return compareMoments(a, b, form.positiveFirst to !form.positiveFirst)
        }
        return when (val reason = inspect(a, b, month).reason) {
            Reason.PASS, Reason.SKIP -> null
            else -> reason.message
        }
    }

    private fun compareMoments(a: Sticker, b: Sticker, signs: Pair<Boolean, Boolean>): String? {
        // Два наблюдения в один момент конфликтуют. Проверяем, существует
        // ли хотя бы одна версия, где моменты различаются. Свидетельства
        // самих сторон не могут быть независимым контролем этой версии.
        val left = CourtBoards.Fact(0, signs.first, "record-${a.id}")
        val right = CourtBoards.Fact(0, signs.second, "record-${b.id}")
        fun test(other: CourtBoards.Fact) =
            CourtBoards.examine(states, listOf(0, 1), listOf(left, other)).stop
        if (test(right) != CourtBoards.Stop.CONFLICT ||
            test(right.copy(probe = 1)) != CourtBoards.Stop.NO_CONTROL) return null
        return "В разное время обе записи могли быть верны. Они относятся к одному моменту?"
    }

    private val current = setOf("", "сейчас", "теперь", "сегодня")
    private val states = listOf("00", "01", "10", "11").map { CourtBoards.Version(it, it) }
    private data class Status(val subject: String, val property: String, val positive: Boolean, val time: String)

    /** Только состояние одного названного предмета. Составные предложения,
     * интервалы, иной предмет или дополнительное отрицание оставляем судье. */
    private fun status(text: String): Status? {
        if (!simple.matches(text.trim())) return null
        val words = tokens(text)
        val dates = words.filter { it in current || it in setOf("вчера", "позавчера", "завтра") }
        if (dates.size > 1 || dates.singleOrNull()?.let { words.indexOf(it) > 1 } == true) return null
        val body = words - dates.toSet()
        // В словаре падеж сохранён только для имён людей. Для предмета
        // оставляем узкую форму единственного числа, совпавшую с леммой.
        if (body.size !in 2..4 || lexicon.analyze(body.first()).none {
                it.partOfSpeech == "NOUN" && "sing" in it.tags && it.lemma == body.first()
            })
            return null
        if (lexicon.analyze(body.last()).none { (it.partOfSpeech == "PRTS" || it.partOfSpeech == "ADJS") && "sing" in it.tags })
            return null
        val middle = body.drop(1).dropLast(1)
        val negated = middle.firstOrNull() == "не"
        val rest = middle.drop(if (negated) 1 else 0)
        if (rest.isNotEmpty() && rest.singleOrNull() !in setOf("был", "была", "было", "были", "будет", "будут"))
            return null
        return Status(body.first(), body.last(), !negated, dates.firstOrNull().orEmpty())
    }

    private fun inspect(a: Sticker, b: Sticker, beginning: YearMonth): Reading {
        if (a.id == b.id || a.chat != b.chat || a.place != b.place || !statement(a) || !statement(b))
            return Reading(Reason.SKIP)
        if (!ForeignSpeech.allOwn(a.content) || !ForeignSpeech.allOwn(b.content)) return Reading(Reason.SOURCE)
        val sa = speaker(a) ?: return Reading(Reason.SKIP)
        val sb = speaker(b) ?: return Reading(Reason.SKIP)
        val pa = Coordinates.aboutOf(a.content, sa, if (a.chat == null) Coordinates.addresseeOf(sa) else null)
        val pb = Coordinates.aboutOf(b.content, sb, if (b.chat == null) Coordinates.addresseeOf(sb) else null)
        val left = terms(a.content)
        val right = terms(b.content)
        val shared = (left intersect right).any { word ->
            word.length >= 3 && lexicon.analyze(word).any { it.partOfSpeech in setOf("NOUN", "VERB", "INFN") }
        }
        if (!pa.unclear && !pb.unclear && pa.persons.isNotEmpty() && pb.persons.isNotEmpty() &&
            pa.persons.intersect(pb.persons).isEmpty()) return Reading(if (shared) Reason.WHO else Reason.SKIP)
        if (sa != sb) return Reading(if (shared) Reason.SOURCE else Reason.SKIP)

        val x = action(a.content)
        val y = action(b.content)
        if (x != null && y != null && x == y.copy(positive = !y.positive) && !pa.unclear && pa.persons == setOf(sa) && pb == pa) {
            val positive = if (x.positive) a else b
            val pattern = positive.content.trim().trimEnd('.', '!')
            return Reading(Reason.TIME, Schedule(sa, a.chat, a.place, maxOf(a.createdAt, b.createdAt),
                setOf(a.id, b.id), pattern, x.day, beginning))
        }

        // Для остальных форм результат ограничен одним вопросом. Тематическое
        // сходство не устраняет ни одну версию и не устанавливает спор.
        if (left == right) return Reading(Reason.SKIP)
        fun differs(axis: Set<String>) = (left intersect axis) != (right intersect axis)
        fun nouns(side: Set<String>) = side.filter { word ->
            lexicon.analyze(word).any { it.partOfSpeech == "NOUN" }
        }.toSet()
        val leftNouns = nouns(left)
        val rightNouns = nouns(right)
        // Два разных указания времени заслуживают вопроса даже при смене
        // глагола. Одного «сегодня» в посторонней фразе недостаточно.
        val t = times + weekdays
        val bothDated = left.any { it in t } && right.any { it in t }
        return Reading(when {
            differs(t) && (bothDated || shared) -> Reason.TIME
            !shared -> Reason.SKIP
            differs(parts) -> Reason.PART
            differs(places) -> Reason.PLACE
            (leftNouns intersect rightNouns).isNotEmpty() && leftNouns != rightNouns -> Reason.SUBJECT
            else -> Reason.SKIP
        })
    }

    /** Месяцы задаёт опыт. Дату сообщения нельзя принимать за дату события. */
    class Schedule(
        val subject: PersonKey, val chat: String?, val place: String?, val after: Long,
        val originals: Set<Long>, val pattern: String, day: DayOfWeek, month: YearMonth,
    ) {
        val dates = listOf(1, 2, 3).flatMap { occurrence ->
            listOf(month, month.plusMonths(1)).map { it.atDay(1).with(dayOfWeekInMonth(occurrence, day)) }
        }
        val open = listOf(0, 2, 1, 3)
        val versions = listOf(
            CourtBoards.Version("Каждый раз", "111111"),
            CourtBoards.Version("Ни разу", "000000"),
            CourtBoards.Version("Только во втором месяце", "010101"),
            CourtBoards.Version("Только в первом месяце", "101010"),
            CourtBoards.Version("Только в первую неделю каждого месяца", "110000"),
        )
        fun question(probe: Int) = "Для записи «$pattern» это было верно ${dates[probe]}?"
    }

    /** Одна фраза о целом месяце остаётся одним источником. На закрытые
     * даты её не распространяем. День публикации не заменяет год события. */
    fun observations(s: Schedule, row: Sticker): List<CourtBoards.Fact> {
        evidence(s, row)?.let { return listOf(it) }
        if (!sameSource(s, row)) return emptyList()
        val m = period.matchEntire(TextFold.fold(row.content.trim())) ?: return emptyList()
        val claim = action(m.groupValues[3]) ?: return emptyList()
        if (claim.copy(positive = true) != action(s.pattern)) return emptyList()
        val names = lexicon.lemmas(m.groupValues[1])
        return s.open.filter { i ->
            val day = s.dates[i]
            day.year == m.groupValues[2].toInt() &&
                day.month.getDisplayName(TextStyle.FULL_STANDALONE, Locale("ru")) in names
        }.map { CourtBoards.Fact(it, claim.positive, "record-${row.id}") }
    }

    private fun sameSource(s: Schedule, row: Sticker) =
        row.id !in s.originals && row.createdAt > s.after && speaker(row) == s.subject &&
            row.chat == s.chat && row.place == s.place && statement(row) && ForeignSpeech.allOwn(row.content)

    /** Отдельно датированная, более новая запись о том же действии.
     * Существование опорной даты проверяем до передачи факта доскам. */
    fun evidence(s: Schedule, row: Sticker, control: Boolean = false): CourtBoards.Fact? {
        if (!sameSource(s, row)) return null
        val m = event.matchEntire(TextFold.fold(row.content.trim())) ?: return null
        val date = runCatching { LocalDate.parse(m.groupValues[3]) }.getOrNull() ?: return null
        val slot = s.dates.indexOf(date)
        if (slot < 0 || (slot in s.open) == control) return null
        val verb = lexicon.analyze(m.groupValues[2]).filter {
            it.partOfSpeech == "VERB" && "past" in it.tags && "sing" in it.tags
        }.map { it.lemma }.distinct().singleOrNull() ?: return null
        if (verb != action(s.pattern)?.verb) return null
        return CourtBoards.Fact(slot, m.groupValues[1].isEmpty(), "record-${row.id}")
    }
}
