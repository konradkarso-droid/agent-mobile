package com.uroboros.project

import com.uroboros.memory.ProjectCheck
import com.uroboros.memory.ProjectForecast
import com.uroboros.memory.ProjectMemory
import com.uroboros.memory.SourceSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.InputStream

/** Чтение по вопросу владельца. Снимок загружается на время запроса,
 * без обхода GitHub и вызовов модели. История — отдельный канал от ленты. */
class ProjectReader(private val open: () -> InputStream, private val memory: ProjectMemory,
                    private val dictionary: (() -> InputStream)? = null,
                    private val routes: (() -> InputStream)? = null, private val allowed: () -> Boolean) {
    private val lock = Mutex()
    private fun guard() = check(allowed()) { "нет допуска устройства или включён стоп" }
    private fun paths(raw: String) = if (raw.isEmpty()) emptySet() else raw.lines().toSet()
    private fun pack(set: Set<String>) = set.joinToString("\n")

    // Встроенный снимок неизменен до перезапуска приложения. Оставляем
    // только краткое свидетельство, сам граф после чтения освобождаем.
    private val proposals = mutableMapOf<Pair<String, String>, ProjectStudy.TestChange?>()

    /** Только встроенный снимок. В модель и память прогнозов предложение не попадает. */
    internal suspend fun testChange(owner: String, helper: String): ProjectStudy.TestChange? = withContext(Dispatchers.IO) {
        lock.withLock {
            guard()
            val key = owner to helper
            if (key in proposals) return@withLock proposals[key]
            val graph = open().use(GraphSnapshot::read)
            guard()
            ProjectStudy.testChange(graph, owner, helper).also {
                guard()
                proposals[key] = it
            }
        }
    }

    /** Самостоятельная проверка не закрывает и не записывает прогноз.
     * Положительный результат означает лишь однозначный узел в этом снимке. */
    internal suspend fun inspect(symbol: String?): String? = withContext(Dispatchers.IO) {
        lock.withLock {
            guard()
            val graph = open().use(GraphSnapshot::read)
            guard()
            val text = if (symbol == null) ProjectStudy.answer(graph, "Исследуй себя").text else {
                val root = graph.find(symbol).singleOrNull() ?: return@withLock null
                if (root.file.test || root.node.partial || root.file.errors.isNotEmpty()) return@withLock null
                graph.describe(root, graph.impact(root)).trim()
            }
            guard()
            text
        }
    }

    suspend fun answer(text: String): String = withContext(Dispatchers.IO) {
        try {
            lock.withLock {
                guard()
                ProjectGraph.route(text)?.let { query ->
                    val index = checkNotNull(routes) { "Паспорта недоступны" }.invoke().use(GraphSnapshot::readRoutes)
                    guard()
                    return@withLock ProjectStudy.route(index,query).also { guard() }
                }
                ProjectGraph.snippet(text)?.let { code ->
                    val spectrum = dictionary?.invoke()?.use(GraphSnapshot::readSpectrum)
                    guard()
                    return@withLock KotlinTree.inspect(code,spectrum).also { guard() }
                }
                val graph = open().use(GraphSnapshot::read)
                guard()
                val symbol = ProjectGraph.question(text)?.singleOrNull()
                val pending = symbol?.let { memory.pending(graph.project, it) }.orEmpty()
                check(pending.size <= 1) { "Несколько открытых прогнозов" }
                val old = pending.singleOrNull()?.let { p ->
                    val raw = checkNotNull(memory.hashes(p.project, p.revision)) { "Потерян исходный снимок" }
                    val baseline = raw.lines().associate { it.substringAfter('\t') to it.substringBefore('\t') }
                    ProjectStudy.Forecast(p.project, p.revision, p.symbol, p.path, p.digest,
                        paths(p.expected), baseline, p.limited)
                }
                val history = symbol?.let { memory.recent(graph.project, it).map(::paths) }.orEmpty()
                val result = ProjectStudy.answer(graph, text, old, history)
                val p = result.forecast
                val checkRow = result.review?.let {
                    ProjectCheck(graph.project, it.from, requireNotNull(symbol), it.to,
                        pack(it.hit), pack(it.unchanged), pack(it.outside))
                }
                guard()
                if (checkRow != null || p != null) memory.record(checkRow,
                    p?.let { ProjectForecast(it.project, it.revision, it.symbol, it.path, it.digest, pack(it.expected), it.limited) },
                    p?.let { SourceSnapshot(it.project, it.revision, it.baseline.entries.joinToString("\n") { e -> e.value+"\t"+e.key }) })
                result.text + if (p != null) "\nПрогноз записан до изменения." else ""
            }
        } catch (e: CancellationException) { throw e }
        catch (e: LinkageError) { "Локальный разбор Kotlin недоступен: библиотека не загружена" }
        catch (e: Exception) { "Граф проекта недоступен: ${e.javaClass.simpleName} ${e.message.orEmpty().take(120)}" }
    }
}
