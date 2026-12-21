package org.forge.expenses

/** Длина полосы относительно наибольшей видимой суммы. Точное значение
 * показано рядом, округление влияет только на рисунок. */
internal fun bars(amounts: List<Long>): List<Int> {
    val max = amounts.maxOrNull() ?: return emptyList()
    return amounts.map { (it * 1000 / max).toInt().coerceAtLeast(1) }
}
