package com.uroboros.will

import com.uroboros.safety.SafetyZone
import com.uroboros.will.NestedCourt.State
import com.uroboros.will.NestedCourt.Task
import com.uroboros.will.NestedCourt.Transition
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.*
import java.util.zip.CRC32

/** Один каталог одной синтетической задачи. Работа только в доверенном
 * хранилище стенда. Для другой цели или порядка дат нужен новый формат.
 * Новую редакцию источника задаёт вызывающая сторона, как в NestedCourt. */
internal class ResumeCycle(
    private val dir: Path,
    private val id: String,
    private val revision: Long,
    private val budget: Int,
) {
    enum class Device { PHONE, SERVER }

    data class Frame(
        val owner: Device,
        val generation: Int = 0,
        val state: State = State.NEXT_MONTH,
        val accepted: String = "",
        val spent: Int = 0,
        val energy: Int = 100,
        val busy: Boolean = false,
    ) {
        val active get() = state == State.NEXT_MONTH || state == State.CONTROL
    }

    private val goal = "common-months-v1|$id|$revision|$budget"
    private val record = dir.resolve("cycle")
    private val lock = dir.resolve("lock")

    init {
        require(id.matches(Regex("[a-zA-Z0-9_-]{1,48}")) && revision >= 0 && budget in 0..6)
    }

    fun create(owner: Device, energy: Int = 100) {
        require(energy in 0..100)
        Files.createDirectory(dir)
        Files.createFile(lock)
        exclusive { save(Frame(owner, energy = energy)) }
    }

    private inline fun <T> exclusive(block: () -> T): T {
        require(Files.isDirectory(dir, NOFOLLOW_LINKS))
        return FileChannel.open(lock, WRITE, NOFOLLOW_LINKS).use { channel ->
            checkNotNull(channel.tryLock()) { "Цикл уже выполняется" }.use { block() }
        }
    }

    private fun checksum(body: String) = CRC32().apply { update(body.toByteArray()) }.value

    private fun save(f: Frame) {
        val body = listOf(goal, f.owner, f.generation, f.state, f.accepted, f.spent, f.energy, f.busy)
            .joinToString("|")
        val bytes = ByteBuffer.wrap("$body|${checksum(body)}".toByteArray())
        val tmp = Files.createTempFile(dir, "pending-", ".tmp")
        try {
            FileChannel.open(tmp, WRITE, NOFOLLOW_LINKS).use { out ->
                while (bytes.hasRemaining()) out.write(bytes)
                out.force(true)
            }
            Files.move(tmp, record, ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(tmp)
        }
    }

    private fun load(): Frame {
        val raw = FileChannel.open(record, READ, NOFOLLOW_LINKS).use { input ->
            val bytes = ByteBuffer.allocate(513)
            while (bytes.hasRemaining() && input.read(bytes) >= 0) Unit
            require(bytes.hasRemaining())
            String(bytes.array(), 0, bytes.position(), Charsets.UTF_8)
        }
        val body = raw.substringBeforeLast('|')
        require(raw == "$body|${checksum(body)}" && body.startsWith("$goal|"))
        val fields = body.removePrefix("$goal|").split('|')
        require(fields.size == 7)
        val f = Frame(Device.valueOf(fields[0]), fields[1].toInt(), State.valueOf(fields[2]),
            fields[3], fields[4].toInt(), fields[5].toInt(), fields[6].toBooleanStrict())
        require(f.generation in 0 until Int.MAX_VALUE && f.energy in 0..100 && f.spent in 0..budget)
        require(f.accepted.matches(Regex("[01]{0,4}")) && f.accepted.length % 2 == 0)
        require(f.accepted.length <= f.spent)
        if (f.active) {
            require((f.state == State.CONTROL) == (f.accepted.length == 4))
            require(f.spent == f.accepted.length)
        }
        return f
    }

    fun inspect() = exclusive { load() }

    private fun current(owner: Device, expected: Int): Frame = load().also {
        check(!it.busy) { "Неизвестен исход начатого действия" }
        check(it.owner == owner && it.generation == expected && it.active)
    }

    /** Смена исполнителя на паузе. Переносится единственный каталог целиком. */
    fun release(owner: Device, expected: Int, next: Device) = exclusive {
        val f = current(owner, expected)
        require(next != owner && f.spent > 0)
        f.copy(owner = next, generation = expected + 1).also(::save)
    }

    suspend fun step(
        owner: Device, expected: Int, task: Task, zone: SafetyZone,
        preview: ((Transition) -> Unit)? = null, onRead: (Int) -> Unit = {},
    ): Frame = exclusive {
        val f = current(owner, expected)
        require(task.id == id && task.revision == revision && task.answers.length == 6)
        val session = NestedCourt().Session(task, budget, f.accepted, f.energy, preview, onRead)
        session.safety.zone.value = zone
        // Даже при гибели процесса после первого чтения повтор автоматически
        // невозможен. Пауза между завершёнными действиями остаётся возобновляемой.
        save(f.copy(busy = true))
        val result = session.window(task, 1)
        check(task.revision == revision)
        f.copy(generation = expected + 1, state = result, accepted = session.openAnswers,
            spent = session.reads.size, energy = session.energy.energy.value).also(::save)
    }
}
