package com.uroboros.memory.judge.lab

import com.uroboros.memory.judge.MemoryJudge
import com.uroboros.memory.judge.lab.LateCourt.Cause
import com.uroboros.memory.judge.lab.LateCourt.Finding
import com.uroboros.memory.judge.lab.LateCourt.Observation
import com.uroboros.memory.judge.lab.LateCourt.Step

/** Отложенные сообщения и записи проверки заданы отдельно от ответов
 * Falcon. В ранние запросы они не попадают. Сцены не связаны между собой. */
internal object LateStudy {
    private data class News(val number: Int, val text: String, val a: Observation, val b: Observation)

    private fun follow(dialogue: Boolean): List<News> {
        fun correction(i: Int, item: String, first: Boolean = true): News {
            val a = Observation("автор", "один момент", item, first)
            return News(i, "Первая запись ошибочна, вторая верна.", a, a.copy(yes = !first))
        }
        fun day(i: Int, item: String) = News(i, "Эти записи относятся к разным дням.",
            Observation("Александр", "сегодня", item, true), Observation("Александр", "вчера", item, false))
        return if (dialogue) listOf(
            day(3, "письмо"), day(8, "карта"), day(13, "копия чертежа"), day(18, "первая страница"),
        ) else listOf(
            correction(3, "чтение журнала"),
            News(4, "Первая запись про меня, вторая про тебя.",
                Observation("автор", "сегодня", "журнал", true), Observation("Александр", "сегодня", "журнал", false)),
            News(6, "Это было в разное время.",
                Observation("автор", "сегодня", "журнал", true), Observation("автор", "вчера", "журнал", false)),
            correction(11, "опоздание", false), correction(13, "открытие люка", false),
            correction(19, "отмена занятия"),
        )
    }

    fun replay(dialogue: Boolean, tickets: List<KnowledgeForge.Ticket>): String {
        val loop = LateCourt()
        val pairs = ForgeBench.cases(dialogue)
        fun key(n: Int) = StreamKey("автор", "сцена ${n - 1}", "задача")
        require(pairs.size == tickets.size)
        // Заранее регистрируем ВСЕ пары. Будущая поправка ещё неизвестна.
        for ((i, row) in pairs.withIndex())
            loop.watch(key(i + 1), 2L * i + 1, 2L * i + 2, row.a, row.b, tickets[i])
        var at = tickets.size * 2L
        val news = follow(dialogue)
        for ((n, text) in news) {
            at++
            loop.hear(at, key(n), n * 2L, text, at)
        }
        val checked = news.reversed().mapNotNull { (n, _, a, b) ->
            at++
            val report = loop.verify(at, key(n), n * 2L, at, a, b) ?: return@mapNotNull null
            report.finding?.let { it to n }
        }
        return buildString {
            appendLine("Поздняя сверка · продолжения и контроль учебные, показания суда сохранены.")
            appendLine("Проверено ${checked.size} из ${news.size} продолжений. Без продолжения ${pairs.size - news.size}.")
            for ((finding, name) in listOf(Finding.QUEUE to "Пропуск до сита", Finding.SIEVE to "Отсев ситом",
                Finding.MISSED to "Пропуск после чтения", Finding.FALSE_ALARM to "Ложная тревога",
                Finding.AGREES to "Совпадение")) {
                val numbers = checked.filter { it.first == finding }.map { it.second }.sorted()
                appendLine("$name · ${numbers.joinToString().ifEmpty { "нет" }}")
            }
        }
    }

    /** Вся обратная связь здесь приходит текстом. Показания о разных
     * датах принадлежат одному автору, общей истинности это не доказывает. */
    private fun calendar(court: CourtComparison): String {
        val key = StreamKey("автор", "лента", "работа")
        val loop = LateCourt(court.shadow)
        val forge = KnowledgeForge(court, ForkMeter.MODEL, object : MemoryJudge.Llm {
            override suspend fun answer(system: String, request: String) = "4"
        }, selection = null)
        val a = CourtStudy.row(1, CourtStudy.FIRST)
        val b = CourtStudy.row(2, CourtStudy.SECOND)
        val month = java.time.YearMonth.of(2026, 10)
        val ticket = immediate { forge.submit(a, b, key, month) }
        checkNotNull(loop.watch(key, 1, 2, a.content, b.content, ticket, month))
        fun line(i: Long, text: String) = loop.hear(i, key, null, text, i)
        val clue = checkNotNull(line(3, "С ноября у меня пятидневка."))
        check(clue.next == Cause.PERIOD && clue.remaining == 5)
        check(line(4, "До ноября я работал по субботам, а с ноября не работаю.")?.step == Step.NEED_CONTROL)
        check(line(5, "Я работал 2026-10-17.")?.step == Step.NEED_CONTROL)
        val done = checkNotNull(line(6, "Я не работал 2026-11-21."))
        check(done.learned && done.cause == Cause.PERIOD && forge.texts == 2)
        return "График · учебный ответ 4 / 4. Смена периода согласуется с двумя датированными репликами."
    }

    /** Проверяем весь путь без весов. На каждом ходу сначала снимаем
     * прогноз. Только потом предъявляем реплику и последующую сверку. */
    fun demo(court: CourtComparison): String = buildString {
        val forge = KnowledgeForge(court, ForkMeter.MODEL, object : MemoryJudge.Llm {
            override suspend fun answer(system: String, request: String) = "1"
        }, selection = null)
        val loop = LateCourt()
        val key = StreamKey("автор", "лента", "работа")
        val days = listOf("субботам", "пятницам", "средам", "четвергам", "воскресеньям", "вторникам")
        var ordinary = 0
        var hits = 0
        appendLine("Учебный разговор. Цифры суда заданы, модель не запущена.")
        appendLine(calendar(court))
        for ((i, day) in days.withIndex()) {
            val n = 10L * i
            val a = CourtStudy.row(n + 1, "Я работаю по $day.")
            val subject = if (i == 4) "Ты не работаешь" else "Я не работаю"
            val b = CourtStudy.row(n + 2, "$subject по $day.")
            val ticket = immediate { forge.submit(a, b, key, CourtStudy.may) }
            val first = checkNotNull(loop.watch(key, a.id, b.id, a.content, b.content, ticket))
            check(first.remaining == 5 && first.step == Step.WAIT)
            if (i == 0) {
                val clue = checkNotNull(loop.hear(3, key, null, "С ноября у меня пятидневка.", 3))
                check(clue.remaining == first.remaining && clue.next == Cause.PERIOD)
                appendLine("Пятидневка · стоит проверить время, версий по-прежнему ${clue.remaining}.")
            }
            val statement = when (i) {
                0 -> "До ноября я работал по субботам, а с ноября не работаю."
                4 -> "Это были разные люди."
                else -> "Это было в разное время."
            }
            val heard = loop.hear(n + 4, key, b.id.takeUnless { i == 0 }, statement, n + 4)
            check(heard?.step == Step.NEED_CONTROL && heard.cause == null)
            val x = Observation("автор", "октябрь", day, true)
            val y = if (i == 4) Observation("коллега", "октябрь", day, false)
                    else Observation("автор", "ноябрь", day, false)
            val result = checkNotNull(loop.verify(n + 5, key, b.id, n + 5, x, y))
            check(result.step == Step.VERIFIED && result.learned && result.finding == Finding.FALSE_ALARM)
            if (result.cause == first.first) hits++
            if (result.cause == Cause.PERSON) ordinary++
            appendLine("По $day · первым проверяли «${first.first.label}», подтверждено «${result.cause?.label}».")
        }
        check(forge.texts == 2 * days.size && hits == 1 && ordinary == 1)
        appendLine("Попаданий первым вопросом · с опытом $hits, без него $ordinary из ${days.size}.")
        appendLine("На уточнение и повторную проверку дополнительных вызовов модели нет.")
    }

    /** Причину знает только сценарий. Оценка вопроса происходит до
     * сообщения о причине. Отложенная сверка может прийти не по порядку. */
    fun cycles(): String = buildString {
        val key = StreamKey("автор", "диалог", "выбор вопроса")
        val alert = KnowledgeForge.Ticket(KnowledgeForge.Stage.READ, "учебная пара",
            judgement = MemoryJudge.Judgement('1', '1', MemoryJudge.Verdict.DISPUTE))
        val x = Observation("первый", "май", "документ", true)
        val y = x.copy(yes = false)
        val evidence = listOf(
            "Это были разные люди." to y.copy(actor = "второй"),
            "Это было в разное время." to y.copy(period = "июнь"),
            "Речь о разных документах." to y.copy(subject = "письмо"),
        )
        for (mode in listOf("сразу", "с пробелами и задержкой", "без сверки")) {
            var better = 0
            var worse = 0
            var hits = 0
            var ordinary = 0
            var learned = 0
            for (i in 0 until 729) {
                val loop = LateCourt()
                val sequence = i.toString(3).padStart(6, '0').repeat(4)
                var delta = 0
                var at = 0L
                val due = mutableMapOf<Int, Pair<Long, Observation>>()
                fun verify(pair: Long, row: Observation) {
                    at++
                    check(loop.verify(at, key, pair, at, x, row)?.learned == true)
                    learned++
                }
                for ((j, digit) in sequence.withIndex()) {
                    at += 2
                    val pair = at
                    val start = checkNotNull(loop.watch(key, at - 1, pair, "Утверждение $j", "Возражение $j", alert))
                    val (text, row) = evidence[digit.digitToInt()]
                    val cause = checkNotNull(x.compare(row))
                    if (start.first == cause) { hits++; delta++ }
                    if (cause == Cause.PERSON) { ordinary++; delta-- }
                    at++
                    check(loop.hear(at, key, pair, text, at)?.step == Step.NEED_CONTROL)
                    when {
                        mode == "сразу" -> verify(pair, row)
                        mode == "без сверки" || j % 4 == 3 -> Unit
                        j % 4 == 0 -> due[j + 2] = pair to row
                        else -> verify(pair, row)
                    }
                    due.remove(j)?.let { verify(it.first, it.second) }
                }
                check(due.isEmpty())
                if (delta > 0) better++
                if (delta < 0) worse++
            }
            appendLine("729 серий · $mode · подтверждено $learned из 17496, попаданий $hits при обычных $ordinary, лучше $better, хуже $worse.")
        }
    }
}
