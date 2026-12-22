package com.uroboros.project

import com.uroboros.util.LexemeSpectrum
import com.uroboros.util.LocalContinuation

import com.uroboros.util.FragmentContracts
import java.security.MessageDigest

/**
 * Один и тот же fwcd на стенде и в приложении. Буфер и дерево принадлежат одному разбору.
 * Дерево передаёт байты UTF-8, паспорта — позиции UTF-16. Не определяет перегрузки,
 * типы по выражениям и динамические переходы. Восстановленный после ошибки участок
 * помечен, отсутствие связи в нём не доказательство. Объявленные пределы см. tree.c.
 */
object KotlinTree {
    private external fun symbols(): Array<String>
    private external fun nodes(source: ByteArray): IntArray?
    private val names by lazy { System.loadLibrary("uroboros_graph"); symbols() }

    data class Source(val path: String, val hash: String, val errors: List<Int>,
                      val imports: List<String>, val functions: List<Function>,
                      val initializers: List<ProjectGraph.Node>,
                      val units: List<List<String>>, val fields: List<Field>,
                      val references: Set<String>)
    data class Field(val owner: String, val name: String, val type: String?, val location: String)

    /**
     * Читаем только явные свойства класса, включая параметры val/var конструктора.
     * Для a.b.f ищем объявленный тип a, в нём b и только затем владельца f.
     * Без вывода типов, наследования, разрешения пакетов и неявных получателей.
     * Одинаковые ключи не сливаем. Объявление с неизвестным типом блокирует выбор.
     * Таблица нужна при сборке, в APK сохраняем только след выбранных переходов.
     */
    fun bind(files: List<ProjectGraph.FileNode>, fields: List<Field>): List<ProjectGraph.FileNode> {
        val members = fields.groupBy { it.owner to it.name }
        fun resolve(owner: String, site: ProjectGraph.Site): ProjectGraph.Site {
            if ('.' !in site.qualifier) return site
            val unknown = site.copy(qualifier = "?")
            val path = site.qualifier.split('.')
            val trace = mutableListOf<String>()
            var current = owner
            for (name in path) {
                val field = members[current to name]?.singleOrNull() ?: return unknown
                current = field.type ?: return unknown
                trace += "$name → $current (${field.location})"
            }
            return site.copy(qualifier = current, via = trace.joinToString())
        }
        return files.map { file ->
            file.copy(functions = file.functions.map { node ->
                node.copy(calls = node.calls.map { resolve(node.owner,it) })
            })
        }
    }

    data class Function(
        val contract: FragmentContracts.Contract, val line: Int, val shape: String,
        val digest: String, val sites: List<ProjectGraph.Site>, val incomplete: Boolean,
    )

    fun routeContracts(source: Source): List<FragmentContracts.Contract> {
        if (source.errors.isNotEmpty() || !source.path.startsWith("app/src/main/")) return emptyList()
        return source.functions.map { it.contract }.filter { c ->
            c.output != null && c.owner.isEmpty() && FragmentContracts.Mark.TOP_LEVEL in c.marks &&
                c.marks.none { it in setOf(FragmentContracts.Mark.SUSPEND, FragmentContracts.Mark.NO_BODY,
                    FragmentContracts.Mark.PRIVATE, FragmentContracts.Mark.GENERIC) } &&
                c.parameters.none { it.vararg || it.type == null }
        }
    }

    fun Source.fileNode() = ProjectGraph.FileNode(path, hash, errors, imports, functions.map { f ->
        val c = f.contract
        ProjectGraph.Node(c.owner, c.name, f.line, c.start, c.parameters.map { it.type ?: "?" },
            c.receiver, c.output, f.shape.takeUnless { FragmentContracts.Mark.NO_BODY in c.marks },
            f.digest, f.incomplete, f.sites)
    } + initializers, references)

    /** Только явно переданный фрагмент. Не запускаем его и не добавляем в снимок приложения. */
    fun inspect(code: String, spectrum: LexemeSpectrum? = null): String {
        if (code.length > 6000 || code.toByteArray().size > 6000)
            return "Фрагмент превышает 6000 байт UTF-8. Пришлите одну или две функции."
        val src = read("Фрагмент.kt", code)
        if (src.errors.isNotEmpty()) return "Частичный разбор Kotlin, строки: " + src.errors.take(8).joinToString() +
            ". Сопоставление пропущено."
        if (src.functions.isEmpty()) return "В этом фрагменте объявлений функций не найдено."
        val file = src.fileNode()
        val g = ProjectGraph("local", src.hash, listOf(file))
        val addresses = file.functions.take(src.functions.size).map { ProjectGraph.Address(file,it) }
        return buildString {
            appendLine("Локальный разбор Kotlin. Функций: " + addresses.size + ". Код не запускался.")
            for (a in addresses.take(6)) {
                appendLine(a.title + " " + a.node.signature)
                appendLine("Вызовы внутри: " + a.node.calls.map { it.name }.distinct().take(6).joinToString().ifEmpty { "не видны" })
            }
            if (addresses.size > 6) appendLine("Показаны первые шесть.")
            if (addresses.size == 2) {
                val match = g.compare(addresses.first(), addresses.last())
                fun verdict(v: Boolean?) = when(v) { true -> "совпадают"; false -> "различаются"; null -> "нет данных" }
                appendLine("Формы тел: " + verdict(match.sameShape))
                appendLine("Явные типы входа и выхода: " + verdict(match.sameContract))
            }
            if (spectrum != null && src.units.isNotEmpty()) {
                var example: LexemeSpectrum.Point? = null
                var hits = 0
                var abstained = 0
                var refined = 0
                var lost = 0
                val score = src.units.fold(LexemeSpectrum.Score()) { total, unit ->
                    val recent = LocalContinuation()
                    total + spectrum.evaluate(unit) { point ->
                        val leader = recent.rank(point.prediction, point.context.previous)
                        if (leader == point.actual) refined++
                        else if (point.prediction.expected == point.actual) lost++
                        val choices = point.prediction.shortlist(3)
                        if (choices.isEmpty()) abstained++
                        else if (choices.any { it.token == point.actual }) hits++
                        if (example == null && point.comparison == LexemeSpectrum.Comparison.DEVIATION) example = point
                    }
                }
                appendLine("Переходы по словарю приложения с концом функции: совпало ${score.matches}, " +
                    "разошлось ${score.deviations}, ничьих ${score.ties}, неизвестных ${score.unknown}.")
                appendLine("С памятью текущей функции угадано $refined из ${score.total}, потеряно прежних попаданий $lost.")
                appendLine("До трёх вариантов: попали $hits из ${score.total}, без ставки $abstained.")
                example?.let { appendLine("После ${it.context.previous} ожидалось ${it.prediction.expected}, " +
                    "встретилось ${it.actual}. Редкость сама по себе не ошибка.")
                    appendLine("Варианты по числу наблюдений: " +
                        it.prediction.shortlist(3).joinToString { c -> "${c.token} (${c.count})" })
                }
            }
            append("Роль за пределами фрагмента и поведение не установлены.")
        }
    }

    fun read(path: String, source: String): Source {
        val tags = names
        val bytes = source.toByteArray()
        val tree = nodes(bytes) ?: error("Разбор недоступен или превышен лимит дерева: $path")
        val hash = digest(bytes)
        val offsets = IntArray(bytes.size + 1)
        var pos = 0
        for (i in bytes.indices) {
            offsets[i] = pos
            val b = bytes[i].toInt() and 255
            if (b !in 128..191) pos += if (b >= 240) 2 else 1
        }
        offsets[bytes.size] = pos
        require(pos == source.length)
        fun tag(i: Int) = tags.getOrNull(tree[i * 5]) ?: "ERROR"
        fun start(i: Int) = offsets[tree[i * 5 + 1]]
        fun end(i: Int) = offsets[tree[i * 5 + 2]]
        fun line(i: Int) = tree[i * 5 + 3]
        fun next(i: Int) = tree[i * 5 + 4]
        fun text(i: Int) = source.substring(start(i), end(i))
        fun children(i: Int): List<Int> = buildList {
            var c = i + 1
            while (c < next(i)) { add(c); c = next(c) }
        }
        fun child(i: Int, type: String) = children(i).firstOrNull { tag(it) == type }
        val errors = mutableListOf<Int>()
        val functions = mutableListOf<Function>()
        val imports = mutableListOf<String>()
        val owners = mutableListOf<Pair<Int, String>>()
        val comments = setOf("line_comment", "multiline_comment")
        val classes = setOf("class_declaration", "object_declaration", "companion_object")
        val identifiers = setOf("simple_identifier", "type_identifier")
        val initializers = mutableListOf<ProjectGraph.Node>()
        // Только прямое присваивание val/var x = Type(...). Область блока и
        // предшествующая позиция обязательны. Это подсказка, а не вывод типов.
        val fields = mutableListOf<Field>()
        val plainType = Regex("""[A-Z]\w*(?:\.[A-Z]\w*)*""")
        val simplePath = Regex("""[a-z_]\w*(?:\.[a-z_]\w*)+""")
        fun recordField(i: Int) {
            if (owners.isEmpty()) return
            val id = child(i,"simple_identifier") ?: return
            val colon = child(i,":")
            val type = colon?.let {
                val until = child(i,"=")?.let(::start) ?: end(i)
                source.substring(end(it),until).trim().takeIf(plainType::matches)
            }
            fields.add(Field(owners.joinToString(".") { it.second }, text(id),type,
                path.substringAfterLast('/') + ":" + line(id)))
        }
        val constructor = Regex("""(?:val|var)\s+(\w+)\s*=\s*([A-Z]\w*)\s*[(\{]""")
        // Локальное имя для пути по полям. Проверку каждого типа оставляем bind.
        // Вызовы, делегаты, var и присваивания через другое локальное имя исключены.
        val pathAlias = Regex("""val\s+([a-z_]\w*)\s*=\s*([a-z_]\w*(?:\.[a-z_]\w*)+)""")
        data class Alias(val path: String, val declaration: Int, val until: Int)
        fun sitesIn(root: Int): List<ProjectGraph.Site> = buildList {
            val aliases = mutableMapOf<String, Alias>()
            val locals = mutableMapOf<String, Pair<String, Int>>()
            val scopes = mutableListOf<Int>()
            // Даже совпадение вне ближайшего блока лучше пропустить, чем приписать
            // вызов одноимённому полю вместо параметра или локальной переменной.
            val shadow = mutableSetOf<String>()
            var j = root + 1
            while (j < next(root)) {
                while (scopes.isNotEmpty() && scopes.last() <= j) scopes.removeAt(scopes.lastIndex)
                when (tag(j)) {
                    "function_declaration" -> { j = next(j); continue }
                    "statements" -> scopes.add(next(j))
                    "variable_declaration", "parameter" -> child(j,"simple_identifier")?.let {
                        val name = text(it)
                        shadow.add(name)
                        if (aliases[name]?.declaration != j) aliases.remove(name)
                    }
                    "property_declaration" -> {
                        if (scopes.isNotEmpty() && end(j) - start(j) <= 256) {
                            val alias = pathAlias.matchEntire(text(j))
                            val declaration = child(j, "variable_declaration")
                            if (alias != null && declaration != null) {
                                val (name, fieldPath) = alias.destructured
                                val base = fieldPath.substringBefore('.')
                                // Неявный it лямбды может скрыть оба имени.
                                if (name != "it" && base != "it" && name !in shadow && base !in shadow)
                                    aliases[name] = Alias(fieldPath, declaration, scopes.last())
                            }
                        }
                        val match = constructor.matchAt(source, start(j))
                        if (match != null) locals[match.groupValues[1]] =
                            match.groupValues[2] to (scopes.lastOrNull() ?: next(root))
                    }
                    "call_expression" -> {
                        val callee = j + 1
                        val id = when (tag(callee)) {
                            "simple_identifier" -> callee
                            "navigation_expression" -> children(callee).lastOrNull()
                                ?.let { child(it, "simple_identifier") }
                            else -> null
                        }
                        if (id != null) {
                            val prefix = if (callee == id) "" else source.substring(start(callee), start(id)).trim().removeSuffix(".").trim()
                            val first = prefix.substringBefore('.')
                            val alias = aliases[first]
                            val receiver = when {
                                callee == id -> ""
                                alias != null && j < alias.until && (prefix == first || simplePath.matches(prefix)) ->
                                    alias.path + prefix.removePrefix(first)
                                simplePath.matches(prefix) -> if (prefix.substringBefore('.') in shadow) "?" else prefix
                                else -> children(callee).firstOrNull()?.takeIf { tag(it) in identifiers }?.let(::text) ?: "?"
                            }
                            val owner = locals[receiver]?.takeIf { j < it.second }?.first ?: receiver
                            add(ProjectGraph.Site(text(id).trim('`'), owner, line(id)))
                        }
                    }
                }
                j++
            }
        }
        val units = mutableListOf<List<String>>()
        var functionEnd = -1
        val references = mutableSetOf<String>()
        val range = 0 until tree.size / 5
        for (i in range) {
            while (owners.isNotEmpty() && owners.last().first <= i) owners.removeAt(owners.lastIndex)
            when (tag(i)) {
                // Ссылка может использоваться как обработчик. Имя не доказывает
                // вызов, но исключает уверенное заключение об отсутствии связи.
                "callable_reference", "navigation_suffix" -> if (
                    tag(i) == "callable_reference" || source.startsWith("::", start(i))
                ) children(i).lastOrNull { tag(it) == "simple_identifier" }?.let {
                    references += text(it).trim('`')
                }
                "ERROR" -> errors += line(i)
                "import_header" -> imports += text(i).removePrefix("import").trim()
                in classes -> owners += next(i) to (child(i, "type_identifier")?.let(::text) ?: "Companion")
                "class_parameter" -> if (i >= functionEnd && child(i,"binding_pattern_kind") != null) recordField(i)
                "property_declaration" -> if (i >= functionEnd) {
                    child(i,"variable_declaration")?.let(::recordField)
                    val sites = sitesIn(i)
                    if (sites.isNotEmpty()) {
                        val variable = child(i, "variable_declaration")?.let { child(it, "simple_identifier") }
                        val name = variable?.let(::text) ?: "строка " + line(i)
                        initializers += ProjectGraph.Node(owners.joinToString(".") { it.second }, "<val $name>",
                            line(i), start(i), emptyList(), null, null, null, digest(text(i).toByteArray()),
                            (i until next(i)).any { tag(it) == "ERROR" }, sites)
                    }
                }
                "function_declaration" -> {
                    // Вложенное объявление уже учтено внутри внешнего. Значений
                    // идентификаторов и литералов в словаре нет, только типы листьев.
                    if (i >= functionEnd) {
                        val leaves = (i until next(i)).filter { next(it) == it+1 && tag(it) !in comments }
                            .map { tag(it) }
                        if (leaves.isNotEmpty()) units.add(leaves)
                    }
                    functionEnd = maxOf(functionEnd, next(i))
                    val nameId = child(i, "simple_identifier") ?: run { errors.add(line(i)); -1 }
                    if (nameId < 0) continue
                    val name = text(nameId).trim('`')
                    val owner = owners.joinToString(".") { it.second }
                    owners += next(i) to name
                    val args = child(i, "function_value_parameters")
                    if (args == null || name.isBlank()) { errors += line(i); continue }
                    val parts = children(args).filterNot { tag(it) in comments }
                    val params = parts.mapIndexedNotNull { index, p ->
                        if (tag(p) != "parameter") return@mapIndexedNotNull null
                        val field = child(p, "simple_identifier")?.let(::text) ?: "?"
                        val type = child(p, ":")?.let { source.substring(end(it), end(p)).trim().ifBlank { null } }
                        val vararg = parts.getOrNull(index - 1)?.let {
                            tag(it) == "parameter_modifiers" && text(it).contains("vararg")
                        } == true
                        FragmentContracts.Parameter(field, type, vararg, parts.getOrNull(index + 1)?.let(::tag) == "=")
                    }
                    val body = child(i, "function_body")
                    val colon = child(i, ":")
                    val typeEnd = child(i, "type_constraints") ?: body
                    val output = colon?.let {
                        source.substring(end(it), typeEnd?.let(::start) ?: end(i)).trim().ifBlank { null }
                    }
                    val receiver = child(i, "receiver_type")?.let(::text)
                    val calls = sitesIn(i)
                    val shape = StringBuilder()
                    val bad = (i until next(i)).any { tag(it) == "ERROR" }
                    if (body != null) for (j in body until next(body)) {
                        if (tag(j) !in comments) shape.append(tag(j)).append(' ')
                    }
                    val modifiers = child(i, "modifiers")?.let { text(it).split(Regex("\\s+")) }.orEmpty()
                    val marks = buildSet {
                        if (owner.isEmpty()) add(FragmentContracts.Mark.TOP_LEVEL)
                        if ("private" in modifiers) add(FragmentContracts.Mark.PRIVATE)
                        if ("suspend" in modifiers) add(FragmentContracts.Mark.SUSPEND)
                        if (child(i, "type_parameters") != null) add(FragmentContracts.Mark.GENERIC)
                        if (body == null) add(FragmentContracts.Mark.NO_BODY)
                    }
                    val contract = FragmentContracts.Contract(path, hash, start(i), end(i), owner, name,
                        receiver, output, marks, params, calls.map { it.name }.distinct())
                    functions += Function(contract, line(i), digest(shape.toString().toByteArray()),
                        digest(text(i).toByteArray()), calls, bad)
                }
            }
        }
        return Source(path, hash, errors.distinct(), imports, functions, initializers, units, fields, references)
    }

    private fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
}
