package com.uroboros.project

/**
 * Граф одной редакции. Связь с местом вызова — синтаксическая гипотеза.
 * Разрешения перегрузок, псевдонимов, DI, callback, ссылок :: и reflection нет.
 * Состав тестов и ссылок из заказов — навигация, успешный запуск из них не следует.
 * Бюджет обхода объявлен для телефона. Выход за него виден в прогнозе.
 */
class ProjectGraph(val project: String, val revision: String, val files: List<FileNode>,
                   val mentions: Map<String,List<String>> = emptyMap()) {
    data class Site(val name: String, val qualifier: String, val line: Int, val via: String? = null)
    data class FileNode(val path: String, val hash: String, val errors: List<Int>,
                        val imports: List<String>, val functions: List<Node>,
                        val references: Set<String> = emptySet()) {
        // Второй проект может быть открыт от корня репозитория или модуля.
        val test = "/$path".let { "/src/test/" in it || "/src/androidTest/" in it }
    }
    data class Node(
        val owner: String, val name: String, val line: Int, val start: Int,
        val inputs: List<String>, val receiver: String?, val output: String?,
        val shape: String?, val digest: String, val partial: Boolean, val calls: List<Site>,
    ) {
        val symbol get() = if (owner.isBlank()) name else "$owner.$name"
        val signature get() = (receiver?.let { "$it." } ?: "") + inputs.joinToString(", ", "(", ")") +
            " → " + (output ?: "?")
        val key get() = symbol + signature
    }
    data class Address(val file: FileNode, val node: Node) {
        val id get() = file.path + "#" + node.start
        val title get() = node.symbol + " (" + file.path.substringAfterLast('/') + ":" + node.line + ")"
    }
    data class Link(val origin: Address, val site: Site, val candidate: Address)
    data class Impact(val target: Address, val steps: List<Link>, val uncertain: Int, val limited: Boolean)
    data class Similarity(val sameShape: Boolean?, val sameContract: Boolean?,
                          val sharedCalls: Set<String>, val sharedConsumers: Set<String>)
    private val byName = files.flatMap { f -> f.functions.map { Address(f, it) } }.groupBy { it.node.name }
    private val sites by lazy {
        buildMap<String, MutableList<Pair<Address, Site>>> {
            for (bucket in byName.values) for (a in bucket) for (site in a.node.calls)
                getOrPut(site.name) { mutableListOf() }.add(a to site)
        }
    }
    val count = byName.values.sumOf { it.size }
    val damaged = files.filter { it.errors.isNotEmpty() }
    val production = files.count { !it.test }
    init {
        require(project.isNotBlank() && revision.isNotBlank() && production > 0 && count > 0)
        require(files.distinctBy { it.path }.size == files.size)
        require(files.all { f -> f.functions.distinctBy { it.start }.size == f.functions.size })
    }
    fun find(symbol: String): List<Address> = byName[symbol.substringAfterLast('.')].orEmpty()
        .filter { it.node.symbol == symbol || it.node.symbol.endsWith(".$symbol") }

    // Не размножаем рёбра одноимённых методов. Если квалификатор не помогает,
    // свидетельство остаётся в счётчике нерешённых мест.
    private fun candidates(from: Address, site: Site): List<Address> {
        val pool = byName[site.name].orEmpty().filter { from.file.test || !it.file.test }
        if (site.qualifier.isEmpty()) {
            val local = pool.filter { it.file === from.file && it.node.owner == from.node.owner }
            return local.ifEmpty { pool }
        }
        if (site.qualifier == "?") return emptyList()
        if (site.via != null) return pool.filter { it.node.owner == site.qualifier }
        // Kotlin допускает вызов A.f() для A.Companion.f(). Совпадение
        // обоих вариантов остаётся неоднозначным, как и перегрузки.
        val direct = pool.filter {
            it.node.owner.substringAfterLast('.') == site.qualifier ||
                it.node.owner.removeSuffix(".Companion").substringAfterLast('.') == site.qualifier
        }
        if (direct.isNotEmpty()) return direct
        return pool.filter { it.node.owner.substringAfterLast('.').equals(site.qualifier, true) }
    }
    fun impact(root: Address, depth: Int = 2, limit: Int = 48): Impact {
        require(depth in 1..8 && limit in 1..512)
        val seen = mutableSetOf(root.id)
        val queue = ArrayDeque<Pair<Address, Int>>()
        queue.add(root to 0)
        val links = mutableListOf<Link>()
        var uncertain = 0
        var limited = false
        while (queue.isNotEmpty()) {
            val (target, level) = queue.removeFirst()
            if (level >= depth || target.file.test) continue
            // Как в DolmenCircle, каждому непустому окну оставляем место.
            // Здесь окна — код приложения и проверки, данные персон сюда не попадают.
            val app = mutableListOf<Link>()
            val tests = mutableListOf<Link>()
            val room = limit - links.size
            for ((from, site) in sites[target.node.name].orEmpty()) {
                val choices = candidates(from, site)
                if (choices.isEmpty() || choices.size > 1) { uncertain++; continue }
                if (choices.single().id != target.id || from.id == target.id) continue
                val window = if (from.file.test) tests else app
                if (window.size < room) window += Link(from,site,target) else limited = true
            }
            if (app.size + tests.size > room) limited = true
            val reserve = if (room >= 2 && tests.isNotEmpty()) 1 else 0
            val picked = app.take(room-reserve)
            for (link in picked + tests.take(room-picked.size)) {
                links += link
                if (seen.add(link.origin.id)) queue.add(link.origin to level + 1)
            }
            if (limited) break
        }
        return Impact(root, links, uncertain, limited)
    }

    /** Совпадение формы и запись типов различаются. Контекст роли — наблюдаемые
     * употребления, без коэффициента «понимания» и автоматической подстановки. */
    fun compare(left: Address, right: Address): Similarity {
        val a = left.node
        val b = right.node
        fun consumers(x: Address) = impact(x, 1).steps.filterNot { it.origin.file.test }
            .map { it.origin.file.path }.toSet()
        return Similarity(
            if (a.shape == null || b.shape == null || a.partial || b.partial) null else a.shape == b.shape,
            if (a.output == null || b.output == null || "?" in a.inputs || "?" in b.inputs ||
                a.partial || b.partial) null else a.inputs == b.inputs && a.receiver == b.receiver && a.output == b.output,
            a.calls.map { it.name }.intersect(b.calls.map { it.name }.toSet()),
            consumers(left).intersect(consumers(right)))
    }

    /** Короткая проверка собственного снимка. Считаем только прямые места
     * вызова из тестов. Обработчики Android и ссылки на функции могут быть
     * невидимы, поэтому без вызывающего кода предлагаем проверить связь. */
    internal data class Review(val checked: Int, val skipped: Int, val referenced: Int, val pending: List<Link>)

    internal fun reviewConnections(): Review {
        var checked = 0
        var skipped = 0
        var referenced = 0
        val names = files.asSequence().filterNot { it.test }.flatMap { it.references }.toHashSet()
        val pending = mutableListOf<Link>()
        for ((name, callers) in sites) {
            val declarations = byName[name] ?: continue
            if (declarations.none { !it.file.test } || callers.none { it.first.file.test }) continue
            val target = declarations.singleOrNull()
            // По каждому имени ровно один короткий обход. Не выбираем
            // перегрузку и не выдаём обрезанный список за полный.
            if (target == null || target.node.partial || target.file.errors.isNotEmpty() || callers.size > 48) {
                skipped++
                continue
            }
            val links = impact(target, depth = 1)
            if (links.limited || links.uncertain != 0 || links.steps.any {
                    it.origin.node.partial || it.origin.file.errors.isNotEmpty() }) {
                skipped++
                continue
            }
            val test = links.steps.firstOrNull { it.origin.file.test } ?: continue
            checked++
            if (links.steps.none { !it.origin.file.test }) {
                if (name in names) referenced++ else pending += test
            }
        }
        return Review(checked, skipped, referenced, pending.sortedBy { it.candidate.id })
    }

    fun summary() = "$project · ${revision.take(12)} · файлов приложения $production, тестовых ${files.size-production}, функций и инициализаторов $count" +
        "\nФайлов с ошибками разбора: ${damaged.size}" + damaged.take(3).joinToString("") {
            " · ${it.path.substringAfterLast('/')}:${it.errors.first()}"
        }

    fun describe(a: Address, impact: Impact): String = buildString {
        val n = a.node
        appendLine("${a.title} ${n.signature}")
        if (n.partial || a.file.errors.isNotEmpty()) appendLine("Разбор файла частичный.")
        val callers = impact.steps.filter { it.candidate.id == a.id }
        val app = callers.filterNot { it.origin.file.test }
        val tests = callers.filter { it.origin.file.test }
        fun show(items: List<Link>) = items.distinctBy { it.origin.id }.take(4).joinToString {
            it.origin.node.symbol + " (" + it.origin.file.path.substringAfterLast('/') + ":" + it.site.line + ")" +
                it.site.via?.let { trace -> " по полям $trace" }.orEmpty()
        }.ifEmpty { "не найдены" }
        appendLine("Возможные вызовы из приложения: " + show(app))
        appendLine("Из тестов: " + show(tests))
        if (app.isEmpty()) appendLine("Достижимость не установлена. Это не доказательство мёртвого кода.")
        val outgoing = n.calls.map { if (it.qualifier.isEmpty() || it.qualifier == "?") it.name else it.qualifier+"."+it.name }.distinct()
        appendLine("Внутри: " + outgoing.take(8).joinToString().ifEmpty { "вызовов не видно" } +
            if (outgoing.size > 8) " и ещё ${outgoing.size - 8}" else "")
        val refs = mentions[n.symbol].orEmpty()
        if (refs.isNotEmpty()) appendLine("Упоминания в docs/orders (по имени): " + refs.take(4).joinToString())
        if (!n.partial && n.output != null && n.output !in setOf("Unit", "Nothing")) {
            val possible = files.asSequence().filterNot { it.test }.flatMap { f ->
                f.functions.asSequence().filter { !it.partial && n.output in it.inputs }
                    .map { Address(f,it) }
            }.filterNot { it.id == a.id }.take(4).toList()
            if (possible.size in 1..3) appendLine("Принимают такой тип по записи (передача данных не доказана): " +
                possible.joinToString { it.title })
        }
        val adjacent = impact.steps.map { it.origin.file.path }.distinct().filter { it != a.file.path }
        appendLine("При правке проверить: " + ProjectContext.names(ProjectContext(listOf(impact)).select(adjacent, 6))
            .ifEmpty { "соседи не установлены" })
        append("Неоднозначных или неразрешённых мест на обходе: ${impact.uncertain}.")
        if (impact.limited) append(" Достигнут предел обхода.")
    }

    data class Route(val from: String, val to: String)

    companion object {
        // Для распознавания вопроса нужны и предмет, и намерение. Текст правки
        // или ссылка остаются у обычного обработчика поручений и поиска.
        private val symbol = Regex("""(?<![\p{L}\d_.])[A-Za-z_]\w*(?:\.[A-Za-z_]\w*)+(?![\p{L}\d_])""")
        private val ask = Regex("""(?i)кто|где|зачем|что|как|сравн|отлич|покаж|завис|связан|вызыва|исследу|затрон|влия|использ""")
        private val self = Regex("""(?i)граф\p{L}* (?:твоего |своего |собственного )?(?:код|проект)|устройств\p{L}* твоего кода""")
        // Объект исследования и действие нужны вместе. Цитата, запрет,
        // просьба о правке или о другом человеке остаются обычным сообщением.
        private val studySelf = Regex(
            """(?:(?:александр|пожалуйста|давай)[ ,]+){0,2}(?:исследуй|изучи|проанализируй|проверь|разбери)""" +
            """\s+(?:пожалуйста[, ]+)?(?:себя(?:\s+по\s+коду)?|(?:свой|собственный)\s+(?:код|проект))""" +
            """(?:[, ]+пожалуйста)?[.!?]*""")
        internal fun selfRequest(text: String) = text.length <= 160 && '\n' !in text && '\r' !in text &&
            studySelf.matches(text.trim().lowercase())
        private val analyze = Regex("""(?:разбер[иём]|проанализир|исследу|сравн|покажи структуру)""")
        private val subject = Regex("""kotlin|котлин|функци|фрагмент""")
        private val change = Regex("""(?<!\p{L})(?:исправь|переделай|реализуй|добавь|перепиши|удали|создай|поменяй|измени)(?!\p{L})""")

        private val pair = Regex("""(?:^|\s)(?:из\s+)?([A-Z]\w*(?:<[A-Z]\w*\??>)?\??)\s*(?:→|->|\sв\s+)\s*([A-Z]\w*(?:<[A-Z]\w*\??>)?\??)(?=$|\s|[.!])""")
        private val lookup = Regex("""подбер|найд|покаж|каки|кака|как |ищу|есть ли|помог""")
        fun route(text: String): Route? {
            if (text.length > 256 || '\n' in text || "://" in text) return null
            val lower = text.lowercase()
            if (change.containsMatchIn(lower) || !lookup.containsMatchIn(lower) ||
                !Regex("""kotlin|котлин|функци|по типам""").containsMatchIn(lower)) return null
            // Вопросительный знак в конце фразы — пунктуация. Для nullable
            // результата можно продолжить фразу, например «String → Int? в Kotlin».
            val groups = pair.findAll(text.trim().removeSuffix("?")).singleOrNull()?.groupValues ?: return null
            return Route(groups[1],groups[2])
        }

        fun accepts(text: String) = question(text) != null || snippet(text) != null || route(text) != null
        fun snippet(text: String): String? {
            val end = text.indexOf('\n')
            if (end !in 1..160) return null
            val header = text.substring(0,end).lowercase()
            if (!analyze.containsMatchIn(header) || !subject.containsMatchIn(header) ||
                change.containsMatchIn(header)) return null
            val body = text.substring(end+1).trim()
            return if (body.startsWith("```") && body.endsWith("```"))
                body.substringAfter('\n',"").removeSuffix("```").trim() else body
        }
        fun question(text: String): List<String>? {
            if (text.length > 512 || "://" in text || '\n' in text ||
                change.containsMatchIn(text.lowercase())) return null
            val symbols = symbol.findAll(text).map { it.value }.filter {
                it.first().isUpperCase() && it.substringAfterLast('.') !in setOf("kt","com","ru","org","net","io","md") && it.substringAfterLast('.').first().isLowerCase()
            }.distinct().toList()
            // По разговорному имени выбираем точку входа. Ответ и связи всегда
            // вычисляются из снимка. Обычный разговор о зеркале остаётся в чате.
            val lower = text.lowercase()
            if (symbols.isEmpty() && ask.containsMatchIn(lower) &&
                Regex("""в (?:тво[её]м |сво[её]м )?(?:коде|проекте)|по графу (?:кода|проекта)""").containsMatchIn(lower)) {
                val roots = listOfNotNull(
                    if ("зеркал" in lower) if ("свер" in lower) "MirrorChecker.check" else "MirrorStep.run" else null,
                    if ("дольмен" in lower) "DolmenCircle.seat" else null,
                    if ("врат" in lower) "GateWho.of" else null,
                    if ("координат" in lower) "Coordinates.aboutRecord" else null,
                )
                if (roots.size in 1..2) return roots
            }
            return when {
                symbols.size in 1..2 && ask.containsMatchIn(text.lowercase()) -> symbols
                symbols.isEmpty() && (selfRequest(text) || self.containsMatchIn(lower)) -> emptyList()
                else -> null
            }
        }
    }
}
