package com.uroboros.memory.judge.lab

import com.uroboros.memory.nav.PersonForm
import com.uroboros.memory.nav.TestVerbs
import java.io.File
import org.json.JSONObject
import org.junit.Test

class CourtStudyTest {
    @Test fun noLiveJudgeOrPhoneDatabase() {
        val old = Triple(PersonForm.verbs, PersonForm.words, PersonForm.lemmas)
        try {
            TestVerbs.install()
            val root = listOf(File("."), File("..")).first { it.resolve("docs/pryamoy_sud/pary_repliki.json").isFile }
            CourtStudy.run(TestVerbs.lemmas, root.resolve("app/src/main/assets/razvilka/razvilka.txt").readText())
            val data = JSONObject(root.resolve("docs/pryamoy_sud/pary_repliki.json").readText())
            val court = ShadowCourt(TestVerbs.lemmas)
            val reasons = mapOf("время" to ShadowCourt.Reason.TIME, "говорящий" to ShadowCourt.Reason.WHO,
                "о ком" to ShadowCourt.Reason.SUBJECT, "часть" to ShadowCourt.Reason.PART, "место" to ShadowCourt.Reason.PLACE)
            // Здесь нет настоящих четвёрок. Всем парам даём один и тот же
            // вход, разметку читаем только после выбора вопроса.
            for (kind in listOf("razv", "spor", "sogl", "nesv")) {
                val rows = data.getJSONArray(kind)
                var hits = 0
                val counts = mutableMapOf<ShadowCourt.Reason, Int>()
                for (i in 0 until rows.length()) {
                    val pair = rows.getJSONArray(i)
                    val read = court.read(CourtStudy.row(1, pair.getString(0)), CourtStudy.row(2, pair.getString(1)),
                        "44", CourtStudy.may)
                    counts[read.reason] = (counts[read.reason] ?: 0) + 1
                    if (kind == "razv" && reasons.getValue(pair.getString(2)) == read.reason) hits++
                }
                println("M04 $kind n=${rows.length()} ${if (kind == "razv") "axis=$hits" else ""} $counts")
            }
            // Отдельная серия для переноса. Механизм видит только обе фразы.
            val more = listOf(
                Triple("Утром я работаю.", "Вечером я не работаю.", "время"),
                Triple("Я раньше плавал.", "Теперь я не плаваю.", "время"),
                Triple("Я переехал.", "Он всё ещё живёт в Омске.", "говорящий"),
                Triple("Я хожу в бассейн.", "Ты не ходишь в бассейн.", "говорящий"),
                Triple("Колесо целое.", "Колесо велосипеда повреждено.", "о ком"),
                Triple("Андрей уехал.", "Борис остался.", "о ком"),
                Triple("Книга хорошая.", "У книги скучная глава.", "часть"),
                Triple("Мебель новая.", "На дверце шкафа царапина.", "часть"),
                Triple("Дома тепло.", "На улице холодно.", "место"),
                Triple("В офисе лампа работает.", "На даче лампа не работает.", "место"),
            )
            val guesses = more.map { (a, b) ->
                court.read(CourtStudy.row(1, a), CourtStudy.row(2, b), "44", CourtStudy.may).reason
            }
            val hits = guesses.indices.count { guesses[it] == reasons.getValue(more[it].third) }
            println("M04 transfer n=${more.size} axis=$hits $guesses")
        } finally {
            PersonForm.verbs = old.first
            PersonForm.words = old.second
            PersonForm.lemmas = old.third
        }
    }
}
