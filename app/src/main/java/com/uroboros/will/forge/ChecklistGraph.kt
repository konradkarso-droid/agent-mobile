package com.uroboros.will.forge

/**
 * Чеклист как исполняемая программа: текст остаётся источником правды, код —
 * его интерпретатор. Чек = проектирование (топологический порядок, ложные
 * развилки) и стройка (ворота: машинные оракулы + аттестации владельца).
 *
 * Два агента с чеклистами над одной задачей спорят обоснованно: reconcile
 * сводит графы, evidence побеждает открытость, конфликтующие уточняющие
 * вопросы и порядок-конфликт зависимостей одной пары видны как спор, пункты
 * только одной стороны — развилка разбиения, не закрываются молча (divergent),
 * а ветки с ложной предпосылкой (assumes) разваливаются.
 *
 * Чистая логика L1: ни Android, ни модели. Оракулы (CI/kotlinc/тесты) и
 * аттестации владельца приходят извне как evidence; код лишь считает состояния.
 */
object ChecklistGraph {

    enum class Gate { CI, COMPILE, TEST, L1, HUMAN }
    enum class State { CLOSED, READY, BLOCKED, NEEDS_ANSWER }

    data class Item(
        val id: String,
        val closed: Boolean,
        val gate: Gate,
        val depends: List<String> = emptyList(),
        val ask: String? = null,
        val evidence: String? = null,
        val assumes: String? = null,
    )

    data class Graph(val items: List<Item>) {
        val byId: Map<String, Item> = items.associateBy { it.id }
    }

    data class Consensus(
        val closed: Set<String>,
        val conflicts: List<String>,
        val divergent: List<String>,
        val dismantled: List<String>,
    )

    private val KV = Regex("""(\w+):("([^"]*)"|[^\s"]+)""")

    fun parse(md: String): Graph {
        val items = mutableListOf<Item>()
        for (raw in md.lineSequence()) {
            val line = raw.trim()
            val closed = line.startsWith("- [x]")
            if (!closed && !line.startsWith("- [ ]")) continue
            val body = line.removePrefix("- [x]").removePrefix("- [ ]").trim()
            val kv = KV.findAll(body).associate { m ->
                m.groupValues[1] to (m.groupValues[3].ifEmpty { m.groupValues[2] }.trim('"'))
            }
            val id = kv["id"] ?: continue
            items.add(
                Item(
                    id = id,
                    closed = closed,
                    gate = kv["gate"]?.let { runCatching { Gate.valueOf(it.uppercase()) }.getOrNull() } ?: Gate.HUMAN,
                    depends = kv["depends"]?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList(),
                    ask = kv["ask"],
                    evidence = kv["evidence"],
                    assumes = kv["assumes"],
                )
            )
        }
        return Graph(items)
    }

    fun state(g: Graph, id: String): State {
        val it = g.byId[id] ?: return State.BLOCKED
        if (it.closed) return State.CLOSED
        if (!it.depends.all { d -> g.byId[d]?.closed == true }) return State.BLOCKED
        if (it.gate == Gate.HUMAN && it.ask != null && it.evidence.isNullOrBlank()) return State.NEEDS_ANSWER
        return State.READY
    }

    /** Уточняющие вопросы: готовые human-пункты без evidence. */
    fun questions(g: Graph): List<String> =
        g.items.filter { state(g, it.id) == State.NEEDS_ANSWER }.mapNotNull { it.ask }

    /** Машинные ворота, готовые к прогону (оракул вызовет шов, не модель). */
    fun readyMachine(g: Graph): List<Item> =
        g.items.filter { it.gate != Gate.HUMAN && state(g, it.id) == State.READY }

    /** Закрыть пункт: human требует evidence; зависимости должны быть закрыты. */
    fun close(g: Graph, id: String, evidence: String): Graph? {
        val it = g.byId[id] ?: return null
        if (it.closed) return g
        if (!it.depends.all { d -> g.byId[d]?.closed == true }) return null
        if (it.gate == Gate.HUMAN && evidence.isBlank()) return null
        if (evidence.isBlank()) return null
        return Graph(g.items.map { x -> if (x.id == id) x.copy(closed = true, evidence = evidence) else x })
    }

    /** Проектирование: топологический порядок; цикл = null (ошибка чеклиста). */
    fun design(g: Graph): List<String>? {
        val indeg = g.items.associate { it.id to it.depends.count { d -> g.byId.containsKey(d) } }.toMutableMap()
        val queue = ArrayDeque(indeg.filterValues { it == 0 }.keys)
        val order = mutableListOf<String>()
        while (queue.isNotEmpty()) {
            val id = queue.removeFirst()
            order.add(id)
            for (x in g.items) if (id in x.depends) {
                indeg[x.id] = indeg[x.id]!! - 1
                if (indeg[x.id] == 0) queue.addLast(x.id)
            }
        }
        return if (order.size == g.items.size) order else null
    }

    /** Спор двух агентов: evidence побеждает открытость; конфликт вопросов и
     *  порядок-конфликт зависимостей одной пары видны как спор; пункты только
     *  одной стороны — развилка разбиения (divergent), не закрываются молча;
     *  ветки с ложной предпосылкой (assumes не закрыт) разваливаются. */
    fun reconcile(a: Graph, b: Graph): Consensus {
        val closed = mutableSetOf<String>()
        val conflicts = mutableListOf<String>()
        val divergent = mutableListOf<String>()
        for (id in a.byId.keys + b.byId.keys) {
            val x = a.byId[id]; val y = b.byId[id]
            if (x == null || y == null) {
                divergent.add(id)
                continue
            }
            val xc = x.closed && !x.evidence.isNullOrBlank()
            val yc = y.closed && !y.evidence.isNullOrBlank()
            if (xc || yc) closed.add(id)
            else if (!x.closed && !y.closed && x.ask != null && y.ask != null && x.ask != y.ask)
                conflicts.add(id)
        }
        // Порядок-конфликт: у одной стороны x depends:y, у другой y depends:x.
        for (x in a.items) for (dep in x.depends) {
            val opposite = b.byId[dep]?.depends?.contains(x.id) == true
            val own = a.byId[dep]?.depends?.contains(x.id) == true
            val pair = "${x.id}/$dep"
            if (opposite && !own && pair !in conflicts) conflicts.add(pair)
        }
        val dismantled = (a.items + b.items)
            .filter { !it.closed && it.assumes != null && it.assumes !in closed }
            .map { it.id }
            .distinct()
        return Consensus(closed, conflicts, divergent, dismantled)
    }
}
