package com.uroboros.util

/**
 * Паспорта именованных функций. Только наблюдаемый синтаксис: тип записан
 * в исходнике, а не разрешён компилятором. Вызов по имени не доказывает
 * целевой символ, эффект или предусловие. Не разрешает вставку/исполнение.
 * Поточный читатель не читает ФС сам, не доверяет пути как полномочию.
 */
object FragmentContracts {
    // Объявленная граница рекурсии, не найденный оптимум качества/нагрева.
    const val MAX_PLAN_DEPTH = 32
    enum class Mark { TOP_LEVEL, PRIVATE, GENERIC, NO_BODY, SUSPEND, RETURN, THROW, ASSIGNMENT, GUARD_LIKE }
    data class Parameter(val name: String, val type: String?, val vararg: Boolean = false, val default: Boolean = false)
    data class Contract(
        val path: String, val sha256: String, val start: Int, val end: Int,
        val owner: String, val name: String, val receiver: String?, val output: String?,
        val marks: Set<Mark>, val parameters: List<Parameter>, val calls: List<String>,
    ) {
        init {
            require(path.isNotBlank() && sha256.matches(Regex("[0-9a-f]{64}")))
            require(start >= 0 && end > start && name.isNotBlank())
            require(receiver == null || receiver.isNotBlank())
            require(output == null || output.isNotBlank())
            require(parameters.all { it.name.isNotBlank() && (it.type == null || it.type.isNotBlank()) })
            require(calls.all { it.isNotBlank() } && calls.distinct().size == calls.size)
        }
    }

    /** null = фильтр не задан. Пустой список входов = функция без параметров.
     * Равенство написаний — только кандидат; вывод типов, алиасы и перегрузки
     * намеренно не угадываем. */
    data class Query(val name: String? = null, val inputs: List<String>? = null, val output: String? = null) {
        init { require(name == null || name.isNotBlank()); require(output == null || output.isNotBlank())
            require(inputs == null || inputs.all(String::isNotBlank)) }
        fun matches(contract: Contract): Boolean =
            (name == null || contract.name == name) &&
                (inputs == null || contract.parameters.map { it.type } == inputs) &&
                (output == null || contract.output == output)
    }

    data class Search(val compiler: String, val scanned: Int, val matches: Int, val candidates: List<Contract>)

    private fun escape(s: String) = s.replace("\\", "\\\\").replace("\t", "\\t").replace("\r", "\\r").replace("\n", "\\n")
    private fun unescape(s: String): String = buildString {
        var i = 0
        while (i < s.length) {
            val c = s[i++]
            if (c != '\\') append(c) else {
                require(i < s.length) { "Оборвано экранирование паспорта" }
                append(when (s[i++]) { '\\' -> '\\'; 't' -> '\t'; 'r' -> '\r'; 'n' -> '\n'
                    else -> throw IllegalArgumentException("Неизвестное экранирование паспорта") })
            }
        }
    }
    private fun row(vararg fields: String) = fields.joinToString("\t") { escape(it) }
    fun header(compiler: String): String {
        require(compiler.isNotBlank())
        return row("KOTLIN_CONTRACTS", "1", compiler)
    }
    fun footer(count: Int): String { require(count >= 0); return row("END", count.toString()) }
    fun encode(c: Contract): List<String> = buildList {
        add(row("F", c.path, c.sha256, c.start.toString(), c.end.toString(), c.owner, c.name,
            c.receiver.orEmpty(), c.output.orEmpty(), c.marks.map { it.name }.sorted().joinToString(","),
            c.parameters.size.toString(), c.calls.size.toString()))
        for (p in c.parameters) add(row("P", p.name, p.type.orEmpty(), p.vararg.toString(), p.default.toString()))
        for (call in c.calls) add(row("C", call))
    }

    /** Сканируем до footer даже после заполнения limit: обрыв не превращается
     * в «нашли всё». Нет произвольного выполнения и новых вызовов модели.
     * Память = текущая запись и limit кандидатов, не весь индекс. */
    fun search(lines: Sequence<String>, query: Query, limit: Int): Search {
        require(limit >= 0)
        var matched = 0
        val result = mutableListOf<Contract>()
        val (compiler, scanned) = scan(lines) { contract ->
            if (query.matches(contract)) {
                matched++
                if (result.size < limit) result.add(contract)
            }
        }
        return Search(compiler, scanned, matched, result.toList())
    }

    private fun scan(lines: Sequence<String>, accept: (Contract) -> Unit): Pair<String, Int> {
        val rows = lines.iterator()
        fun next(): List<String> {
            require(rows.hasNext()) { "Библиотека паспортов оборвана" }
            return rows.next().split('\t').map(::unescape)
        }
        fun nullable(s: String) = s.takeIf { it.isNotEmpty() }
        fun count(s: String) = s.toInt().also { require(it >= 0) }
        fun flag(s: String) = when (s) { "true" -> true; "false" -> false; else -> error("Неверный флаг паспорта") }
        val header = next()
        require(header.size == 3 && header[0] == "KOTLIN_CONTRACTS" && header[1] == "1" && header[2].isNotBlank())
        var scanned = 0
        while (true) {
            val fields = next()
            if (fields[0] == "END") {
                require(fields.size == 2 && count(fields[1]) == scanned && !rows.hasNext()) { "Счёт/конец библиотеки неверен" }
                return header[2] to scanned
            }
            require(fields.size == 12 && fields[0] == "F") { "Ожидался паспорт функции" }
            val params = buildList {
                repeat(count(fields[10])) {
                    val p = next()
                    require(p.size == 5 && p[0] == "P") { "Ожидался параметр" }
                    add(Parameter(p[1], nullable(p[2]), flag(p[3]), flag(p[4])))
                }
            }
            val calls = buildList {
                repeat(count(fields[11])) {
                    val c = next()
                    require(c.size == 2 && c[0] == "C") { "Ожидалось имя вызова" }
                    add(c[1])
                }
            }
            val marks = if (fields[9].isEmpty()) emptySet() else fields[9].split(',').map(Mark::valueOf).toSet()
            val contract = Contract(fields[1], fields[2], count(fields[3]), count(fields[4]), fields[5],
                fields[6], nullable(fields[7]), nullable(fields[8]), marks, params, calls)
            scanned++
            accept(contract)
        }
    }

    /** Индекс строится один раз. Планировщик затем смотрит только ведро
     * желаемого явного выхода, не перебирать все функции на каждом шаге. */
    class Index private constructor(val compiler: String, val size: Int, private val byOutput: Map<String, List<Contract>>) {
        companion object {
            fun read(lines: Sequence<String>): Index {
                val buckets = mutableMapOf<String, MutableList<Contract>>()
                val (compiler, size) = scan(lines) { c ->
                    c.output?.let { buckets.getOrPut(it) { mutableListOf() }.add(c) }
                }
                return Index(compiler, size, buckets.mapValues { (_, entries) ->
                    entries.sortedWith(compareBy<Contract> { requiredTypes(it)?.size ?: Int.MAX_VALUE }
                        .thenBy { it.path }.thenBy { it.start })
                })
            }
        }

        /** Гипотеза, не решение: только дословные типы, без владельца-объекта,
         * приватных/обобщённых/vararg-функций. Входы — наличие типов, не
         * существование конкретного значения или его смысл. Доступность
         * suspend-контекста, импортов и эффектов проверить отдельно. */
        fun plan(goal: String, available: Set<String>, maxSteps: Int, maxInspections: Int,
                 allowSuspend: Boolean = false, requireInput: Boolean = false): Plan {
            require(goal.isNotBlank() && available.all(String::isNotBlank))
            require(maxSteps in 0..MAX_PLAN_DEPTH && maxInspections >= 0)
            var inspections = 0
            var limited = false
            data class State(val known: Set<String>, val steps: List<Contract>)
            fun solve(type: String, state: State, visiting: Set<String>): State? {
                if (type in state.known) return state
                if (type in visiting) return null
                if (state.steps.size + visiting.size >= maxSteps) { limited = true; return null }
                for (candidate in byOutput[type].orEmpty()) {
                    if (inspections >= maxInspections) { limited = true; return null }
                    inspections++
                    val required = requiredTypes(candidate) ?: continue
                    if (!allowSuspend && Mark.SUSPEND in candidate.marks) continue
                    // Для вопроса «из A в B» не подходит константа B или цепочка,
                    // у которой есть независимый от A источник. Иначе поиск может
                    // вернуть готовый B, даже ни разу не рассмотрев A.
                    if (requireInput && required.isEmpty()) continue
                    var next = state
                    var possible = true
                    for (input in required) {
                        val built = solve(input, next, visiting + type)
                        if (built == null) { possible = false; break }
                        next = built
                    }
                    if (!possible) continue
                    if (next.steps.size >= maxSteps) { limited = true; continue }
                    return State(next.known + type, next.steps + candidate)
                }
                return null
            }
            val result = solve(goal, State(available, emptyList()), emptySet())
            return Plan(when {
                result != null -> if (result.steps.isEmpty()) PlanStatus.PRESENT else PlanStatus.CANDIDATE
                limited -> PlanStatus.LIMIT
                else -> PlanStatus.NO_CANDIDATE
            }, inspections, result?.steps.orEmpty())
        }
    }

    enum class PlanStatus { PRESENT, CANDIDATE, LIMIT, NO_CANDIDATE }
    data class Plan(val status: PlanStatus, val inspected: Int, val steps: List<Contract>)

    private fun requiredTypes(c: Contract): List<String>? {
        if (Mark.TOP_LEVEL !in c.marks || Mark.PRIVATE in c.marks || Mark.GENERIC in c.marks || Mark.NO_BODY in c.marks ||
            c.parameters.any { it.vararg || it.type == null }) return null
        return listOfNotNull(c.receiver) + c.parameters.filterNot { it.default }.map { it.type!! }
    }
}
