package com.uroboros.will.forge

import com.uroboros.memory.ActionGate
import com.uroboros.memory.ActionProvenance
import com.uroboros.memory.ActionRequest
import com.uroboros.memory.ActionType
import com.uroboros.memory.GateResult
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import org.json.JSONArray
import org.json.JSONObject

/** Отпечатки двух версий. Исходники и входы остаются в своём архиве. */
internal data class LessonEdit(
    val scope: String, val run: String, val before: String, val after: String,
    val position: Int, val number: String, val ordinal: Int?,
    val pattern: String?, val fixedPattern: String?, val rejectedBy: String? = null,
) {
    fun sameRepair(other: LessonEdit): Boolean = scope == other.scope &&
        ((before == other.before && after == other.after) ||
            (pattern != null && pattern == other.pattern && fixedPattern == other.fixedPattern))

    fun json(): JSONObject = JSONObject().put("scope", scope).put("run", run)
        .put("before", before).put("after", after).put("position", position).put("number", number)
        .put("ordinal", ordinal).put("pattern", pattern).put("fixedPattern", fixedPattern)
        .put("rejectedBy", rejectedBy)

    companion object {
        private val hash = Regex("sha256:[0-9a-f]{64}")
        private val digits = Regex("[0-9]{1,10}")
        fun read(row: JSONObject): LessonEdit {
            fun digest(key: String) = row.getString(key).also { require(hash.matches(it)) }
            val shaped = row.has("pattern") || row.has("fixedPattern")
            return LessonEdit(
                digest("scope"), row.getString("run"), digest("before"), digest("after"),
                row.getInt("position").also { require(it in 0..2047) },
                row.getString("number").also { require(digits.matches(it)) },
                if (shaped) row.getInt("ordinal").also { require(it in 0..159) } else null,
                if (shaped) digest("pattern") else null,
                if (shaped) digest("fixedPattern") else null,
                if (row.has("rejectedBy")) row.getString("rejectedBy") else null,
            )
        }
    }
}

/**
 * Один активный ForgeTask, чтение и запись на IO. Два независимых лимита FIFO.
 * Повтор не меняет порядок. Отзыв вытесняет только ту же замену.
 */
internal class LessonBook private constructor(
    private val dir: File, val accepted: List<LessonEdit>, val rejected: List<LessonEdit>,
) {
    companion object {
        // Объявленные пределы телефона, без подбора по времени работы.
        const val LIMIT = 8
        const val BYTES = 16 * 1024
        const val FILE = "int-lessons-v2.json"
        const val LEGACY = "int-lesson-v1.json"

        fun read(dir: File): LessonBook {
            val file = File(dir.parentFile, FILE)
            if (!file.exists()) {
                val old = File(dir.parentFile, LEGACY)
                if (!old.exists()) return LessonBook(dir, emptyList(), emptyList())
                require(old.length() in 1L..1024L)
                val edit = LessonEdit.read(JSONObject(old.readText()))
                require(edit.rejectedBy == null)
                return LessonBook(dir, listOf(edit), emptyList())
            }
            require(file.length() in 1L..BYTES.toLong())
            val data = JSONObject(file.readText())
            require(data.getInt("schema") == 2)
            fun list(key: String, negative: Boolean): List<LessonEdit> {
                val rows = data.getJSONArray(key)
                require(rows.length() <= LIMIT)
                return List(rows.length()) {
                    LessonEdit.read(rows.getJSONObject(it)).also { edit ->
                        require((edit.rejectedBy != null) == negative)
                    }
                }
            }
            return LessonBook(dir, list("accepted", false), list("rejected", true))
        }

        // Отдельно от восьми принятых и отклонённых правок чисел.
        private const val RESEARCH_LIMIT = 14
        const val RESEARCH = "probe-lessons-v1.json"

        /** Общая с ремонтами публикация. Незавершённая запись никогда не
         * заменяет предыдущую. Проверку допуска повторяем перед переносом. */
        private fun replace(target: File, tempDir: File, bytes: ByteArray, allowed: () -> Boolean): Boolean {
            require(bytes.size in 1..BYTES)
            if (!allowed()) return false
            val temp = File.createTempFile(".lessons-", ".tmp", tempDir)
            try {
                FileOutputStream(temp).use { it.write(bytes); it.fd.sync() }
                if (!allowed()) return false
                Files.move(temp.toPath(), target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                return true
            } finally {
                temp.delete()
            }
        }

        // Для Кузницы хранится последовательность попаданий и отказов.
        // В отличие от правки числа у неё нет исходника, номера заказа
        // или места замены. Обе части опыта попадают на диск вместе.
        private fun encode(revision: String, records: Map<String, ProbeResearch.Trace>): ByteArray {
            require(records.size in 1..RESEARCH_LIMIT)
            val rows = JSONArray()
            records.toSortedMap().forEach { (key, value) ->
                rows.put(JSONArray().put(key).put(value.bits).put(value.stop.name))
            }
            val body = JSONArray().put(1).put(revision).put(rows).toString()
            return JSONObject().put("body", body).put("hash", ForgeIntake.checklistRef(body))
                .toString().toByteArray()
        }

        private fun readResearch(path: File, revision: String): Map<String, ProbeResearch.Trace> {
            if (Files.notExists(path.toPath(), LinkOption.NOFOLLOW_LINKS)) return emptyMap()
            require(Files.isRegularFile(path.toPath(), LinkOption.NOFOLLOW_LINKS))
            require(path.length() in 1L..BYTES.toLong())
            val data = JSONObject(path.readText())
            val body = data.getString("body")
            require(data.getString("hash") == ForgeIntake.checklistRef(body))
            val parts = JSONArray(body)
            require(parts.length() == 3 && parts.getInt(0) == 1)
            val origin = parts.getString(1)
            require(origin.matches(Regex("[a-f0-9]{40}")))
            val rows = parts.getJSONArray(2)
            require(rows.length() in 1..RESEARCH_LIMIT)
            val records = mutableMapOf<String, ProbeResearch.Trace>()
            for (i in 0 until rows.length()) {
                val row = rows.getJSONArray(i)
                val key = row.getString(0)
                require(row.length() == 3 && key.matches(Regex("sha256:[a-f0-9]{64}")) && key !in records)
                records[key] = ProbeResearch.Trace(row.getString(1), ProbeResearch.Stop.valueOf(row.getString(2)))
            }
            return if (origin == revision) records else emptyMap()
        }

        /** Только в личном каталоге приложения, на IO. Повреждение не
         * затираем. На каждом старте проверяем выигрыш на отдельных примерах.
         * Содержимое файла не даёт разрешения на действие. */
        @Synchronized fun research(
            directory: File, revision: String, allowed: () -> Boolean,
        ): SequenceReview.Library? {
            if (!allowed()) return null
            return try {
                require(revision.matches(Regex("[a-f0-9]{40}")))
                val root = directory.toPath().toAbsolutePath().normalize()
                val parent = generateSequence(root) { it.parent }.first { Files.exists(it, LinkOption.NOFOLLOW_LINKS) }
                require(Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS) && parent.toRealPath() == parent)
                val file = root.resolve(RESEARCH).toFile()
                val prior = readResearch(file, revision)
                val note = if (prior.isEmpty()) "\nУчебный опыт сохранён." else "\nУчебный опыт восстановлен."
                val current = SequenceReview.Library(prior, note)
                val next = current.snapshot(allowed) ?: return null
                if (prior.isNotEmpty()) require(prior.keys.containsAll(next.keys))
                if (prior != next) {
                    fun mayWrite() = allowed() && ActionGate.evaluate(ActionRequest(ActionType.FILE_WRITE,
                        "ForgeResearch", provenance = ActionProvenance.CODE,
                        crossesDeviceBoundary = false, isReversible = true)).result == GateResult.ALLOW
                    if (!mayWrite()) return null
                    Files.createDirectories(root)
                    require(root.toRealPath() == root)
                    if (!replace(file, root.toFile(), encode(revision, next), ::mayWrite)) return null
                }
                current.takeIf { allowed() }
            } catch (_: Exception) {
                if (allowed()) SequenceReview.Library(note =
                    "\nНе удалось проверить или записать библиотеку. Опыт только в этом сеансе.") else null
            }
        }
    }

    fun blocked(edit: LessonEdit) = rejected.any { it.sameRepair(edit) }

    /** Первая запись переносит старый урок. Повреждённую книгу не заменяем пустой. */
    fun publish(edit: LessonEdit) {
        val keep = accepted.filterNot { it.sameRepair(edit) }
        val positive = if (edit.rejectedBy == null) {
            require(!blocked(edit))
            (keep + edit).takeLast(LIMIT)
        } else keep
        val negative = if (edit.rejectedBy != null)
            (rejected.filterNot { it.sameRepair(edit) } + edit).takeLast(LIMIT) else rejected
        val bytes = JSONObject().put("schema", 2)
            .put("accepted", JSONArray(positive.map { it.json() }))
            .put("rejected", JSONArray(negative.map { it.json() })).toString().toByteArray()
        replace(File(dir.parentFile, FILE), dir, bytes) { true }
        File(dir.parentFile, LEGACY).delete()
    }
}
