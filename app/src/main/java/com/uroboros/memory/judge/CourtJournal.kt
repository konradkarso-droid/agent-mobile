package com.uroboros.memory.judge

import com.uroboros.memory.judge.CourtLearning.Forecast
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Ограниченный журнал только для прогнозов. Оценки берутся из таблицы
 * судьи, косвенные свидетельства проверяются по доступным записям заново. Чтение и замена сериализованы для всех окон и службы.
 * Вызов с экрана проверки не записывает даже пересчитанную статистику. */
internal class CourtJournal(private val file: File) {
    suspend fun measure(
        print: String, candidates: List<CourtLearning.Candidate>?, allowed: () -> Boolean,
        rows: suspend () -> List<JudgeVerdict>, clock: () -> Long = System::currentTimeMillis,
        observations: suspend (List<JudgeVerdict>, List<Forecast>) -> CourtWitness? = { _, _ -> null },
    ): String = lock.withLock {
        if (!allowed()) return@withLock PAUSED
        val before = read()
        val current = rows()
        if (!allowed()) return@withLock PAUSED
        val witness = observations(current, before)
        if (!allowed()) return@withLock PAUSED
        val result = CourtLearning.observe(print, before, current, candidates.orEmpty(), clock(), witness)
        if (!allowed()) return@withLock PAUSED
        if (candidates != null && result.forecasts != before) {
            if (!save(result.forecasts, allowed)) return@withLock PAUSED
        }
        result.summary()
    }

    private fun read(): List<Forecast> {
        if (Files.notExists(file.toPath())) return emptyList()
        require(file.length() in 33L..MAX_BYTES)
        val all = file.readBytes()
        val body = all.copyOf(all.size - 32)
        require(hash(body).contentEquals(all.copyOfRange(body.size, all.size)))
        return DataInputStream(ByteArrayInputStream(body)).use { input ->
            val version = input.readUTF()
            require(version == FORMAT || version == FIRST_FORMAT)
            val count = input.readInt()
            require(count in 0..CourtShadow.SNAPSHOT_LIMIT)
            val records = List(count) {
                val key = input.readUTF()
                val group = input.readUTF()
                val at = input.readLong()
                val proposal = input.readUTF().ifEmpty { null }
                val warned = input.readBoolean()
                val first = input.readLong().takeUnless { it == 0L }
                require(token.matches(key) && token.matches(group) && at > 0)
                require(proposal == null || token.matches(proposal))
                require((!warned || proposal != null) && (first == null || first > at))
                val sample = if (version == FIRST_FORMAT) null else input.readUTF().ifEmpty { null }
                require(sample == null || token.matches(sample))
                Forecast(key, group, at, proposal, warned, first, sample)
            }
            require(input.read() == -1 && records.distinctBy { it.key }.size == count)
            records
        }
    }

    private fun save(records: List<Forecast>, allowed: () -> Boolean): Boolean {
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).use { output ->
            output.writeUTF(FORMAT)
            output.writeInt(records.size)
            for (record in records) with(output) {
                writeUTF(record.key)
                writeUTF(record.group)
                writeLong(record.at)
                writeUTF(record.proposedBy.orEmpty())
                writeBoolean(record.warned)
                writeLong(record.firstReview ?: 0L)
                writeUTF(record.sample.orEmpty())
            }
        }
        val data = buffer.toByteArray()
        require(data.size + 32 <= MAX_BYTES)
        val tmp = File.createTempFile("court-", ".tmp", file.parentFile)
        try {
            FileOutputStream(tmp).use { it.write(data); it.write(hash(data)); it.fd.sync() }
            if (!allowed()) return false
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            return true
        } finally {
            tmp.delete()
        }
    }

    companion object {
        const val PAUSED = "Обучение приостановлено защитой телефона."
        private const val FIRST_FORMAT = "court-observation-1"
        private const val FORMAT = "court-observation-2"
        // Объявленная граница файла с отпечатками ограниченной выборки.
        private const val MAX_BYTES = 32768L
        private val token = Regex("[A-Za-z0-9_-]{43}")
        private val lock = Mutex()
        private fun hash(data: ByteArray) = MessageDigest.getInstance("SHA-256").digest(data)
    }
}
