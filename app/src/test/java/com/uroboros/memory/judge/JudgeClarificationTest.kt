package com.uroboros.memory.judge

import com.uroboros.memory.SourceKind
import com.uroboros.memory.Sticker
import com.uroboros.memory.nav.Coordinates
import com.uroboros.memory.nav.FactAging
import com.uroboros.memory.nav.ForeignSpeech
import com.uroboros.memory.nav.OwnCorrection
import com.uroboros.memory.nav.PersonForm
import com.uroboros.memory.nav.TestVerbs
import com.uroboros.util.TextFold
import java.time.Month
import java.time.format.TextStyle
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Опыт только для личного расписания. Из четвёрки нельзя узнать недостающее
 * условие. Здесь оно задано извне: когда действует каждое утверждение?
 * Считаем кандидатов. Ничего не ставим в очередь и не меняем вердикт.
 */
class JudgeClarificationTest {
    private val owner = "tg:user:1"
    private val first = Sticker(id = 1, createdAt = 100, source = SourceKind.USER_STATED.name,
        content = "Я работаю по субботам.")
    private val second = first.copy(id = 2, createdAt = 200, speaker = owner, content = "Я не работаю по субботам.")
    private fun later(text: String) = second.copy(id = 3, createdAt = 300, content = text)

    private val periods = Month.values().map { it.getDisplayName(TextStyle.FULL_STANDALONE, Locale("ru")) }
        .toSet() + setOf("неделя", "месяц", "год")
    private val frequency = setOf("четный", "нечетный", "еженедельный", "ежемесячный")
    private val sentences = Regex("""[.!?;]+""")
    private val clauses = Regex("""[.!?;,:]+|\s+(?:и|но|а)\s+""", RegexOption.IGNORE_CASE)
    private fun terms(text: String) = FactAging.topicLemmas(text, TestVerbs.lemmas)

    private fun candidate(new: Sticker, byClause: Boolean): Boolean {
        if (new.createdAt <= maxOf(first.createdAt, second.createdAt) || new.id == first.id || new.id == second.id)
            return false
        val speaker = Coordinates.speakerOf(first, owner) ?: return false
        if (listOf(first, second, new).any {
                Coordinates.speakerOf(it, owner) != speaker || !ForeignSpeech.allOwn(it.content) ||
                    !OwnCorrection.aboutSelf(it.content)
            }) return false
        val a = terms(first.content)
        val b = terms(second.content)
        val common = a intersect b
        if (common.isEmpty()) return false
        // Для этих двух исходных записей общие понятия — «работать» и
        // «суббота». Новое условие ищем рядом с обоими, не во всей записи.
        return new.content.split(if (byClause) clauses else sentences).any { part ->
            val words = terms(part)
            words.containsAll(common) && (words - a - b).any {
                it in periods || (byClause && TextFold.fold(it) in frequency)
            }
        }
    }

    private data class Case(val record: Sticker, val useful: Boolean)

    @Test fun aSharedDayAloneDoesNotClarifyWorkingHours() {
        val old = Triple(PersonForm.verbs, PersonForm.words, PersonForm.lemmas)
        try {
            TestVerbs.install()
            val change = later("С мая я работаю только по первой субботе месяца.")
            val start = Case(change, true)
            val june = Case(later("Я работаю по субботам с июня."), true)
            val sports = Case(later("Я работаю по субботам и с мая занимаюсь спортом."), false)
            val even = Case(later("Я работаю только по чётным субботам."), true)
            val report = Case(later("Я работаю по субботам над отчётом за май."), false)
            val cases = listOf(
                start, june,
                Case(later("По субботам я хожу в бассейн."), false),
                Case(later("Я работаю по субботам в новом офисе."), false),
                Case(later("Я работаю по субботам. В мае я иду в отпуск."), false),
                Case(later(first.content), false),
                Case(later("Я работаю по субботам с мая?"), false),
                Case(later("Пётр: Я работаю по субботам с мая."), false),
                Case(change.copy(speaker = "tg:user:2"), false),
                Case(change.copy(createdAt = 150), false),
                sports, even,
                // Границы обоих правил. Дата относится к документу,
                // а слово «тружусь» не совпадает с «работаю».
                report,
                Case(later("С мая я тружусь по субботам."), true),
            )
            val basic = cases.filter { candidate(it.record, byClause = false) }
            val refined = cases.filter { candidate(it.record, byClause = true) }
            for ((variant, found) in listOf("sentence" to basic, "clause" to refined)) {
                val hits = found.count { it.useful }
                val missed = cases.count { it.useful } - hits
                println("M04 $variant useful=$hits extra=${found.size - hits} missed=$missed")
            }
            assertEquals(listOf(start, june, sports, report), basic)
            assertEquals(listOf(start, june, even, report), refined)
        } finally {
            PersonForm.verbs = old.first
            PersonForm.words = old.second
            PersonForm.lemmas = old.third
        }
    }
}
