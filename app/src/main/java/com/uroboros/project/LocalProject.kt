package com.uroboros.project

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Один выбранный каталог и один неизменяемый снимок в памяти. Разрешение
 * проверяется до обхода, до открытия каждого файла и перед выдачей.
 * Здесь нет доступа к графу, прогнозам, маршрутам и словарю основного проекта.
 */
internal class LocalProject(private val root: String, private val allowed: () -> Boolean) {
    data class Source(val path: String, val open: () -> InputStream)
    data class Address(val project: String, val revision: String, val path: String,
                       val symbol: String, val signature: String, val start: Int)
    private val revoked = AtomicBoolean(false)
    private val started = AtomicBoolean(false)
    @Volatile private var snapshot: ProjectGraph? = null

    fun revoke() {
        revoked.set(true)
        snapshot = null
    }

    private fun guard() = check(!revoked.get() && allowed()) { "Нет доступа к проекту или устройство занято" }

    fun index(list: (check: () -> Unit) -> List<Source>): String {
        guard()
        require(root.isNotBlank())
        check(started.compareAndSet(false, true)) { "Для нового снимка выберите папку заново" }
        val sources = list(::guard).sortedBy { it.path }
        guard()
        require(sources.size in 1..FILES) { "Выберите папку с 1–$FILES файлами Kotlin" }
        require(sources.map { it.path }.distinct().size == sources.size)
        val fields = mutableListOf<KotlinTree.Field>()
        var total = 0
        val files = sources.map { file ->
            val path = file.path
            require(path.endsWith(".kt") && path.split('/').all(::validPart)) { "Некорректный путь Kotlin" }
            guard()
            val out = ByteArrayOutputStream()
            file.open().use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    guard()
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                    require(n > 0 && out.size() + n <= FILE_BYTES && total <= TOTAL_BYTES) {
                        "Предел снимка 2 МиБ, один файл до 256 КиБ"
                    }
                    out.write(buffer, 0, n)
                }
            }
            guard()
            val parsed = KotlinTree.read(path, out.toByteArray().decodeToString(throwOnInvalidSequence = true))
            guard()
            val node = with(KotlinTree) { parsed.fileNode() }
            if (!node.test) fields.addAll(parsed.fields)
            node
        }
        guard()
        val revision = hash(files.joinToString("\n") { "${it.path}\t${it.hash}" })
        require(files.any { !it.test && it.functions.isNotEmpty() }) { "Нужны исходники Kotlin с функциями" }
        val graph = ProjectGraph("local-" + hash(root), revision, KotlinTree.bind(files, fields))
        guard()
        snapshot = graph
        if (revoked.get()) snapshot = null
        val examples = graph.files.asSequence().filterNot { it.test }.flatMap { it.functions.asSequence() }
            .map { it.symbol }.filter { it.length in 1..80 }.distinct().take(4).toList()
        return (summary() + "\nДля поиска · " + examples.joinToString()).also { guard() }
    }

    private fun graph(): ProjectGraph {
        guard()
        return checkNotNull(snapshot) { "Снимок недоступен" }
    }

    fun summary(): String {
        val graph = graph()
        return graph.summary().replaceFirst(graph.project, graph.project.take(18)).also { guard() }
    }

    fun find(symbol: String): List<Address> {
        val graph = graph()
        require(symbol.length in 1..256)
        return graph.find(symbol).map {
            Address(graph.project, graph.revision, it.file.path, it.node.symbol, it.node.signature, it.node.start)
        }.also { guard() }
    }

    fun describe(target: Address): String {
        val graph = graph()
        require(target.project == graph.project && target.revision == graph.revision) { "Другой проект или редакция" }
        val node = graph.find(target.symbol).single {
            it.file.path == target.path && it.node.start == target.start && it.node.symbol == target.symbol &&
                it.node.signature == target.signature
        }
        return (summary() + "\n" + target.path + "\n" + graph.describe(node, graph.impact(node))).also { guard() }
    }

    companion object {
        // Объявленные ограничения мобильного снимка.
        const val FILES = 128
        const val FILE_BYTES = 256 * 1024
        const val TOTAL_BYTES = 2 * 1024 * 1024
        fun validPart(name: String) = name.isNotEmpty() && name != "." && name != ".." &&
            name.none { it.isISOControl() || it == '/' || it == '\\' }
        private fun hash(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}
