package org.forge.expenses

internal class Ledger(val entries: List<Long>) {
    init {
        // Объявленный предел для небольшого журнала. Даже при максимальной
        // сумме каждой записи итог помещается в Long.
        require(entries.size <= LIMIT && entries.all { it in 1..Amount.MAX })
    }
    val total = entries.sum()
    fun add(cents: Long) = Ledger(entries + cents)
    fun undo() = Ledger(entries.dropLast(1))

    companion object { const val LIMIT = 1000 }
}
