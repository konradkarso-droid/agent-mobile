package com.uroboros.will.forge

import com.uroboros.will.CompileResult
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Один писатель на уникальный каталог. Вызывать на IO. Публикуем запись после
 * sync и переименования в том же каталоге. При обрыве отсутствие следующей
 * записи означает неизвестный исход. Возобновлять исполнение из архива нельзя.
 * Это локальные свидетельства, без аттестации и гарантии сохранности при
 * отказе носителя. Очистка и авторизация следующего запуска остаются снаружи.
 */
internal class ForgeArchive private constructor(val dir: File) {
    private var count = 0

    companion object {
        private val runName = Regex("""[0-9]+-[a-f0-9-]{36}""")

        fun begin(files: File, input: ForgeAdmission.Input): ForgeArchive {
            val record = input.intake
            val order = File(files, ForgeLayout.dir(record.orderId))
            check(order.isDirectory || order.mkdirs()) { "Не удалось создать каталог заказа" }
            val run = File(order, "${System.currentTimeMillis()}-${UUID.randomUUID()}")
            check(run.mkdir()) { "Не удалось создать архив прогона" }
            return ForgeArchive(run).apply {
                write("order.md", input.designMd)
                input.task?.let { write("task.txt", it) }
                if (ForgeRun.LocalOrder.from(record.orderId) != null) write("template.kt", input.initialDraft)
                write("run.json", JSONObject()
                    .put("schema", 1).put("orderId", record.orderId).put("revision", record.orderSha)
                    .put("runId", run.name).put("source", input.source).put("origin", record.draftOrigin.name)
                    .put("checklist", record.checklistRef).put("plan", JSONArray(input.plan))
                    .put("pending", JSONArray(input.pending))
                    .apply {
                        if (input.dependencies.isNotEmpty()) put("dependencies", JSONArray(input.dependencies.map {
                            JSONObject().put("path", it.path).put("hash", ForgeIntake.checklistRef(it.text))
                        }))
                    }.toString())
            }
        }

        fun history(files: File): List<ForgeArchive> {
            val root = File(files, ForgeLayout.ROOT)
            if (!root.exists()) return emptyList()
            return checkNotNull(root.listFiles()).filter { it.isDirectory && ForgeLayout.validOrderId(it.name) }
                .flatMap { checkNotNull(it.listFiles()).asList() }
                .filter { it.isDirectory && runName.matches(it.name) }
                .sortedByDescending { it.name.substringBefore('-').toLongOrNull() }
                .map(::ForgeArchive)
        }
    }

    private fun write(name: String, text: String) {
        val dest = File(dir, name)
        val temp = File(dir, ".$name.tmp")
        check(!dest.exists() && temp.createNewFile()) { "Запись $name уже существует" }
        FileOutputStream(temp).use { it.write(text.toByteArray()); it.fd.sync() }
        check(temp.renameTo(dest)) { "Не удалось завершить запись $name" }
    }

    fun before(draft: String): Int {
        check(count < ForgeRepair.MAX_ATTEMPTS)
        val n = ++count
        write("draft-$n.kt", draft)
        return n
    }

    fun observe(input: ForgeAdmission.Input, draft: String, capture: CodePrototype.Draft) {
        check(count == 2)
        val row = try { PrototypeBook.snapshot(dir, input, draft, capture) }
            catch (_: LinkageError) { JSONObject().put("skip", "парсер не загружен") }
            catch (_: Exception) { JSONObject().put("skip", "эталон недоступен") }
        write(PrototypeBook.FILE, row.toString())
    }

    fun after(n: Int, result: CompileResult) {
        check(n == count && n > 0)
        val row = JSONObject().put("attempt", n)
        fun record(kind: String, raw: String?, clipped: Boolean, exit: Int?) {
            if (raw != null) write("stderr-$n.log", raw)
            row.put("outcome", kind).put("hasStderr", raw != null)
                .put("clipped", clipped).put("exitCode", exit ?: JSONObject.NULL)
        }
        when (result) {
            is CompileResult.Success -> record("SUCCEEDED", result.rawStderr, result.clipped, 0)
            is CompileResult.CompileFailure -> {
                val kind = if (ForgeRepair.parseErrors(result.stderr).isEmpty()) "UNRECOGNIZED" else "FAILED"
                record(kind, result.rawStderr, result.clipped, result.exitCode)
            }
            is CompileResult.Unavailable -> record("UNAVAILABLE", result.rawStderr, result.clipped, result.exitCode)
            is CompileResult.Denied -> record("DENIED", null, false, null)
        }
        write("result-$n.json", row.toString())
    }

    /** Записывается последним. Неизвестная диагностика второго кандидата
     * не превращает его в последний испытанный текст. */
    fun finish(report: ForgeRun.ForgeReport?, state: String) {
        val row = JSONObject().put("state", state).put("attempts", count)
            .put("compiled", report?.compiled == true).put("behavior", JSONObject.NULL)
        if (report != null) {
            row.put("stop", report.stop?.name ?: JSONObject.NULL).put("compilation", report.compilation.name)
                .put("reason", report.stopReason).put("refused", JSONArray(report.refused))
                .put("samples", JSONArray(report.samples))
                .put("learning", report.learning).put("diagnosticLog", report.diagnosticLog)
                .put("errors", JSONArray(report.errors.map {
                    JSONObject().put("file", it.file).put("line", it.line).put("col", it.col).put("message", it.message)
                }))
            if (report.exampleCount > 0) {
                row.put("expressionType", report.expressionType)
                if (report.stringRepair) row.put("stringRepair", true)
                row.put("expressionCases", report.exampleCount)
                row.put("expressionMatches", report.exampleMatches ?: JSONObject.NULL)
            }
            if (report.controlCount > 0) {
                row.put("controlCases", report.controlCount)
                row.put("controlMatches", report.controlMatches ?: JSONObject.NULL)
                row.put("lessonApplied", report.lessonApplied)
            }
            if (report.draftTested && state == "FINISHED") {
                val last = lastTested()
                check(last > 0 && File(dir, "draft-$last.kt").readText() == report.draft) {
                    "Текст отчёта расходится с испытанной попыткой"
                }
                write("final.kt", report.draft)
                row.put("lastTested", last).put("finalHash", ForgeIntake.checklistRef(report.draft))
            }
        }
        write("report.json", row.toString())
    }

    private fun json(name: String) = JSONObject(File(dir, name).readText())
    private fun drafts() = (1..ForgeRepair.MAX_ATTEMPTS).filter { File(dir, "draft-$it.kt").isFile }
    private fun outcome(n: Int) = if (File(dir, "result-$n.json").isFile)
        json("result-$n.json").getString("outcome") else "UNKNOWN"
    private fun lastTested() = ForgeLayout.resumeAttempt(drafts().filter { outcome(it) in setOf("SUCCEEDED", "FAILED") })

    fun describe(): String = buildString {
        val meta = json("run.json")
        appendLine("${meta.getString("orderId")} · ${meta.getString("revision").take(12)}")
        if (meta.getString("orderId") == ForgeAdmission.TASK_ORDER) {
            appendLine("Построение по задаче · ревизия относится к правилам")
            val task = File(dir, "task.txt")
            appendLine(if (task.isFile) task.readText() else "Потерян текст задачи")
        }
        if (meta.optString("origin") == ForgeIntake.Origin.LOCAL_FILE.name) {
            appendLine("Личный файл · ревизия относится к правилам заказа")
        }
        meta.optJSONArray("dependencies")?.let { deps ->
            for (i in 0 until deps.length()) appendLine("dep-" + (i + 1) + " · " + deps.getJSONObject(i).getString("path"))
        }
        for (n in drafts()) {
            append("Попытка $n · ${outcome(n)}")
            if (File(dir, "result-$n.json").isFile) {
                val result = json("result-$n.json")
                if (result.getBoolean("hasStderr") && !File(dir, "stderr-$n.log").isFile) append(" · потерян stderr")
                if (result.getBoolean("clipped")) append(" · stderr усечён")
            }
            appendLine()
        }
        if (!File(dir, "report.json").isFile) {
            appendLine("Нет итогового отчёта. Прогон не завершён или запись оборвалась.")
        } else {
            val row = json("report.json")
            appendLine(row.getString("state") + if (row.isNull("stop")) "" else " · " + row.getString("stop"))
            if ((row.optString("stop") == "REPAIR_STOPPED" || meta.getString("orderId") == ForgeAdmission.TASK_ORDER) && !row.isNull("reason"))
                appendLine(row.getString("reason"))
            if (row.has("controlCases") && !row.isNull("learning")) appendLine(row.getString("learning"))
            row.optJSONArray("samples")?.let { samples ->
                for (i in 0 until samples.length()) appendLine("Проверка · " + samples.getString(i))
            }
        }
        if (2 in drafts() && meta.getString("orderId") != ForgeAdmission.TASK_ORDER) appendLine(PrototypeBook.describe(dir))
        append("Последняя испытанная попытка: " + (lastTested().takeIf { it > 0 }?.toString() ?: "нет"))
    }

    fun canExport(): Boolean {
        if (!File(dir, "report.json").isFile || !File(dir, "final.kt").isFile) return false
        val row = json("report.json")
        return row.getString("state") == "FINISHED" && row.optInt("lastTested") > 0
    }

    /** Только явная выдача. Не экспортировать целиком каталог или локальный JSON:
     * stderr, пути Termux, тексты ошибок и история остаются на устройстве. */
    fun exportZip(): ByteArray {
        val meta = json("run.json")
        val row = json("report.json")
        check(row.getString("state") == "FINISHED") { "Нет завершённого прогона" }
        val n = row.optInt("lastTested")
        check(n > 0 && n == lastTested()) { "Нет подтверждённого черновика" }
        val code = File(dir, "final.kt").readText()
        check(code == File(dir, "draft-$n.kt").readText() &&
            ForgeIntake.checklistRef(code) == row.getString("finalHash")) { "Черновик повреждён" }
        val receipt = JSONObject()
        for (key in listOf("schema", "orderId", "revision", "runId", "source", "origin", "checklist", "pending"))
            receipt.put(key, meta.get(key))
        for (key in listOf("state", "attempts", "compiled", "behavior", "stop", "compilation", "lastTested", "finalHash"))
            receipt.put(key, row.get(key))
        if (row.has("expressionCases")) {
            receipt.put("expressionType", row.optString("expressionType", "Int"))
            receipt.put("expressionCases", row.getInt("expressionCases"))
            receipt.put("expressionMatches", row.get("expressionMatches"))
        }
        if (row.has("controlCases")) {
            receipt.put("controlCases", row.getInt("controlCases"))
            receipt.put("controlMatches", row.get("controlMatches"))
        }
        meta.optJSONArray("dependencies")?.let { deps ->
            val paths = JSONArray()
            for (i in 0 until deps.length()) {
                val dep = deps.getJSONObject(i)
                paths.put(JSONObject().put("path", dep.getString("path")).put("hash", dep.getString("hash")))
            }
            receipt.put("dependencies", paths)
        }
        val order = ForgeRun.LocalOrder.from(meta.getString("orderId"))
        val origin = when {
            order != null -> {
                val template = File(dir, "template.kt").readText()
                val local = order.prepare(template)
                check(n == 1 && local?.draft == code) { "Не подтверждено происхождение локальной правки" }
                "CORE"
            }
            n == 1 -> meta.getString("origin")
            row.optBoolean("stringRepair") -> {
                val task = File(dir, "task.txt").readText()
                val spec = TaskExamples.parse(task) as? StringExamples.Spec
                val first = File(dir, "draft-1.kt").readText()
                check(n == 2 && spec != null && StringExamples.repair(first, spec.examples) == code) {
                    "Не подтверждено происхождение строковой правки"
                }
                "CORE"
            }
            row.optBoolean("lessonApplied") -> "LESSON"
            else -> "MODEL"
        }
        if (origin == ForgeIntake.Origin.LOCAL_FILE.name || meta.getString("orderId") == ForgeAdmission.TASK_ORDER)
            receipt.put("revisionScope", "ORDER_ONLY")
        receipt.put("finalOrigin", origin)
        receipt.put("finalOutcome", outcome(n))
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            for ((name, value) in listOf("report.json" to receipt.toString(), "final.kt" to code)) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(value.toByteArray())
                zip.closeEntry()
            }
        }
        return bytes.toByteArray()
    }
}
