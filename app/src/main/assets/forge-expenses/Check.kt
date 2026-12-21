package org.forge.expenses

import java.io.File
import java.nio.file.Files

/** Прогон в отдельном временном каталоге, без доступа к данным телефона. */
fun main() {
    val folder = Files.createTempDirectory("expenses-check").toFile()
    try {
        val book = Storage(folder)
        check(book.read().entries.isEmpty())
        for (invalid in listOf("", " ", "0", "-3", "2,333", "1e2", "1.2.3", "1000000000"))
            check(Amount.parse(invalid) == null)
        check(Amount.parse("0,01") == 1L && Amount.parse("0.1") == 10L)
        check(Amount.show(Amount.parse("1,1")!! + Amount.parse("0.2")!!) == "1,30")
        for (value in listOf("120", "80")) book.change { it.add(Amount.parse(value)!!) }
        val again = Storage(folder).read()
        check(again.entries == listOf(12000L, 8000L))
        check(Amount.show(again.total) == "200,00")
        // CHECK_CHART
        check(book.change { it.undo() }.total == 12000L)
        check(runCatching { book.change { it.add(-1) } }.isFailure)
        check(Storage(folder).read().total == 12000L)
        val damaged = File(folder, "expenses.txt")
        damaged.writeText("broken")
        check(runCatching { book.change { it.add(100) } }.isFailure)
        check(damaged.readText() == "broken")
        println("OK expenses")
    } finally {
        folder.deleteRecursively()
    }
}
