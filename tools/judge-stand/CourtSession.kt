package com.uroboros.memory.judge.lab

import com.uroboros.llm.GenerationEnd
import com.uroboros.llm.LayerRead
import com.uroboros.memory.judge.MemoryJudge
import com.uroboros.memory.judge.SieveDecision
import com.uroboros.memory.judge.DirectJudge
import com.uroboros.memory.judge.JudgeRing
import com.uroboros.memory.nav.Meaning
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.time.YearMonth
import java.util.Base64
import kotlin.coroutines.*

/** Здесь источники синхронные. Сам суд остаётся suspend, как в приложении. */
internal fun <T> immediate(block: suspend () -> T): T {
    var result: Result<T>? = null
    block.startCoroutine(object : Continuation<T> {
        override val context = EmptyCoroutineContext
        override fun resumeWith(value: Result<T>) { result = value }
    })
    return checkNotNull(result).getOrThrow()
}

internal fun CourtComparison.Result.describe(): String = buildString {
    theme?.let {
        val lexical = when (it.ring) {
            JudgeRing.INNER -> "внутреннее кольцо"
            JudgeRing.OUTER -> "внешнее кольцо"
            null -> "нет общей основы"
        }
        val close = when {
            it.words == null -> "нет пары существительных"
            it.similarity!! < Meaning.NOUN_CLOSE -> "слабое сходство"
            else -> "${it.words}  ·  ${DirectJudge.share(it.similarity)}"
        }
        appendLine("Отбор    •    $lexical")
        appendLine("Спектрометр    •    $close" + if (it.extra) "    ·    дополнительная пара" else "")
    }
    if (fast != null || judgement != null) {
        val line = when (fast) {
            null -> "нет показаний слоя"
            is SieveDecision.Stop -> "остановлен"
            is SieveDecision.Off -> "выключен. ${fast.why}"
            else -> {
                val r = checkNotNull(row)
                val values = "${DirectJudge.share(r.pForward)} / ${DirectJudge.share(r.pBackward)}"
                val verdict = if (r.kept) "передал бы дальше" else "отсеял бы"
                "$values    ·    $verdict" + if (!trained) "    ·    другие веса, только опыт" else ""
            }
        }
        appendLine("Быстрый суд    •    $line")
    }
    judgement?.let {
        val verdict = when {
            it.verdict == MemoryJudge.Verdict.UNREADABLE -> "ответ не прочитан"
            it.verdict == MemoryJudge.Verdict.DISPUTE -> "спор"
            uncertain -> "нужны сведения, спор не подтверждён"
            else -> "спор не подтверждён"
        }
        appendLine("Обычный суд    •    ${it.forward ?: '—'} / ${it.backward ?: '—'}    ·    $verdict")
        if (it.forward != null && it.backward != null && it.forward != it.backward)
            appendLine("Перестановка записей изменила ответ.")
        if (missed) appendLine("Расхождение. Сито пропустило бы спор мимо судьи.")
        if (theme?.ring == null && it.verdict == MemoryJudge.Verdict.DISPUTE)
            appendLine("По словам спор не дошёл бы до суда.")
    }
    person?.let { appendLine("О ком речь    •    ${it.message}") }
    timeQuestion?.let { appendLine("Проверка времени    •    $it") }
    stop?.let { appendLine(it) }
}

/** Один запрос стенда или повтор его снимка. Номер и отпечаток связывают
 * показание с подачей, весами и порядком. Происхождение файла они не доказывают. */
internal class CourtSession private constructor(
    private val source: InputStream, private val channel: OutputStream?,
) : MemoryJudge.Llm {
    companion object {
        const val INVALID = "Не удалось прочитать снимок. Проверьте формат, порядок и полноту показаний."
        fun run(input: InputStream, court: CourtComparison, channel: OutputStream? = null): SessionResult {
            val session = CourtSession(input, channel)
            val result = try {
                immediate { court.compare(session.a, session.b, session.month, session.model, session,
                    if (session.layers) session::read else null) }
            } catch (_: Unavailable) {
                val base = immediate { court.compare(session.a, session.b, session.month, null, null) }
                base.copy(stop = "Сеанс прерван. Модель не завершила ответ. Повтора нет.")
            }
            if (channel == null) require(input.read() == -1)
            return SessionResult(session.a, session.b, session.month, session.model, result)
        }
    }

    private class Unavailable : Exception()
    private fun line(limit: Int): String {
        val buf = ByteArray(limit)
        var length = 0
        while (true) {
            val next = source.read()
            if (next == -1 && channel != null) throw Unavailable()
            require(next >= 0)
            if (next == 10) return buf.decodeToString(0, length, throwOnInvalidSequence = true)
            require(length < limit)
            buf[length++] = next.toByte()
        }
    }

    private val header = line(128)
    private val fields = header.split(' ').also {
        require(it.size == 4 && it[0] == "M04/1" && it[1].matches(Regex("[0-9a-f]{64}")) &&
            it[2] in listOf("text", "layer"))
    }
    private val model = fields[1]
    private val layers = fields[2] == "layer"
    private val month = YearMonth.parse(fields[3]).also { require(it.year in 1900..9998) }
    private val a = line(6000)
    private val b = line(6000)
    private var count = 0

    private fun exchange(kind: String, vararg args: String): String {
        check(++count <= 8)
        val message = kind + args.joinToString("", transform = { "\t" + Base64.getEncoder().encodeToString(it.toByteArray()) })
        val key = MessageDigest.getInstance("SHA-256").digest("$header\n$a\n$b\n$count\n$message".toByteArray())
        val id = Base64.getEncoder().encodeToString(key)
        channel?.run {
            write("$id\t$message\n".toByteArray())
            flush()
        }
        val answer = line(16500)
        require(answer.startsWith("$id\t"))
        return answer.substringAfter('\t')
    }

    override suspend fun answer(system: String, request: String): String {
        val value = exchange("text", system, request)
        if (value == "stop") throw Unavailable()
        require(value == "?" || (value.length == 1 && value[0] in '1'..'4'))
        return value
    }

    private suspend fun read(wall: String, head: String, tail: String, layer: Int): LayerRead {
        val raw = exchange("layer", wall, head, tail, layer.toString())
        if (raw == "stop") return LayerRead.Stopped(GenerationEnd.STOPPED_BY_CALLER)
        if (raw == "?") return LayerRead.Failed("слой недоступен")
        val bytes = ByteBuffer.wrap(Base64.getDecoder().decode(raw)).order(ByteOrder.LITTLE_ENDIAN)
        require(bytes.remaining() == 3072 * 4)
        return LayerRead.Read(FloatArray(3072) { bytes.float })
    }
}

internal class SessionResult(val a: String, val b: String, val month: YearMonth, val model: String,
                            val result: CourtComparison.Result)
