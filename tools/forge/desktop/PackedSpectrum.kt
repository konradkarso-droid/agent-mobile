package com.uroboros.will.forge

import com.uroboros.util.LexemeSpectrum
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Настольная упаковка. В словаре только категории лексем, в переходах их номера.
 * Модель, переход к более короткому контексту и подсчёт ничьих общие с Kotlin.
 * Локальный файл собственной сборки. Совпадение частот не проверяет программу. */
internal object PackedSpectrum {
    private const val VERSION = "FORGE_PYTHON_1"
    private const val MAX_POINTS = 100_000

    fun pack(model: LexemeSpectrum, key: String, version: String = VERSION): ByteArray {
        val rows = model.contexts()
        val words = listOf("", LexemeSpectrum.START, LexemeSpectrum.END) + model.lexemes().map { it.token }
        require(words.size <= 255)
        val index = words.withIndex().associate { it.value to it.index }
        val bytes = ByteArrayOutputStream()
        DataOutputStream(GZIPOutputStream(bytes)).use { out ->
            out.writeUTF(version)
            out.writeUTF(key)
            out.writeByte(words.size)
            words.forEach(out::writeUTF)
            out.writeInt(rows.size)
            for ((context, candidates) in rows) {
                out.writeByte(index.getValue(context.previous2.orEmpty()))
                out.writeByte(index.getValue(context.previous))
                out.writeByte(candidates.size)
                for (candidate in candidates) {
                    out.writeByte(index.getValue(candidate.token))
                    out.writeInt(candidate.count.toInt())
                }
            }
        }
        return bytes.toByteArray()
    }

    fun unpack(bytes: ByteArray, key: String, version: String = VERSION, limit: Int = MAX_POINTS): LexemeSpectrum =
        DataInputStream(GZIPInputStream(ByteArrayInputStream(bytes))).use { input ->
            require(input.readUTF() == version && input.readUTF() == key) { "Другая библиотека или корпус" }
            val words = List(input.readUnsignedByte()) { input.readUTF().also { require(it.length <= 64) } }
            require(words.take(3) == listOf("", LexemeSpectrum.START, LexemeSpectrum.END))
            require(words.distinct().size == words.size)
            fun word() = words[input.readUnsignedByte()]
            var left = limit * 2
            val model = LexemeSpectrum.restore(buildMap {
                repeat(input.readInt().also { require(it in 1..left) }) {
                    val context = LexemeSpectrum.Context(word().ifEmpty { null }, word())
                    val counts = buildMap<String, Long> {
                        repeat(input.readUnsignedByte()) {
                            val token = word()
                            val n = input.readInt()
                            require(n in 1..left && put(token, n.toLong()) == null)
                            left -= n
                        }
                    }
                    require(put(context, counts) == null)
                }
            })
            require(input.read() == -1)
            model
        }

    fun run() {
        val input = System.`in`.bufferedReader(Charsets.US_ASCII)
        val key = input.readLine().also { require(it.matches(Regex("[a-f0-9]{64}"))) }
        val saved = input.readLine()
        var left = MAX_POINTS
        fun units(consume: (List<String>) -> Unit) {
            repeat(input.readLine().toInt().also { require(it in 1..MAX_POINTS) }) {
                val row = input.readLine().split(' ')
                left -= row.size + 1
                require(left >= 0)
                consume(row)
            }
        }
        val model = if (saved == "-") {
            val trainer = LexemeSpectrum.Trainer()
            units(trainer::accept)
            val built = trainer.snapshot()
            val bytes = pack(built, key)
            val restored = unpack(bytes, key)
            check(built.contexts() == restored.contexts())
            println(Base64.getEncoder().encodeToString(bytes))
            restored
        } else unpack(Base64.getDecoder().decode(saved), key)

        var score = LexemeSpectrum.Score()
        var hits = 0
        units { unit ->
            score += model.evaluate(unit) { point ->
                if (point.prediction.shortlist(3).any { it.token == point.actual }) hits++
            }
        }
        println(listOf(model.lexemes().size, model.contexts().size, score.matches, score.deviations,
            score.ties, score.unknown, hits).joinToString(" "))
        input.readLine()?.let { query ->
            val tokens = query.split(' ')
            require(tokens.size == 2)
            val prediction = model.predict(tokens[0], tokens[1])
            val top = prediction.shortlist(3).joinToString(" ") { it.token }
            println("${prediction.contextLength} ${prediction.expected ?: "-"} $top")
        }
        require(input.readLine() == null)
    }
}
