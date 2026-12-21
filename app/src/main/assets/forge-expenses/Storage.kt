package org.forge.expenses

import java.io.File
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption

/** Один владелец файла и последовательная очередь операций на весь процесс.
 * Ошибка чтения не даёт заменять прежние данные пустым журналом. */
internal class Storage(directory: File) {
    private val file = File(directory, "expenses.txt")
    private val temp = File(directory, "expenses.new")

    fun read(): Ledger {
        val lines = try {
            Files.readAllLines(file.toPath())
        } catch (_: NoSuchFileException) {
            return Ledger(emptyList())
        }
        check(lines.firstOrNull() == "expenses-v1")
        return Ledger(lines.drop(1).map { it.toLong() })
    }

    fun change(edit: (Ledger) -> Ledger): Ledger {
        val updated = edit(read())
        val text = updated.entries.joinToString("\n", prefix = "expenses-v1\n")
        try {
            temp.outputStream().use {
                it.write(text.toByteArray())
                it.fd.sync()
            }
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temp.delete()
        }
        return updated
    }
}
