package com.uroboros.memory.judge.lab

import com.uroboros.memory.SourceKind
import com.uroboros.memory.Sticker
import com.uroboros.memory.nav.AddressSorter
import com.uroboros.memory.nav.Coordinates
import com.uroboros.memory.nav.ForeignSpeech
import com.uroboros.memory.nav.LemmaDictionary
import com.uroboros.memory.nav.PersonForm
import com.uroboros.memory.nav.PersonKey
import com.uroboros.memory.nav.Place
import com.uroboros.util.TextFold

/**
 * Координаты указывают, кого упоминает запись. Принадлежность
 * («мой брат»), общая роль или действие между людьми не сводятся
 * к личному состоянию. Само различие персон не отменяет спор.
 */
internal class PersonReview(private val words: LemmaDictionary, private val ownerKey: String?) {
    enum class Note(val message: String) {
        SAME("Обе записи указывают на одного собеседника."),
        DIFFERENT("Указаны разные люди. Возможен спор об общем предмете или роли."),
        ASK("Речь о разных собеседниках. Могут ли обе записи быть верны одновременно?"),
        UNIQUE("Речь об одном и том же? Верно, что это возможно только для одного из двоих?"),
    }

    private data class Mention(val key: PersonKey, val predicate: String?)

    /** Для группы одного кольца мало. Например, упоминание агента
     * ещё не говорит, к кому относится «ты» внутри той же фразы. */
    private fun mention(row: Sticker): Mention? {
        // Отдельная цитата без подписи может пройти как собственная речь.
        // Ограничиваем наблюдение простыми фразами без кавычек и разметки.
        if (!plain.matches(row.content.trim()) || !ForeignSpeech.allOwn(row.content)) return null
        val speaker = Coordinates.speakerOf(row, ownerKey) ?: return null
        val listener = when (row.place) {
            null, Place.SCREEN.name -> {
                if (row.chat != null || row.speaker != null || row.addressRing != null) return null
                Coordinates.addresseeOf(speaker) ?: return null
            }
            Place.DIRECT.name -> {
                if (row.chat.isNullOrBlank() || row.speaker.isNullOrBlank() ||
                    row.source != SourceKind.USER_STATED.name || row.addressRing != AddressSorter.Ring.TO_AGENT.name ||
                    speaker == PersonKey.AGENT) return null
                PersonKey.AGENT
            }
            else -> return null
        }
        val text = row.content
        val form = PersonForm.of(text)
        if (form.unclear || form.imperative || form.aboutSpeaker == form.aboutAddressee) return null
        val person = Coordinates.aboutOf(text, speaker, listener).persons.singleOrNull() ?: return null
        return Mention(person, predicate(text, form.aboutSpeaker))
    }

    private val plain = Regex("""[а-яА-ЯёЁ ]+[.!]?""")
    private val simple = Regex("""(?:(я|ты) )?(не )?([а-я]+)[.!]?""")

    /** Разрешаем только один личный глагол настоящего времени или
     * краткое состояние с явно названным лицом. Словарь не доказывает
     * антонимию. Разные признаки дают лишь повод проверить объяснение. */
    private fun predicate(text: String, first: Boolean): String? {
        val (subject, negative, word) = simple.matchEntire(TextFold.fold(text.trim()))?.destructured ?: return null
        if (subject.isNotEmpty() && subject != (if (first) "я" else "ты")) return null
        val forms = words.analyze(word)
        val verb = forms.filter {
            it.partOfSpeech == "VERB" && "sing" in it.tags && "pres" in it.tags &&
                (if (first) "1per" else "2per") in it.tags
        }.map { it.lemma }.distinct().singleOrNull()
        if (verb != null) return negative + verb
        if (subject.isEmpty() || forms.none {
                it.partOfSpeech == "ADVB" || (it.partOfSpeech == "ADJS" && "sing" in it.tags)
            }) return null
        return negative + word
    }

    /** Одна и та же названная роль, вещь или действие с предметом.
     * Зависимые слова сравниваются дословно. «Только утром», «свой»,
     * отрицания и неизвестные продолжения за ограничение не принимаем. */
    private fun claim(text: String): List<String>? {
        val w = TextFold.fold(text.trim()).trimEnd('.', '!').split(' ')
        fun noun(i: Int) = words.analyze(w[i]).any { it.partOfSpeech == "NOUN" }
        val single = setOf("единственный", "единственная", "единственное")
        val pronouns = setOf("я", "ты")
        return when {
            w.size in 3..4 && w[0] in pronouns && w[1] in single &&
                (2..w.lastIndex).all(::noun) -> w.drop(1)
            w.size in setOf(4, 6) && w[0] == "у" && w[1] in setOf("меня", "тебя") &&
                w[2] in single && noun(3) && (w.size == 4 || (w[4] == "от" && noun(5))) ->
                listOf("у") + w.drop(2)
            w.size == 4 && w[0] == "только" && w[1] in pronouns && noun(3) -> {
                val verb = predicate(w[2], w[1] == "я") ?: return null
                listOf("только", verb, w[3])
            }
            else -> null
        }
    }

    /** Совместимы ли два положительных свидетельства при допущении
     * «только один» и без него? Ни одна версия не считается доказанной. */
    fun soleClaim(a: Sticker, b: Sticker): Boolean {
        val left = claim(a.content) ?: return false
        if (left != claim(b.content)) return false
        val facts = listOf(CourtBoards.Fact(0, true, "record-${a.id}"), CourtBoards.Fact(1, true, "record-${b.id}"))
        val versions = listOf("00", "01", "10", "11").map { CourtBoards.Version(it, it) }
        fun check(cases: List<CourtBoards.Version>) = CourtBoards.examine(cases, listOf(0, 1), facts).stop
        return check(versions.dropLast(1)) == CourtBoards.Stop.REFUTED && check(versions) == CourtBoards.Stop.NO_CONTROL
    }

    fun inspect(a: Sticker, b: Sticker): Note? {
        if (a.id == b.id || a.place != b.place || a.chat != b.chat) return null
        if (a.place == Place.DIRECT.name && a.speaker != b.speaker) return null
        val x = mention(a) ?: return null
        val y = mention(b) ?: return null
        if (x.key == y.key) return Note.SAME
        return if (x.predicate != null && y.predicate != null && x.predicate != y.predicate) Note.ASK
        else Note.DIFFERENT
    }
}
