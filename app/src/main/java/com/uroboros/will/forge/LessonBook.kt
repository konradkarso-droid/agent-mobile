package com.uroboros.will.forge

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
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
        require(bytes.size <= BYTES)
        val temp = File(dir, ".lessons.tmp")
        try {
            FileOutputStream(temp).use { it.write(bytes); it.fd.sync() }
            Files.move(temp.toPath(), File(dir.parentFile, FILE).toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            File(dir.parentFile, LEGACY).delete()
        } finally {
            temp.delete()
        }
    }
}
