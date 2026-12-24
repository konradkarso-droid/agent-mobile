package com.uroboros.memory.judge.lab

import com.uroboros.memory.nav.LemmaDictionary
import com.uroboros.memory.nav.PersonForm
import com.uroboros.memory.nav.RetellTable
import java.io.File

/** Только отдельный процесс стенда. Для опыта важны даже слова,
 * у которых и до расширения лицо угадывалось по окончанию. */
internal fun wordStudy(list: File, reference: File, trial: File, oldPairs: File, pairs: File) {
    val base = reference.bufferedReader().useLines { LemmaDictionary.read(it) }
    val original = PersonForm.lemmas
    val verbs = PersonForm.verbs
    val added = list.readLines().map { it.split(' ') }
    require(added.isNotEmpty() && added.all { it.size == 3 || it.size == 10 })
    val forms = added.flatten()
    require(forms.distinct().size == forms.size && forms.all { base.analyze(it).isEmpty() })
    val updated = trial.bufferedReader().useLines { LemmaDictionary.read(it) }
    val token = Regex("[а-яё]+")
    val known = (PersonCases.all + CourtTransfer.book.values.flatten().flatMap {
        listOf(it.base to it.conflict, it.base to it.compatible)
    }).flatMap { (a, b) -> token.findAll("$a $b".lowercase()).map { it.value }.toList() }.toSet()
    check(known.all { base.analyze(it).toSet() == updated.analyze(it).toSet() })
    println("Разных слов в двух наборах ${known.size}, отсутствовало ${known.count { base.analyze(it).isEmpty() }}.")
    for ((lemma, first, second) in added) {
        check(updated.lemmas(lemma) == setOf(lemma))
        for ((word, tag) in listOf(first to "1per", second to "2per")) {
            val entry = updated.analyze(word).single()
            check(entry.lemma == lemma && entry.partOfSpeech == "VERB" && tag in entry.tags)
            check(base.analyze(word + "ь") == updated.analyze(word + "ь"))
        }
    }
    val controls = listOf("пушу", "баню", "проверь", "проверьте", "соберите", "пишу", "гугли", "гуглите")
    check(controls.all { base.analyze(it).toSet() == updated.analyze(it).toSet() })
    fun count(name: String, dict: LemmaDictionary, table: File) {
        PersonForm.verbs = table.bufferedReader().useLines { RetellTable.readStems(it) }
        PersonForm.lemmas = dict
        val shadow = ShadowCourt(dict)
        val speaker = added.count { (_, a, _) -> PersonForm.ofSentence(a) == setOf(PersonForm.Person.FIRST) }
        val listener = added.count { (_, _, b) -> PersonForm.ofSentence(b) == setOf(PersonForm.Person.SECOND) }
        val questions = added.count { (_, a, b) ->
            val x = CourtStudy.row(1, a.replaceFirstChar { it.uppercase() } + ".")
            val y = CourtStudy.row(2, "Не $b.")
            shadow.personNote(x, y, "11") == PersonReview.Note.ASK
        }
        val requests = (forms + controls).filter { PersonForm.firstWordIsRequest(it) }
        println("$name. Как просьба распознаны $requests.")
        println("$name из ${added.size}. Первое лицо $speaker, второе $listener, вопросов при заданных 1 / 1 $questions.")
    }
    try {
        count("Исходный", base, oldPairs)
        count("Дополненный", updated, pairs)
    } finally {
        PersonForm.lemmas = original
        PersonForm.verbs = verbs
    }
}
