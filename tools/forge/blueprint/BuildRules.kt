package com.uroboros.will.forge

import java.io.File

/**
 * Пытаемся восстановить отсутствующие условия из двоичных признаков
 * и границы из наблюдений. Ни тексты ответов, ни эталонный модуль не нужны.
 * Все вставки — логические выражения над именами каркаса либо целые числа.
 */
private data class Rule(val kind: String, val name: String, val features: List<String>,
                        val rows: MutableList<String> = mutableListOf()) {
    fun solve(budget: Int): String {
        val gate = kind == "gate"
        require(if (gate) features.size in 1..6 else kind == "limit" && features.isEmpty())
        require(features.distinct().size == features.size)
        require(rows.all { it.first() in "+-" && it.drop(1).matches(
            if (gate) Regex("[01]{${features.size}}") else Regex("[0-9]{1,3}")) })
        // Три решения для признака — пропустить, потребовать, исключить.
        // Для чисел перебираем три десятичные позиции, от 000 до 999.
        val widths = if (gate) listOf(2) + List(features.size) { 3 } else listOf(10, 10, 10)
        fun number(digits: List<Int>) = digits.fold(0) { n, d -> n * 10 + d }
        val selection = ForgeCore.select(widths, ForgeCore.Profile.DESKTOP, budget) { prefix ->
            val full = prefix.size == widths.size
            val any = gate && prefix.firstOrNull() == 1
            // Одно условие с И и ИЛИ — один кандидат. Пустое правило не строим.
            if (gate && full && prefix.drop(1).count { it != 0 } < (if (any) 2 else 1)) return@select false
            rows.all { row ->
                val expected = row[0] == '+'
                if (gate) {
                    // У И уже полученный отказ окончателен, у ИЛИ окончателен успех.
                    val decisive = (1 until prefix.size).any { i ->
                        prefix[i] != 0 && ((prefix[i] == 1) == (row[i] == '1')) == any
                    }
                    if (decisive) expected == any else !full || expected != any
                } else {
                    // Все окончания текущего префикса лежат в одном интервале.
                    val scale = listOf(1000, 100, 10, 1)[prefix.size]
                    val lower = number(prefix) * scale
                    val input = row.drop(1).toInt()
                    if (expected) lower + scale - 1 >= input else lower < input
                }
            }
        }
        println("$name ${selection.decision} nodes=${selection.nodes} rejected=${selection.rejected}")
        require(selection.decision == ForgeCore.Decision.UNIQUE) { "Не установлено правило $name" }
        val picks = selection.picks
        if (!gate) return number(picks).toString()
        return features.indices.mapNotNull { i ->
            when (picks[i + 1]) {
                1 -> features[i]
                2 -> "!" + features[i]
                else -> null
            }
        }.joinToString(if (picks.first() == 1) " || " else " && ")
    }
}

fun main(args: Array<String>) {
    val rules = linkedMapOf<String, Rule>()
    val identifier = Regex("[a-z][A-Za-z0-9]*")
    var current: Rule? = null
    File("rules.txt").forEachLine { raw ->
        val line = raw.substringBefore('#').trim()
        if (line.isEmpty()) return@forEachLine
        if (line[0] in "+-") requireNotNull(current).rows.add(line)
        else {
            val words = line.split(' ')
            require(words.size >= 2 && words.all { it.matches(identifier) })
            val rule = Rule(words[0], words[1], words.drop(2))
            require(rules.put(rule.name, rule) == null)
            current = rule
        }
    }
    val frame = File("Promises.kt.in").readText()
    val hole = Regex("@([A-Za-z0-9]+)@")
    val keys = hole.findAll(frame).map { it.groupValues[1] }.toList()
    require(keys.isNotEmpty() && keys.toSet() == rules.keys)
    val budget = args.singleOrNull()?.toInt() ?: ForgeCore.Profile.DESKTOP.budget
    val values = rules.mapValues { it.value.solve(budget) }
    val code = hole.replace(frame) { values.getValue(it.groupValues[1]) }
    require('@' !in code)
    val target = File("Promises.kt")
    require(target.createNewFile())
    target.writeText(code)
}
