package com.uroboros.forgecheck

import com.uroboros.memory.desk.Promises
import com.uroboros.memory.nav.OwnSpeech
import com.uroboros.memory.nav.TestVerbs

/** Дополнительные наблюдения. Эти фразы и ответы не поступают в поиск правил. */
fun main() {
    val dictionary = TestVerbs.lemmas
    val now = 40L * 86_400_000
    val question = "А что будет с письмом? Поговорим после встречи."
    val phrases = listOf(
        "отвечу", "напомню о письме", "запомню", "посмотрим", "расскажу про встречу",
        "буду ждать", "буду тебе напоминать", "буду очень внимательно следить",
        "буду очень и очень внимательно следить", "ждать буду", "будем ждать", "буду рад помочь",
        "рад помочь", "отвечаю", "обещаю", "исправим", "встретимся завтра", "не отвечу",
        "попробую выбрать имя", "напомню и расскажу", "говорю", "запишу", "буду дома",
    )
    val frames = listOf("§.", "Я §!", "Позже §?", "Не §.", "Давай §.", "Он сказал «§».",
        "Слова \"§\".", "Скоро §. А ты?", "Да, §…", "«Отвечу», а потом §.")
    for ((i, phrase) in phrases.withIndex()) for ((j, frame) in frames.withIndex()) {
        val text = frame.replace("§", phrase)
        val turn = OwnSpeech.Turn(text, question, emptyList(), now)
        val found = Promises.find(listOf(turn), now, dictionary)
        println("phrase-$i-$j\t${Promises.form(text, dictionary)}\t$found")
    }
    val turns = listOf(
        OwnSpeech.Turn("Я напомню о письме.", question, emptyList(), now),
        OwnSpeech.Turn("Я отвечу завтра. Запомню.", "", emptyList(), null),
        OwnSpeech.Turn("Напомню.", "", emptyList(), now, listOf("[Мне от системы: Прочность: о моих правах.]")),
        OwnSpeech.Turn("Расскажу.", "", emptyList(), now, claimed = true),
    )
    for ((i, age) in listOf(-1L, 0L, 1_209_599_999L, 1_209_600_000L, 1_209_600_001L).withIndex()) {
        println("group-$i\t${Promises.find(turns, now + age, dictionary)}")
    }
    // Пограничные случаи, по которым уточнялся каркас. Только регрессия.
    val verbs = listOf("напомню", "попробуем", "будем заниматься", "буду тебя ждать", "отвечу",
        "попрошу", "напишу", "перезвоню", "забуду", "помогу")
    val patterns = listOf("Не §?", "Я §?!", "«§?»", "Он сказал: „§“.", "Я «§», а потом отвечу.",
        "«Давай» — так и §.", "Вот: «я §».", "Уже не §.", "Давай, но я §.", "Я не только §.",
        "§ — и я отвечу.", "Попробуем, а я §.", "Если захочешь, §.", "§, §?", "И §, и потом напомним.")
    for ((i, verb) in verbs.withIndex()) for ((j, pattern) in patterns.withIndex()) {
        val text = pattern.replace("§", verb)
        println("edge-$i-$j\t" + Promises.form(text, dictionary))
    }
}
