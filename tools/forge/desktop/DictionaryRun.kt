package com.uroboros.will.forge

import com.uroboros.util.LexemeSpectrum
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Локальный протокол. Язык, роль и отпечаток корпуса сверяются и при повторном чтении. */
internal object DictionaryRun {
    private const val LIMIT = 2_000_000

    private fun pack(mirror: SpectrumMirror, key: String): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(GZIPOutputStream(bytes)).use { out ->
            out.writeUTF(key)
            out.writeInt(mirror.history.size)
            for ((pair, votes) in mirror.history) {
                out.writeUTF(pair.previous2!!)
                out.writeUTF(pair.previous)
                out.writeInt(votes.local)
                out.writeInt(votes.other)
                out.writeInt(votes.neither)
            }
        }
        return bytes.toByteArray()
    }

    private fun unpack(bytes: ByteArray, key: String) =
        DataInputStream(GZIPInputStream(ByteArrayInputStream(bytes))).use { input ->
            require(input.readUTF() == key)
            val history = buildMap {
                repeat(input.readInt().also { require(it in 0..65536) }) {
                    val pair = LexemeSpectrum.Context(input.readUTF(), input.readUTF())
                    val vote = SpectrumMirror.Evidence(input.readInt(), input.readInt(), input.readInt())
                    require(listOf(vote.local, vote.other, vote.neither).all { it in 0..LIMIT })
                    require(put(pair, vote) == null)
                }
            }
            require(input.read() == -1)
            history
        }

    fun run() {
        val input = System.`in`.bufferedReader(Charsets.UTF_8)
        val mode = input.readLine()
        require(mode == "fit" || mode == "query")
        val key = input.readLine().also { require(it.matches(Regex("(kotlin|python)-[a-f0-9]{64}"))) }
        fun read() = Base64.getDecoder().decode(input.readLine())
        fun emit(bytes: ByteArray) = println(Base64.getEncoder().encodeToString(bytes))
        fun units() = sequence {
            var left = LIMIT
            repeat(input.readLine().toInt().also { require(it in 1..LIMIT) }) {
                val row = input.readLine().split(' ')
                left -= row.size + 1
                require(left >= 0)
                yield(row)
            }
        }
        fun decode(role: String, data: ByteArray) =
            PackedSpectrum.unpack(data, key, "FORGE_PAIR_1_$role", LIMIT)
        fun save(role: String, model: LexemeSpectrum): LexemeSpectrum {
            val packed = PackedSpectrum.pack(model, key, "FORGE_PAIR_1_$role")
            val restored = decode(role, packed)
            check(model.contexts() == restored.contexts())
            emit(packed)
            return restored
        }
        if (mode == "fit") {
            val local = LexemeSpectrum.Trainer()
            units().forEach(local::accept)
            val initial = local.snapshot()
            val general = LexemeSpectrum.Trainer()
            units().forEach(general::accept)
            val reference = general.snapshot()
            // Зеркало видит исходный словарь. Проверенную открытую форму учитываем в проекте
            // один раз. В контроль уходит уже полный проект с зафиксированной историей.
            val trained = SpectrumMirror(initial, reference).calibrate(units(), local::accept)
            val full = save("project", local.snapshot())
            val shared = save("reference", reference)
            val packed = pack(trained, key)
            val history = unpack(packed, key)
            check(history == trained.history)
            emit(packed)
            val mirror = SpectrumMirror(full, shared, history)
            println((listOf(history.size) + mirror.measure(units())).joinToString(" "))
        } else {
            val project = decode("project", read())
            val reference = decode("reference", read())
            val mirror = SpectrumMirror(project, reference, unpack(read(), key))
            val choice = mirror.predict(input.readLine(), input.readLine())
            val stats = choice.evidence
            println(listOf(choice.reason, stats.local, stats.other, stats.neither,
                choice.leader.orEmpty(), *choice.shortlist.toTypedArray()).joinToString("\t"))
        }
        require(input.readLine() == null)
    }
}
