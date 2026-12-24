package com.uroboros.memory.judge.lab

import com.uroboros.memory.judge.lab.KnowledgeForge.Stage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.FileOutputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.time.YearMonth
import java.util.Base64

/** Локальный журнал стенда. Храним только принятые признаки, без фраз,
 * координат наблюдений и имён. Отпечаток ключа не делает файл анонимным.
 * Контрольная сумма замечает порчу, происхождение файла не удостоверяет. */
internal class LessonLog {
    sealed interface Event { val at: Long }
    data class Begin(override val at: Long, val left: Long, val stream: String, val stage: Stage,
                     val alarm: Boolean, val weekday: Int, val month: YearMonth?, val votes: String) : Event
    enum class Kind { HINT, DATE, BOUNDARY, YES, NO, CONTROL }
    data class Evidence(override val at: Long, val pair: Long, val kind: Kind, val value: Int) : Event
    private val events = mutableListOf<Event>()
    private var saved: ByteArray? = null

    fun checkRoom() = check(events.size < LIMIT) { "Журнал стенда заполнен" }
    fun append(event: Event) {
        checkRoom()
        events.add(event)
    }

    private fun bytes(last: Long): ByteArray = encode {
        writeUTF("court-lessons-1")
        writeLong(last)
        writeInt(events.size)
        for (e in events) {
            writeLong(e.at)
            writeBoolean(e is Begin)
            when (e) {
                is Begin -> {
                    writeLong(e.left)
                    writeUTF(e.stream)
                    writeUTF(e.stage.name)
                    writeBoolean(e.alarm)
                    writeInt(e.weekday)
                    writeUTF(e.month?.toString().orEmpty())
                    writeUTF(e.votes)
                }
                is Evidence -> {
                    writeLong(e.pair)
                    writeUTF(e.kind.name)
                    writeInt(e.value)
                }
            }
        }
    }

    fun save(file: Path, last: Long) {
        val path = file.toAbsolutePath()
        val data = bytes(last)
        val digest = hash(data)
        val lock = path.resolveSibling(path.fileName.toString() + ".lock")
        FileChannel.open(lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
            channel.lock().use {
                if (!Files.notExists(path)) {
                    check(saved?.contentEquals(hash(checked(path))) == true) { "Журнал уже изменён" }
                }
                val tmp = Files.createTempFile(path.parent, "court-", ".tmp")
                try {
                    FileOutputStream(tmp.toFile()).use { it.write(data); it.write(digest); it.fd.sync() }
                    Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                    saved = digest
                } finally {
                    Files.deleteIfExists(tmp)
                }
            }
        }
    }

    /** Воспроизводим тот же порядок через обычный обработчик. При ошибке
     * весь новый экземпляр отбрасывается, файл остаётся на месте. */
    fun read(path: Path, replay: (Event) -> Unit): Long {
        val data = checked(path)
        val input = DataInputStream(ByteArrayInputStream(data))
        require(input.readUTF() == "court-lessons-1")
        val last = input.readLong()
        repeat(input.readInt().also { require(it in 0..LIMIT) }) {
            val at = input.readLong()
            require(at in 1..last)
            replay(if (input.readBoolean()) Begin(at, input.readLong(), input.readUTF(),
                Stage.valueOf(input.readUTF()), input.readBoolean(), input.readInt(),
                input.readUTF().takeIf { it.isNotEmpty() }?.let { YearMonth.parse(it) }, input.readUTF())
            else Evidence(at, input.readLong(), Kind.valueOf(input.readUTF()), input.readInt()))
        }
        require(input.read() == -1 && last >= 0 && bytes(last).contentEquals(data))
        saved = hash(data)
        return last
    }

    companion object {
        // Объявленные границы учебного прогона. Не вытесняем основания молча.
        private const val LIMIT = 8192
        private const val MAX_BYTES = 1024 * 1024
        private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        private fun encode(write: DataOutputStream.() -> Unit): ByteArray {
            val bytes = ByteArrayOutputStream()
            DataOutputStream(bytes).use { it.write() }
            return bytes.toByteArray()
        }
        fun stream(key: StreamKey): String = Base64.getUrlEncoder().withoutPadding().encodeToString(hash(encode {
            writeUTF(key.author)
            writeUTF(key.conversation)
            writeUTF(key.topic)
        }))
        private fun checked(path: Path): ByteArray {
            val all = Files.newInputStream(path).use { it.readNBytes(MAX_BYTES + 1) }
            require(all.size in 33..MAX_BYTES) { "Неверная длина журнала" }
            val data = all.copyOf(all.size - 32)
            require(hash(data).contentEquals(all.copyOfRange(data.size, all.size))) { "Повреждён журнал" }
            return data
        }
    }
}
