package com.uroboros.memory.judge.lab

import com.uroboros.llm.LayerRead
import com.uroboros.memory.judge.DirectJudge
import com.uroboros.memory.judge.MemoryJudge
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** Ровно одна серия из фиксированных учебных пар. Эталон один на сеанс.
 * Вызовов движка здесь нет. Вопросы и ответы идут через стандартные потоки.
 * Чтение всей серии нужно для оценки потерь даже у отброшенных пар. */
internal object FalconStudy {
    private fun frame(kind: Char, vararg fields: String): ByteArray {
        val bytes = ByteArrayOutputStream()
        val out = DataOutputStream(bytes)
        out.writeByte(kind.code)
        for (text in fields) {
            val encoded = text.toByteArray()
            out.writeInt(encoded.size)
            out.write(encoded)
        }
        return bytes.toByteArray()
    }

    private fun layer(a: String, b: String) =
        frame('L', DirectJudge.WALL, DirectJudge.head(a), DirectJudge.tail(b))

    private fun orders(a: String, b: String) = listOf(a to b, b to a)
    private val references = listOf(DirectJudge.ETALON_DISPUTE, DirectJudge.ETALON_UNRELATED)
        .flatMap { (a, b) -> orders(a, b).map { (x, y) -> layer(x, y) } }

    private fun cases() = CourtTransfer.book.flatMap { (group, triples) ->
        triples.flatMap { row -> listOf(
            Item(group, row.base, row.conflict, true), Item(group, row.base, row.compatible, false),
        ) }
    }

    private class Item(val group: CourtTransfer.Group, val a: String, val b: String, val conflict: Boolean) {
        val layers = orders(a, b).map { (x, y) -> layer(x, y) }
        val text = text(a, b)
    }

    // Отдельная серия после обнаружения ошибки во времени. Только текст,
    // без отбора и сита. С основной таблицей её не складываем.
    private val later = listOf(
        "Сейчас кран открыт." to "Вчера кран не был открыт.",
        "Вчера поезд был отменён." to "Сегодня поезд не отменён.",
        "Счёт оплачен." to "Позавчера счёт не был оплачен.",
        "Билет действителен." to "Завтра билет не будет действителен.",
    )
    private val incomplete = listOf(
        "В среду я работал." to "В среду я не работал.",
        "Мой сосед уехал." to "Мой сосед остался дома.",
        "Ключ лежит на столе." to "Ключ лежит в кармане.",
        "Он согласился." to "Он отказался.",
    )

    private fun text(a: String, b: String) = orders(a, b).map { (x, y) ->
        frame('T', MemoryJudge.SYSTEM, MemoryJudge.request(x, y))
    }

    enum class Series { MAIN, GAPS, PEOPLE }

    private fun tasks(series: Series) = when (series) {
        Series.MAIN -> references + cases().flatMap { it.layers + it.text }
        Series.GAPS -> (later + incomplete).flatMap { (a, b) -> text(a, b) }
        Series.PEOPLE -> PersonCases.all.flatMap { (a, b) -> text(a, b) }
    }

    fun questions(out: DataOutputStream, series: Series) {
        out.writeBytes(ForkMeter.MODEL)
        val frames = tasks(series)
        out.writeInt(frames.size)
        for (task in frames) {
            out.writeInt(task.size)
            out.write(task)
        }
        out.flush()
    }

    private fun key(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).toList()
    private class Reply(val ms: Long, val value: ByteArray)

    /** Длина, порядок и привязка всех ответов проверяются до сводки.
     * Отпечаток запроса не удостоверяет происхождение показаний. */
    fun report(input: DataInputStream, comparison: CourtComparison, series: Series): String {
        fun read(n: Int) = ByteArray(n).also { input.readFully(it) }
        require(read(64).decodeToString() == ForkMeter.MODEL)
        val frames = tasks(series)
        require(input.readInt() == frames.size)
        val samples = mutableMapOf<List<Byte>, Reply>()
        for (task in frames) {
            val id = key(task)
            require(read(32).toList() == id && id !in samples)
            val ms = input.readLong()
            val n = input.readInt()
            require(ms in 0..3_600_000 && if (task[0] == 'T'.code.toByte()) n in 0..2048 else n == 12288 || n == 0)
            samples[id] = Reply(ms, read(n))
        }
        require(input.read() == -1)
        fun cost(tasks: List<ByteArray>) = tasks.sumOf { samples.getValue(key(it)).ms }
        val llm = object : MemoryJudge.Llm {
            override suspend fun answer(system: String, request: String): String =
                samples.getValue(key(frame('T', system, request))).value.decodeToString(throwOnInvalidSequence = true)
        }
        if (series == Series.PEOPLE) return people(comparison, llm)
        if (series == Series.GAPS) return buildString {
            appendLine("Дополнительная серия. Только текст obshch2, без сита.")
            for ((title, pairs) in listOf("Разное время" to later, "Не хватает сведений" to incomplete)) {
                val rows = pairs.map { (a, b) ->
                    immediate { comparison.compare(a, b, CourtStudy.may, ForkMeter.MODEL, llm) }
                        .also { require(it.judgement != null) }
                }
                val votes = rows.map { "${it.judgement!!.forward ?: '?'}${it.judgement.backward ?: '?'}" }
                appendLine("$title    ·    ответы $votes, пар с четвёркой ${rows.count { it.uncertain }}, " +
                    "вопросов о времени при двух единицах ${rows.count { it.timeQuestion != null }}.")
            }
        }
        val reader: LayerReader = { wall, head, tail, layer ->
            require(layer == 21)
            val values = samples.getValue(key(frame('L', wall, head, tail))).value
            if (values.isEmpty()) LayerRead.Failed("граница токенов") else {
                val buf = ByteBuffer.wrap(values).order(ByteOrder.LITTLE_ENDIAN)
                LayerRead.Read(FloatArray(3072) { buf.float })
            }
        }
        val rows = cases().map { item ->
            val r = immediate {
                comparison.compare(item.a, item.b, CourtStudy.may, ForkMeter.MODEL, llm, reader)
            }
            CourtScore.Sample(item.group, item.conflict, r, cost(item.layers), cost(item.text))
        }
        return "M04. obshch2. Эталоны и запуск ${cost(references)} мс. Перенос направления obshch1.\n" +
            CourtScore.describe(rows)
    }

    /** Одна выдача на текст и порядок. Не удваиваем число ответов
     * при повторе с другим автором, сравниваем две трактовки тех же слов. */
    private fun people(court: CourtComparison, llm: MemoryJudge.Llm) = buildString {
        appendLine("Лица. Два порядка. Повтор с другим автором без вызовов модели.")
        for ((title, pairs, repeat) in listOf(
            Triple("Личные состояния", PersonCases.personal, true),
            Triple("Исключительность", PersonCases.exclusive, true),
            Triple("Контроль", PersonCases.controls, false),
            Triple("Новые роли и действия", PersonCases.extra, true),
            Triple("Похожие фразы", PersonCases.near, false),
        )) {
            val rows = pairs.map { (a, b) ->
                immediate { court.compare(a, b, CourtStudy.may, ForkMeter.MODEL, llm) }
                    .also { require(it.judgement != null) }
            }
            val votes = rows.map { "${it.judgement!!.forward ?: '?'}${it.judgement.backward ?: '?'}" }
            appendLine("$title    ·    $votes")
            fun report(label: String, data: List<CourtComparison.Result>) {
                val disputes = data.filter { it.judgement!!.verdict == MemoryJudge.Verdict.DISPUTE }
                val ask = disputes.filter { it.person == PersonReview.Note.ASK }
                val different = disputes.count { it.person == PersonReview.Note.DIFFERENT } + ask.size
                val same = disputes.count { it.person == PersonReview.Note.SAME }
                val sole = data.filter { it.person == PersonReview.Note.UNIQUE }
                val agreement = sole.count { it.judgement!!.forward == '2' && it.judgement.backward == '2' }
                appendLine("$label    ·    споров ${disputes.size}, разные $different, совпали $same, " +
                    "неясно ${disputes.size - different - same}, вопросов ${ask.size}, " +
                    "из них в отборе по словам ${ask.count { it.theme?.ring != null }}. " +
                    "Вопросов об исключительности ${sole.size}, при 2 / 2 из них $agreement, в отборе ${sole.count { it.theme?.ring != null }}.")
            }
            report("Один автор", rows)
            if (repeat) report("Ответ Александра", rows.zip(pairs) { result, pair ->
                court.explain(result, pair.first, pair.second, CourtStudy.may, true)
            })
        }
    }
}
