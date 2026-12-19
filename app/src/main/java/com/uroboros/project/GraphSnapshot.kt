package com.uroboros.project

import com.uroboros.util.LexemeSpectrum

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Локальный ресурс своей сборки. Не импорт из переписки. Потеря конца,
 * повтор пути, другая версия формата и ошибка CRC — сбой, а не пустой граф. */
object GraphSnapshot {
    // Словарь читается отдельно, разбор присланной пары не требует всей карты.
    fun writeSpectrum(model: LexemeSpectrum, output: OutputStream) {
        DataOutputStream(GZIPOutputStream(output.buffered())).use { out ->
            out.writeUTF("FWCD_LEAVES_1")
            val contexts = model.contexts()
            out.writeInt(contexts.size)
            for ((key, rows) in contexts) {
                out.writeUTF(key.previous2.orEmpty())
                out.writeUTF(key.previous)
                out.writeInt(rows.size)
                for (row in rows) { out.writeUTF(row.token); out.writeLong(row.count) }
            }
        }
    }

    fun readSpectrum(input: InputStream): LexemeSpectrum =
        DataInputStream(GZIPInputStream(input.buffered())).use { stream ->
            require(stream.readUTF() == "FWCD_LEAVES_1")
            fun count() = stream.readInt().also { require(it in 1..300000) }
            val model = LexemeSpectrum.restore(buildMap {
                repeat(count()) {
                    val key = LexemeSpectrum.Context(stream.readUTF().ifEmpty { null },stream.readUTF())
                    val rows = buildMap<String,Long> {
                        repeat(count()) { require(put(stream.readUTF(), stream.readLong()) == null) }
                    }
                    require(put(key,rows) == null)
                }
            })
            require(stream.read() == -1)
            model
        }

    private const val MAGIC = "KOTLIN_GRAPH_1"
    fun write(graph: ProjectGraph, output: OutputStream) {
        DataOutputStream(GZIPOutputStream(output.buffered())).use { out ->
            fun strings(values: List<String>) { out.writeInt(values.size); values.forEach(out::writeUTF) }
            out.writeUTF(MAGIC)
            out.writeUTF(graph.project)
            out.writeUTF(graph.revision)
            out.writeInt(graph.files.size)
            for (f in graph.files) {
                out.writeUTF(f.path); out.writeUTF(f.hash)
                out.writeInt(f.errors.size); f.errors.forEach(out::writeInt)
                strings(f.imports)
                out.writeInt(f.functions.size)
                for (n in f.functions) {
                    out.writeUTF(n.owner); out.writeUTF(n.name); out.writeInt(n.line); out.writeInt(n.start)
                    strings(n.inputs); out.writeUTF(n.receiver.orEmpty()); out.writeUTF(n.output.orEmpty())
                    out.writeUTF(n.shape.orEmpty()); out.writeUTF(n.digest); out.writeBoolean(n.partial)
                    out.writeInt(n.calls.size)
                    n.calls.forEach { out.writeUTF(it.name); out.writeUTF(it.qualifier); out.writeInt(it.line) }
                }
            }
            out.writeInt(graph.mentions.size)
            graph.mentions.forEach { (symbol, rows) -> out.writeUTF(symbol); strings(rows) }
            out.writeInt(graph.count)
        }
    }
    fun read(input: InputStream): ProjectGraph = DataInputStream(GZIPInputStream(input.buffered())).use { stream ->
        fun count() = stream.readInt().also { require(it in 0..300000) }
        fun strings() = List(count()) { stream.readUTF() }
        fun opt() = stream.readUTF().ifEmpty { null }
        require(stream.readUTF() == MAGIC)
        val graph = ProjectGraph(stream.readUTF(), stream.readUTF(), List(count()) {
            ProjectGraph.FileNode(stream.readUTF(), stream.readUTF(), List(count()) { stream.readInt() },
                strings(), List(count()) {
                    ProjectGraph.Node(stream.readUTF(), stream.readUTF(), stream.readInt(), stream.readInt(),
                        strings(), opt(), opt(), opt(), stream.readUTF(), stream.readBoolean(),
                        List(count()) { ProjectGraph.Site(stream.readUTF(), stream.readUTF(), stream.readInt()) })
                })
        }, buildMap {
            repeat(count()) { require(put(stream.readUTF(), strings()) == null) }
        })
        require(stream.readInt() == graph.count && stream.read() == -1)
        graph
    }
}
