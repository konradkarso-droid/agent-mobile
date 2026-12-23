package com.uroboros.project

import com.uroboros.util.LexemeSpectrum
import com.uroboros.util.FragmentContracts

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Локальный ресурс своей сборки. Не импорт из переписки. Потеря конца,
 * повтор пути, другая версия формата и ошибка CRC — сбой, а не пустой граф. */
object GraphSnapshot {
    // При упаковке Android снимает суффикс .gz и распаковывает файл.
    // Сохраняем gzip внутри ресурса, чтобы читатель мог проверить и его CRC.
    const val GRAPH_ASSET = "project.graph.bin"
    const val TOKENS_ASSET = "project.tokens.bin"
    const val ROUTES_ASSET = "project.routes.bin"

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

    /** Подмножество паспортов готовится при сборке. На телефоне читается
     * только для поиска по типам, отдельно от всего графа. */
    fun writeRoutes(revision: String, rows: List<FragmentContracts.Contract>, output: OutputStream) {
        GZIPOutputStream(output.buffered()).bufferedWriter().use { writer ->
            fun row(value: String) { writer.write(value); writer.newLine() }
            row(FragmentContracts.header("fwcd-d6af96d@$revision"))
            rows.forEach { FragmentContracts.encode(it).forEach(::row) }
            row(FragmentContracts.footer(rows.size))
        }
    }

    fun readRoutes(input: InputStream): FragmentContracts.Index =
        GZIPInputStream(input.buffered()).bufferedReader().useLines {
            FragmentContracts.Index.read(it).also { index ->
                require(index.compiler.startsWith("fwcd-d6af96d@") && index.size > 0) { "Нет паспортов текущего формата" }
            }
        }

    private const val MAGIC = "KOTLIN_GRAPH_3"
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
                strings(f.references.toList())
                out.writeInt(f.functions.size)
                for (n in f.functions) {
                    out.writeUTF(n.owner); out.writeUTF(n.name); out.writeInt(n.line); out.writeInt(n.start)
                    strings(n.inputs); out.writeUTF(n.receiver.orEmpty()); out.writeUTF(n.output.orEmpty())
                    out.writeUTF(n.shape.orEmpty()); out.writeUTF(n.digest); out.writeBoolean(n.partial)
                    out.writeInt(n.calls.size)
                    n.calls.forEach { out.writeUTF(it.name); out.writeUTF(it.qualifier); out.writeInt(it.line); out.writeUTF(it.via.orEmpty()) }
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
            val path = stream.readUTF()
            val hash = stream.readUTF()
            val errors = List(count()) { stream.readInt() }
            val imports = strings()
            val references = strings().toSet()
            ProjectGraph.FileNode(path, hash, errors, imports, List(count()) {
                    ProjectGraph.Node(stream.readUTF(), stream.readUTF(), stream.readInt(), stream.readInt(),
                        strings(), opt(), opt(), opt(), stream.readUTF(), stream.readBoolean(),
                        List(count()) { ProjectGraph.Site(stream.readUTF(), stream.readUTF(), stream.readInt(), opt()) })
                }, references)
        }, buildMap {
            repeat(count()) { require(put(stream.readUTF(), strings()) == null) }
        })
        require(stream.readInt() == graph.count && stream.read() == -1)
        graph
    }
}
