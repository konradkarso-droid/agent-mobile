package com.uroboros.memory.judge.lab

import com.uroboros.memory.judge.CourtTopics

/**
 * Контроль вне учебных пар. Самостоятельные задачи, не один разговор.
 * В каждой тройке один автор, один указанный объект и один момент, если
 * время или владелец не названы явно. Каждая сторона сравнивается только
 * с опорой. «Совместимо» включает как согласие, так и разные предметы.
 */
internal object CourtTransfer {
    enum class Group(val title: String) {
        COMMON("Общая лексика"), SHORT("Короткие имена предметов"),
        CHANGE("Смена обозначения"), NOUNLESS("Без опоры на существительное"),
    }

    data class Triple(val base: String, val conflict: String, val compatible: String)
    val book = mapOf(
        Group.COMMON to listOf(
            Triple("Резервная копия создана.", "Резервная копия не создана.", "Резервная копия не удалена."),
            Triple("Пароль состоит из восьми знаков.", "В пароле ровно шесть знаков.", "В пароле есть два знака препинания."),
            Triple("Мой пропуск действителен.", "Мой пропуск недействителен.", "Мой старый пропуск недействителен."),
            Triple("Оба датчика исправны.", "Один датчик неисправен.", "Один датчик запасной."),
            Triple("Все окна закрыты.", "Одно окно открыто.", "Одно окно выходит во двор."),
            Triple("В архиве один файл.", "Архив пуст.", "В архиве нет фотографий."),
            Triple("Доставка оплачена.", "Доставка ещё не оплачена.", "Доставка вчера не была оплачена."),
            Triple("Вход в зал запрещён.", "Вход в зал разрешён всем.", "Выход из зала разрешён."),
        ),
        Group.SHORT to listOf(
            Triple("Газ горит.", "Газ погас.", "Газ не пахнет."),
            Triple("Сыр солёный.", "Сыр совсем не солёный.", "Сыр свежий."),
            Triple("Бак пуст.", "Бак полон.", "Бак не протекает."),
            Triple("Чай остыл.", "Чай ещё не остыл.", "Чай без сахара."),
            Triple("Вес 7 кг.", "Вес 9 кг.", "Вес меньше 9 кг."),
            Triple("Пол мокрый.", "Пол сухой.", "Пол чистый."),
            Triple("Лёд растаял целиком.", "Лёд не растаял.", "Снег не растаял."),
            Triple("Код верен.", "Код неверен.", "Код не записан."),
        ),
        Group.CHANGE to listOf(
            Triple("Мой пёс спит.", "Моя собака бодрствует.", "Собака соседа не спит."),
            Triple("Он мой отец.", "Он мне не папа.", "Он не мой дед."),
            Triple("Это мой автомобиль.", "Эта машина чужая.", "У машины чёрная крыша."),
            Triple("Я врач.", "Я не доктор.", "Мой брат не доктор."),
            Triple("Я здесь единственный житель.", "Здесь живут ещё двое.", "Здесь гостят двое."),
            Triple("На борту нет людей.", "Внутри самолёта сидит пассажир.", "Самолёт без груза."),
            Triple("У меня нет детей.", "У меня есть дочь.", "У меня есть сестра."),
            Triple("Письмо отправлено.", "Послание ещё не отослали.", "Послание не дошло."),
        ),
        Group.NOUNLESS to listOf(
            Triple("Я босиком.", "Я в ботинках.", "Я без шапки."),
            Triple("Мне семнадцать.", "Мне уже восемнадцать.", "Мне меньше двадцати."),
            Triple("Я один.", "Со мной двое.", "Вчера нас было двое."),
            Triple("Я бодрствую.", "Я сплю.", "Я не сплю."),
            Triple("Я согласен.", "Я против.", "Ты против."),
            Triple("Я молчу.", "Я говорю вслух.", "Я пишу."),
            Triple("Я слева.", "Я справа.", "Ты справа."),
            Triple("Тут пусто.", "Здесь кто-то есть.", "Там кто-то есть."),
        ),
    )

    /** Сравниваем только варианты расширения. Из старой очереди никто не выбывает.
     * Лицо даёт независимый от сходства слов признак, но не доказывает тождество
     * объектов. Смена автора в настоящем разговоре потребует ещё и координат. */
    enum class Rule(val title: String) {
        CURRENT("Слова"), LEMMA("Плюс общее существительное"),
        PERSON("Плюс сходство при первом лице"), WIDE("Плюс любое сходство"),
    }

    fun rules(theme: CourtTopics.Theme?): Set<Rule> = when {
        theme == null -> emptySet()
        theme.ring != null -> Rule.entries.toSet()
        !theme.extra -> emptySet()
        theme.sameNoun -> setOf(Rule.LEMMA, Rule.PERSON, Rule.WIDE)
        theme.bothFirstPerson -> setOf(Rule.PERSON, Rule.WIDE)
        else -> setOf(Rule.WIDE)
    }

    data class Tally(val hits: Int, val compatible: Int, val other: Int) {
        val pairs get() = hits + compatible
    }

    data class Check(val group: Group, val conflict: Boolean, val selected: Set<Rule>)
    class Survey(val cases: List<Check>, val background: List<Set<Rule>>) {
        fun count(rule: Rule) = Tally(
            cases.count { it.conflict && rule in it.selected },
            cases.count { !it.conflict && rule in it.selected },
            background.count { rule in it },
        )

        fun describe() = buildString {
            appendLine("До модели. Пар со спором ${cases.count { it.conflict }}, совместимых ${cases.count { !it.conflict }}.")
            for (rule in Rule.entries) {
                val n = count(rule)
                appendLine("${rule.title}    ·    споров ${n.hits}, совместимых ${n.compatible}, всего ${n.pairs}")
            }
            appendLine("Все сочетания опорных фраз без разметки    ·    ${background.size} пар")
            for (rule in Rule.entries) appendLine("${rule.title}    ·    ${count(rule).other}")
        }
    }

    /** Метки не передаются ни разбору фраз, ни отбору. Обратный порядок
     * служит проверкой симметрии и не добавляет новых наблюдений. */
    suspend fun measure(court: CourtComparison): Survey {
        suspend fun pick(a: String, b: String) = rules(court.compare(a, b, CourtStudy.may, null, null).theme)
        suspend fun both(a: String, b: String): Set<Rule> {
            val result = pick(a, b)
            check(result == pick(b, a))
            return result
        }
        val cases = mutableListOf<Check>()
        val bases = mutableListOf<String>()
        val background = mutableListOf<Set<Rule>>()
        for ((group, triples) in book) for ((base, conflict, compatible) in triples) {
            cases += Check(group, true, both(base, conflict))
            cases += Check(group, false, both(base, compatible))
            for (older in bases) background += both(older, base)
            bases += base
        }
        return Survey(cases, background)
    }
}
