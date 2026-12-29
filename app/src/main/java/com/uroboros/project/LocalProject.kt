package com.uroboros.project

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Один выбранный каталог и один неизменяемый снимок в памяти. Разрешение
 * проверяется до обхода, до открытия каждого файла и перед выдачей.
 * Только явный запрос аналога открывает граф из APK. Словарь, история
 * прогнозов и маршруты остаются за пределами сеанса.
 */
internal class LocalProject(private val root: String, private val allowed: () -> Boolean) {
    data class Source(val path: String, val open: () -> InputStream)
    data class Address(val project: String, val revision: String, val path: String,
                       val symbol: String, val signature: String, val start: Int)
    private val revoked = AtomicBoolean(false)
    private val started = AtomicBoolean(false)
    @Volatile private var snapshot: ProjectGraph? = null

    // Один контрпример только в этом окне, без накопления голосов.
    @Volatile private var alternative: TestAnalogy.Alternative? = null
    @Volatile private var lastComparison: Pair<Address, String>? = null

    fun revoke() {
        revoked.set(true)
        lastComparison = null
        alternative = null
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

    internal fun report(question: ProjectInquiry): String = question.render(graph()).also { guard() }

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

    private fun resolve(graph: ProjectGraph, target: Address): ProjectGraph.Address {
        require(target.project == graph.project && target.revision == graph.revision) { "Другой проект или редакция" }
        return graph.find(target.symbol).single {
            it.file.path == target.path && it.node.start == target.start && it.node.symbol == target.symbol &&
                it.node.signature == target.signature
        }
    }

    /** Переспрос в том же снимке не создаёт второго наблюдения. При отзыве
     * теряем и сравнение. Отказ чтения не мешает просматривать сам проект. */
    fun compareTest(target: Address, open: () -> InputStream): String {
        val local = graph()
        val node = resolve(local, target)
        lastComparison?.takeIf { it.first == target }?.let { guard(); return it.second }
        if (!TestAnalogy.eligible(node)) return "Нужна функция с явными типами, вызовами и полным разбором."
        guard()
        val source = open().use { guard(); GraphSnapshot.read(it) }
        guard()
        require(source.project != local.project) { "Нужен другой проект" }
        val guess = TestAnalogy.forecast(source, node, ::guard)
        guard()
        val verdict = guess?.let { TestAnalogy.verify(it, local, node, alternative) }
        val answer = verdict?.report() ?: "В графе агента нет однозначного аналога с отдельной проверкой."
        guard()
        if (verdict?.outcome == TestAnalogy.Outcome.OTHER && verdict.prior == null) {
            alternative = TestAnalogy.Alternative(verdict.guess, node.id, node.node.symbol, requireNotNull(verdict.actual))
        }
        val report = "${target.path} · ${target.symbol} · ${target.revision.take(12)}\n$answer"
        lastComparison = target to report
        if (revoked.get()) revoke()
        guard()
        return report
    }

    /** Обзор остаётся доступен, если не читается необязательный граф APK.
     * Отзыв доступа и смена редакции останавливают выдачу целиком. */
    fun inspectFunction(target: Address, open: () -> InputStream): String {
        val summary = describe(target)
        val local = graph()
        if (!TestAnalogy.eligible(resolve(local, target))) return summary.also { guard() }
        val test = try {
            compareTest(target, open)
        } catch (_: java.io.IOException) {
            "Не удалось прочитать граф агента для сравнения тестов."
        }
        guard()
        return "$summary\n\n$test"
    }

    fun describe(target: Address): String {
        val graph = graph()
        val node = resolve(graph, target)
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
