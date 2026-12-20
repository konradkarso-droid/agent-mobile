package com.uroboros.will.forge

import com.uroboros.initiative.ForgeInitiative
import com.uroboros.initiative.ForgeInitiative.Result
import org.json.JSONObject
import java.io.File

/**
 * Локальная доска. Один указатель на незавершённый прогон, один показ на шаг.
 * Сами результаты остаются в архиве владельца. Закрытые прогоны, ленту и
 * данные Telegram при поиске следующего шага не читаем. Вызывать на IO.
 */
internal object ForgeBoard {
    data class Card(val dir: File, val stamp: String, val step: ForgeInitiative.Step) {
        val label get() = "${dir.parentFile?.name} · ${dir.name.takeLast(6)}"
        val line get() = "$label · ${step.title}"
        fun archive(): ForgeArchive {
            val order = requireNotNull(dir.parentFile)
            val root = requireNotNull(order.parentFile)
            return ForgeArchive.open(requireNotNull(root.parentFile), order.name, dir.name).also {
                require(it.dir == dir)
            }
        }
        val shown get() = File(dir, "shown-${step.id}")
    }
    data class Board(val cards: List<Card>, val damaged: Int) {
        val status get() = "Кузница · открытых проверок ${cards.size}" +
            if (damaged > 0) " · не прочитано $damaged" else ""
    }

    private fun index(files: File) = File(files, "${ForgeLayout.ROOT}/.checks")
    private fun pointer(dir: File): File {
        val order = requireNotNull(dir.parentFile)
        return File(order.parentFile, ".checks/${dir.name}@${order.name}")
    }
    private fun receipt(step: String) = "owner-$step.json"
    private fun digest(text: String) = ForgeIntake.checklistRef(text)
    private data class Snapshot(val card: Card?, val results: List<Result>)

    /** Публикуем только после записи итогового отчёта. Старые архивы не будят агента. */
    @Synchronized fun publish(entry: ForgeArchive) {
        val dir = entry.dir
        val mark = pointer(dir)
        if (mark.exists() || File(dir, "board.sha256").exists() || !entry.canExport()) return
        val card = read(entry, publishing = true).card ?: return
        check(requireNotNull(mark.parentFile).run { isDirectory || mkdirs() })
        entry.write("board.sha256", card.stamp)
        check(mark.createNewFile()) { "Не удалось поставить проверку на доску" }
    }

    private fun read(entry: ForgeArchive, publishing: Boolean = false): Snapshot {
        val dir = entry.dir
        val run = File(dir, "run.json").readText()
        val report = File(dir, "report.json").readText()
        val order = File(dir, "order.md").readText()
        val signature = digest(listOf(run, report, order).joinToString { digest(it) })
        if (!publishing) require(File(dir, "board.sha256").readText() == signature) { "Архив изменился" }
        val meta = JSONObject(run)
        require(meta.getString("orderId") == dir.parentFile?.name && meta.getString("runId") == dir.name)
        val row = JSONObject(report)
        require(row.getString("state") == "FINISHED" && row.getBoolean("compiled") &&
            row.isNull("stop") && row.getInt("lastTested") > 0)
        require(row.getString("finalHash") == digest(File(dir, "final.kt").readText()))
        val pending = meta.getJSONArray("pending")
        val steps = (0 until pending.length()).map { pending.getString(it) }
        val stages = ForgeGates.stages(order)
        require(stages.refused.isEmpty() && stages.pending == steps)
        val results = requireNotNull(ChecklistGraph.design(ChecklistGraph.parse(order)))
            .filter { it in steps }.mapNotNull { id ->
                val file = File(dir, receipt(id))
                if (!file.isFile) return@mapNotNull null
                val result = JSONObject(file.readText())
                require(result.getString("run") == dir.name && result.getString("step") == id &&
                    result.getString("stamp") == signature)
                Result(id, result.getBoolean("passed"), result.getString("observation"))
            }
        val test = meta.optJSONObject("linked")?.optJSONArray("suggestedTests")?.optString(0)
            ?.substringAfterLast('/')?.takeIf { it.endsWith("Test.kt") }
        val step = ForgeInitiative.next(order, steps, results, test)
        return Snapshot(step?.let { Card(dir, signature, it) }, results)
    }

    @Synchronized fun load(files: File): Board {
        val marks = index(files)
        if (!marks.exists()) return Board(emptyList(), 0)
        var damaged = 0
        val cards = checkNotNull(marks.listFiles()).sortedByDescending { it.name }.mapNotNull { file ->
            try {
                val entry = ForgeArchive.open(files, file.name.substringAfter('@'), file.name.substringBefore('@'))
                require(pointer(entry.dir) == file)
                read(entry).card
            } catch (_: Exception) { damaged++; null }
        }
        return Board(cards, damaged)
    }

    @Synchronized fun claim(card: Card): Boolean {
        if (!pointer(card.dir).isFile || card.shown.exists()) return false
        val entry = card.archive()
        return read(entry).card == card && entry.canExport() && card.shown.createNewFile()
    }

    @Synchronized fun record(card: Card, passed: Boolean, note: String) {
        val text = note.trim()
        require(text.length in 1..240 && text.none { it.isISOControl() }) { "Укажите результат одной строкой до 240 знаков" }
        val entry = card.archive()
        check(pointer(card.dir).isFile && read(entry).card == card && entry.canExport()) { "Шаг уже закрыт или изменился" }
        entry.write(receipt(card.step.id), JSONObject().put("run", card.dir.name).put("step", card.step.id)
            .put("stamp", card.stamp).put("passed", passed).put("observation", text).toString())
        if (read(entry).card == null) pointer(card.dir).delete()
    }

    @Synchronized fun describe(entry: ForgeArchive): String? {
        val dir = entry.dir
        if (!File(dir, "board.sha256").exists()) return null
        return try {
            val (next, results) = read(entry)
            val lines = results.map { r ->
                "Владелец · ${r.step} · " + (if (r.passed) "прошло" else "ошибка") + " · ${r.observation}"
            }
            (lines + listOfNotNull(next?.let { "На доске · ${it.step.title}" })).joinToString("\n")
        } catch (_: Exception) { "Не удалось сверить записи проверок" }
    }
}
