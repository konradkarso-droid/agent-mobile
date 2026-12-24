package dialogue

/** Учебные истории. Автор последнего вопроса определяет, чьё решение ищем.
 * Ожидаемые ответы не подаются в модель. */
internal object RevisionScenes {
    data class Said(val who: String, val text: String)
    data class Scene(val channel: String, val lines: List<Said>, val expected: String?)
    private fun a(text: String) = Said("Ирина", text)
    private fun b(text: String) = Said("Павел", text)

    val cases = buildList {
        val first = a("Давай сделаем синий фон и выберем режим офлайн.")
        val colour = a("Я передумала, пусть фон будет красным.")
        val question = a("Какой фон я выбрала в итоге?")
        for (chat in listOf("APP", "TELEGRAM")) {
            fun one(want: String?, vararg lines: Said) { add(Scene(chat, lines.toList(), want)) }
            one("красный", first, colour, question)
            one("офлайн", first, colour, a("А какой режим мы оставили?"))
            one("синий", first, a("А можно красный фон?"), question)
            one("красный", first, a("Вместо синего фона хочу красный. Режим не меняй."), question)
            one("онлайн", first, a("Поправка, теперь нужен режим онлайн и красный фон."),
                a("Скажи, какой режим я выбрала?"))
            one("синий", first, colour, a("Вернём синий фон."), question)
            one("дуб", a("Для стола выбираю бук."), a("Нет, лучше дуб."), a("Какой материал я выбрала?"))
            one(null, first, a("С фоном пока не решила."), question)
        }
        fun group(want: String?, vararg lines: Said) { add(Scene("GROUP", lines.toList(), want)) }
        val other = b("Мне нужен синий фон.")
        group("красный", first, colour, other, question)
        group("синий", first, other, colour, b("Какой фон я выбрал?"))
        group(null, first, colour, b("Какой фон я выбрал?"))
        group("офлайн", first, b("Мне нужен режим онлайн."), a("Какой режим я выбрала?"))
        group("онлайн", first, b("Я выбираю режим онлайн."), colour, b("Какой режим я выбрал?"))
        group("синий", first, b("Цитирую Ирину: «Нужен красный фон»."), question)
        group("красный", first, other, colour, b("А можно синий фон?"), question)
        group(null, first, other, colour, a("Какой фон выбрал Павел?"))
    }
}
