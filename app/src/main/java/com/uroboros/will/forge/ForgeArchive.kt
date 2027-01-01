package com.uroboros.will.forge

import com.uroboros.initiative.ForgeInitiative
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
    private var moduleHash: String? = null
    private var forecastHash: String? = null
    private data class PairProbe(val scope: String, val shape: String?, val bothRefuted: Boolean)
    private var pendingPair: PairProbe? = null
    private var pendingHit: ProbeOrder.Hit? = null

    /** Восстанавливаем очередь только из кратких показаний в локальном
     * отчёте. Код, тексты задач и контрольные пары для этого не читаем. */
    class ProbeHistory {
        @Volatile var order = ProbeOrder()
            private set

        @Synchronized fun refresh(files: File, allowed: () -> Boolean) {
            if (!allowed()) return
            val root = File(files, ForgeLayout.dir(ForgeAdmission.REPAIR_ORDER))
            val recent = root.listFiles().orEmpty().filter { it.isDirectory && runName.matches(it.name) }
                .sortedByDescending { it.name }.take(ProbeOrder.HISTORY)
            val hits = mutableListOf<ProbeOrder.Hit>()
            val pairs = mutableMapOf<String, Boolean>()
            val shapes = mutableMapOf<String, MutableSet<Boolean>>()
            for (dir in recent) {
                if (!allowed()) return
                try {
                    val file = File(dir, "report.json")
                    if (file.length() !in 1L..32768L) continue
                    val row = JSONObject(file.readText())
                    row.optJSONObject("pairProbe")?.let { pair ->
                        val scope = pair.optString("scope")
                        val bothRefuted = pair.opt("bothRefuted") as? Boolean
                        if (pair.optString("run") == dir.name && bothRefuted != null &&
                            pairScope.matches(scope) && successfulRepair(row, minimum = 2)) {
                            // Более свежая проверка может отменить старый совет.
                            if (pairs.putIfAbsent(scope, bothRefuted) == null) {
                                val shape = pair.opt("shape") as? String
                                if (shape != null && pairScope.matches(shape))
                                    shapes.getOrPut(shape) { mutableSetOf() }.add(bothRefuted)
                            }
                        }
                    }
                    val hit = row.optJSONObject("probe") ?: continue
                    if (!successfulRepair(row) || hit.getString("run") != dir.name) continue
                    val scope = CodePrototype.ProbeKey(hit.getString("scope"),
                        hit.optString("fragment").takeIf { it.isNotBlank() })
                    hits += ProbeOrder.Hit(scope, hit.getInt("winner"), hit.getInt("missed"))
                } catch (_: Exception) {
                    // Пропуск одного повреждённого отчёта не блокирует ремонт.
                }
            }
            if (allowed()) order = ProbeOrder(hits, pairs, shapes)
        }
    }

    companion object {
        const val FORECAST = "forecast-2.json"
        private val runName = Regex("""[0-9]+-[a-f0-9-]{36}""")

        private val pairScope = Regex("sha256:[a-f0-9]{64}")

        private fun successfulRepair(row: JSONObject, minimum: Int = 3) =
            row.optString("state") == "FINISHED" && row.has("stop") && row.isNull("stop") &&
                row.optInt("attempts") == 2 && row.optInt("lastTested") == 2 && row.optBoolean("compiled") &&
                row.optString("compilation") == "SUCCEEDED" && row.optString("buildForecast") == "MATCH" &&
                row.optString("controlForecast") == "MATCH" && row.optInt("expressionCases") >= minimum &&
                row.optInt("expressionCases") == row.optInt("expressionMatches") && row.optInt("controlCases") > 0 &&
                row.optInt("controlCases") == row.optInt("controlMatches")

        fun begin(files: File, input: ForgeAdmission.Input): ForgeArchive {
            val record = input.intake
            val refs = input.participants.takeIf { it.isNotEmpty() }?.let(FragmentBook::snapshot)
            if (refs != null) {
                try {
                    FragmentBook.restore(files, requireNotNull(record.orderSha), refs)
                } catch (e: Exception) {
                    throw IllegalArgumentException("Изменился архив фрагментов. Повторите подбор.", e)
                }
            }
            val order = File(files, ForgeLayout.dir(record.orderId))
            check(order.isDirectory || order.mkdirs()) { "Не удалось создать каталог заказа" }
            val run = File(order, "${System.currentTimeMillis()}-${UUID.randomUUID()}")
            check(run.mkdir()) { "Не удалось создать архив прогона" }
            return ForgeArchive(run).apply {
                pendingPair = input.stageRepair?.let { patch ->
                    patch.pairScope?.let { scope -> PairProbe(scope, patch.pairShape, requireNotNull(patch.boards).bothRefuted) }
                }
                pendingHit = input.question?.takeIf { it.confirmed(input) }?.hit
                write("order.md", input.designMd)
                input.task?.let { write("task.txt", it) }
                if (ForgeRun.LocalOrder.from(record.orderId) != null) write("template.kt", input.initialDraft)
                write("run.json", JSONObject()
                    .put("schema", 1).put("orderId", record.orderId).put("revision", record.orderSha)
                    .put("runId", run.name).put("source", input.source)
                    .put("origin", if (input.localFirst) "CORE" else record.draftOrigin.name)
                    .put("checklist", record.checklistRef).put("plan", JSONArray(input.plan))
                    .put("pending", JSONArray(input.pending))
                    .apply {
                        if (refs != null) put("fragments", refs)
                        input.stages?.let { put("stages", it.count) }
                        input.module?.let { module ->
                            for ((i, part) in module.dependencies.withIndex()) write("module-$i.kt", part)
                            put("module", manifest(module))
                        }
                        if (input.localFirst) put("taskHash", ForgeIntake.checklistRef(requireNotNull(input.task)))
                        if (record.orderId == ForgeAdmission.REPAIR_ORDER) {
                            val patch = input.stageRepair
                            if (patch != null) {
                                put("stageRepair", true)
                                if (patch.boards != null) put("jointRepair", true)
                                if (patch.plan is FunctionGraph) put("forkChanges", patch.changes.size)
                                if (patch.chain != null) put("chainChanges", patch.changes.size)
                            } else if (input.searchRepair) {
                                put("searchRepair", true)
                                if (input.spec is IntExamples.Spec) put("counterexampleRelay", true)
                            }
                            put("originalHash", ForgeIntake.checklistRef(input.initialDraft))
                            put("taskHash", ForgeIntake.checklistRef(requireNotNull(input.task)))
                        }
                        input.linked?.let { plan ->
                            val sources = listOf(ForgeAdmission.Dependency(input.source, input.initialDraft)) + input.dependencies
                            val members = JSONArray()
                            for ((i, file) in plan.files.withIndex()) {
                                val original = sources[i]
                                check(original.path == file.path)
                                if (i > 0) write("linked-$i.kt", file.text)
                                members.put(JSONObject().put("path", file.path)
                                    .put("before", ForgeIntake.checklistRef(original.text))
                                    .put("after", ForgeIntake.checklistRef(file.text)))
                            }
                            val changes = plan.changes()
                            write("changes.txt", changes)
                            put("linked", JSONObject().put("files", members)
                                .put("revision", plan.revision).put("rename", plan.rule)
                                .put("changesHash", ForgeIntake.checklistRef(changes))
                                .put("suggestedTests", JSONArray(plan.tests)).put("limited", plan.limited)
                                .put("testsRun", false))
                        }
                        if (input.compileDependencies.isNotEmpty()) put("dependencies", JSONArray(input.compileDependencies.map {
                            JSONObject().put("path", it.path).put("hash", ForgeIntake.checklistRef(it.text))
                        }))
                    }.toString())
            }
        }

        fun open(files: File, order: String, run: String): ForgeArchive {
            require(runName.matches(run))
            return ForgeArchive(File(File(files, ForgeLayout.dir(order)), run))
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

    internal fun write(name: String, text: String) {
        val dest = File(dir, name)
        val temp = File(dir, ".$name.tmp")
        check(!dest.exists() && temp.createNewFile()) { "Запись $name уже существует" }
        FileOutputStream(temp).use { it.write(text.toByteArray()); it.fd.sync() }
        check(temp.renameTo(dest)) { "Не удалось завершить запись $name" }
    }

    private fun manifest(module: KotlinModule) = JSONArray(module.files.map { (name, code) ->
        JSONObject().put("path", name).put("hash", ForgeIntake.checklistRef(code))
    })

    // Порядок файлов совпадает с порядком аргументов kotlinc. Привязка
    // к попытке исключает подстановку квитанции от другого прогона.
    private fun fingerprint(module: KotlinModule) = ForgeIntake.checklistRef(
        dir.name + module.files.joinToString { (name, code) -> name + "=" + ForgeIntake.checklistRef(code) }
    )

    fun before(draft: String, module: KotlinModule? = null): Int {
        if (module != null) {
            check(count == 0 && draft == module.code)
            moduleHash = fingerprint(module)
        }
        check(count < ForgeRepair.MAX_ATTEMPTS)
        val n = ++count
        write("draft-$n.kt", draft)
        return n
    }

    fun observe(input: ForgeAdmission.Input, draft: String, capture: CodePrototype.Draft): Boolean? {
        check(count == 2)
        val row = try { PrototypeBook.snapshot(dir, input, draft, capture) }
            catch (_: LinkageError) { JSONObject().put("skip", "парсер не загружен") }
            catch (_: Exception) { JSONObject().put("skip", "эталон недоступен") }
        write(PrototypeBook.FILE, row.toString())
        if (!row.optBoolean("sameShape") || !row.optBoolean("sameLexical")) return null
        return row.getBoolean("previousCompiled")
    }

    /** Записывается до вызова компилятора. Ни входов, ни текста заказа, ни вектора. */
    fun forecast(draft: String, prediction: RepairMirror) {
        check((count == 2 || count == 1 && prediction.basis in setOf(RepairMirror.Basis.FRAGMENTS, RepairMirror.Basis.STAGES)) &&
            !File(dir, "result-$count.json").exists())
        val data = JSONObject().put("attempt", count).put("run", dir.name).put("draft", ForgeIntake.checklistRef(draft))
            .put("basis", prediction.basis.name).put("build", prediction.build ?: JSONObject.NULL)
            .put("control", prediction.control ?: JSONObject.NULL).toString()
        write("forecast-$count.json", data)
        forecastHash = ForgeIntake.checklistRef(data)
    }

    // Читаем именно записанное ожидание. Если в отчёте остался первый
    // испытанный текст, его зелёные проверки нельзя присваивать второму.
    private fun review(row: JSONObject): RepairMirror.Review? = try {
        val attempt = row.optInt("forecastAttempt", 2)
        require(attempt in 1..2)
        val file = File(dir, "forecast-$attempt.json")
        require(file.length() in 1..1024)
        val data = file.readText()
        require(row.getString("forecastHash") == ForgeIntake.checklistRef(data))
        val prior = JSONObject(data)
        require(prior.optInt("attempt", 2) == attempt)
        val draft = File(dir, "draft-$attempt.kt")
        require(prior.getString("run") == dir.name && draft.length() in 1..ForgeRun.MAX_DRAFT_BYTES.toLong())
        require(prior.getString("draft") == ForgeIntake.checklistRef(draft.readText()))
        fun expected(key: String) = if (prior.get(key) == JSONObject.NULL) null else prior.getBoolean(key)
        val mirror = RepairMirror(RepairMirror.Basis.valueOf(prior.getString("basis")),
            expected("build"), expected("control"))
        val tested = row.getString("state") == "FINISHED" && row.optInt("lastTested") == attempt
        val compiled = if (tested) {
            require(row.getString("finalHash") == prior.getString("draft"))
            val result = outcome(attempt)
            require(result in setOf("SUCCEEDED", "FAILED") && result == row.getString("compilation"))
            require(row.getBoolean("compiled") == (result == "SUCCEEDED"))
            result == "SUCCEEDED"
        } else null
        val passed = if (compiled == true && !row.isNull("controlMatches"))
            row.getInt("controlMatches") == row.getInt("controlCases") else null
        mirror.compare(compiled, passed)
    } catch (_: Exception) {
        null
    }

    private fun mirrorText(row: JSONObject): String {
        val review = review(row)
        return if (review != null && row.optString("buildForecast") == review.build.verdict &&
            row.optString("controlForecast") == review.control.verdict) review.describe()
        else "Зеркало ремонта · запись повреждена, нет сверки"
    }

    fun after(n: Int, result: CompileResult) {
        check(n == count && n > 0)
        val row = JSONObject().put("attempt", n)
        moduleHash?.let { row.put("moduleHash", it) }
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
    fun finish(report: ForgeRun.ForgeReport?, state: String): String? {
        val row = JSONObject().put("state", state).put("attempts", count)
            .put("compiled", report?.compiled == true).put("behavior", JSONObject.NULL)
        moduleHash?.let { row.put("moduleHash", it) }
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
                report.searchComparisons?.let { row.put("searchComparisons", it) }
                if (report.stringRepair) row.put("stringRepair", true)
                if (report.repairCuts > 0) row.put("repairCuts", report.repairCuts)
                if (report.explicitRepair) row.put("explicitRepair", true)
                if (report.repairChecks > 0) {
                    row.put("repairChecks", report.repairChecks).put("handoffs", report.handoffs)
                }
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
        val summary = forecastHash?.let {
            row.put("forecastHash", it).put("forecastAttempt", count)
            val checked = review(row)
            row.put("buildForecast", checked?.build?.verdict ?: "INVALID")
            row.put("controlForecast", checked?.control?.verdict ?: "INVALID")
            checked?.describe() ?: "Зеркало ремонта · запись повреждена, нет сверки"
        }
        pendingPair?.takeIf { successfulRepair(row, minimum = 2) }?.let { pair ->
            row.put("pairProbe", JSONObject().put("run", dir.name).put("scope", pair.scope)
                .put("shape", pair.shape).put("bothRefuted", pair.bothRefuted))
        }
        pendingHit?.takeIf { successfulRepair(row) }?.let {
            row.put("probe", JSONObject().put("run", dir.name).put("scope", it.scope.plan)
                .put("fragment", it.scope.fragment)
                .put("winner", it.winner).put("missed", it.missed))
        }
        write("report.json", row.toString())
        return summary
    }

    private fun json(name: String) = JSONObject(File(dir, name).readText())
    private fun drafts() = (1..ForgeRepair.MAX_ATTEMPTS).filter { File(dir, "draft-$it.kt").isFile }
    private fun outcome(n: Int) = if (File(dir, "result-$n.json").isFile)
        json("result-$n.json").getString("outcome") else "UNKNOWN"
    private fun lastTested() = ForgeLayout.resumeAttempt(drafts().filter { outcome(it) in setOf("SUCCEEDED", "FAILED") })

    val isLinked get() = dir.parentFile?.name == LinkedChange.ORDER

    /** Один успешный вызов для всего набора. Имена в архиве фиксированы,
     * пути проекта допускаются только внутри ZIP и после проверки. */
    private fun linkedFiles(meta: JSONObject, row: JSONObject, main: String): List<Pair<String, String>> {
        val plan = meta.getJSONObject("linked")
        val members = plan.getJSONArray("files")
        val deps = meta.getJSONArray("dependencies")
        check(meta.getString("orderId") == LinkedChange.ORDER &&
            plan.getString("revision") == meta.getString("revision") &&
            members.length() in 2..KotlinModule.MAX_FILES && members.length() == deps.length() + 1 &&
            row.getString("state") == "FINISHED" && row.isNull("stop") &&
            row.optBoolean("compiled") && row.optInt("attempts") == 1 && row.optInt("lastTested") == 1 &&
            lastTested() == 1 && outcome(1) == "SUCCEEDED") { "Комплект не прошёл совместную сборку" }
        val result = mutableListOf<Pair<String, String>>()
        for (i in 0 until members.length()) {
            val item = members.getJSONObject(i)
            val path = item.getString("path")
            val file = if (i == 0) main else File(dir, "linked-$i.kt").readText()
            val hash = ForgeIntake.checklistRef(file)
            check(ForgeAdmission.path.matches(path) && hash == item.getString("after") &&
                result.none { it.first == LinkedChange.ROOT + path }) { "Повреждён состав комплекта" }
            if (i == 0) check(path == meta.getString("source") && hash == row.getString("finalHash"))
            else {
                val dep = deps.getJSONObject(i - 1)
                check(path == dep.getString("path") && hash == dep.getString("hash"))
            }
            result += (LinkedChange.ROOT + path) to file
        }
        val changes = File(dir, "changes.txt").readText()
        check(ForgeIntake.checklistRef(changes) == plan.getString("changesHash"))
        result += "changes.txt" to changes
        return result
    }

    val isFileRepair get() = dir.parentFile?.name == ForgeAdmission.REPAIR_ORDER

    private fun fragments(meta: JSONObject): List<ForgeFragment> {
        if (!meta.has("fragments")) return emptyList()
        val files = requireNotNull(dir.parentFile?.parentFile?.parentFile)
        return FragmentBook.restore(files, meta.getString("revision"), meta.getJSONArray("fragments"))
    }

    private fun isModule(meta: JSONObject, row: JSONObject, code: String) =
        meta.has("module") || row.has("moduleHash") || File(dir, "module-0.kt").exists() ||
            (meta.optString("origin") == "CORE" && code.startsWith(KotlinModule.HEADER))

    private fun moduleFiles(meta: JSONObject, row: JSONObject, code: String): List<Pair<String, String>> {
        check(meta.getString("runId") == dir.name && !meta.has("dependencies") && !meta.has("fragments"))
        val spec = requireNotNull(compositionSpec(meta, row, code))
        // В ранних архивах с объявлениями сразу после package нет KDoc.
        // Восстанавливаем одну из двух точных форм. Произвольные комментарии не удаляем.
        check(spec is IntExamples.Spec)
        // Первые длинные цепочки всегда укладывались в три файла. Отпечаток
        // по-прежнему должен совпасть с полным набором из проверенного плана.
        val module = requireNotNull(KotlinModule.from(spec.goal,
            explain = !code.startsWith(KotlinModule.HEADER + "fun "),
            compact = meta.getJSONArray("module").length() <= 3))
        check(meta.getInt("stages") == module.count && module.code == code &&
            module.matchesOpen(spec) && module.check(code, spec, true)?.matched == spec.controlCount)
        val hash = fingerprint(module)
        val result = json("result-1.json")
        check(result.getInt("attempt") == 1 && result.getInt("exitCode") == 0 &&
            result.getString("moduleHash") == hash && row.getString("moduleHash") == hash)
        check(row.getInt("expressionCases") == spec.count && row.getInt("controlCases") == spec.controlCount)
        val saved = meta.getJSONArray("module")
        check(saved.length() == module.files.size)
        val files = module.files.mapIndexed { i, (name, expected) ->
            val part = if (i == 0) code else File(dir, "module-${i - 1}.kt").readText()
            val item = saved.getJSONObject(i)
            check(part == expected && item.getString("path") == name &&
                item.getString("hash") == ForgeIntake.checklistRef(part))
            name to part
        }
        check(dir.listFiles()?.count { it.name.startsWith("module-") && it.name.endsWith(".kt") } == files.size - 1)
        return files
    }

    private fun compositionSpec(meta: JSONObject, row: JSONObject, code: String): TaskExamples? {
        if (meta.getString("orderId") != ForgeAdmission.TASK_ORDER || meta.getString("origin") != "CORE" ||
            row.getString("state") != "FINISHED" || !row.isNull("stop") || row.optInt("lastTested") != 1 ||
            row.optInt("attempts") != 1 || row.optString("compilation") != "SUCCEEDED" ||
            outcome(1) != "SUCCEEDED" || !row.optBoolean("compiled") || code != File(dir, "draft-1.kt").readText() ||
            row.getString("finalHash") != ForgeIntake.checklistRef(code)) return null
        val task = File(dir, "task.txt").readText()
        if (meta.getString("taskHash") != ForgeIntake.checklistRef(task)) return null
        val spec = TaskExamples.parse(task) ?: return null
        return spec.takeIf { row.optInt("expressionMatches") == spec.count &&
            row.optInt("controlMatches") == spec.controlCount }
    }

    private fun verifiedComposition(meta: JSONObject, row: JSONObject, code: String): Boolean {
        val spec = compositionSpec(meta, row, code) ?: return false
        val search = ExampleSearch.from(spec, fragments = fragments(meta))
        if (meta.has("stages")) {
            val stages = FunctionPlan.from(spec, search) ?: return false
            if (stages is KotlinModule) return false
            return meta.getInt("stages") == stages.count && meta.has("fragments") == (search?.composition != null) &&
                stages.code == code && stages.matchesOpen(spec) &&
                stages.check(code, spec, true)?.matched == spec.controlCount
        }
        // Старые связки хранят одно выражение.
        return search?.composition != null && FirstDraft.create(spec, search) == code &&
            spec.check(code, true)?.matched == spec.controlCount
    }

    // Частный файл выдаётся как исправленный только после успешной второй
    // компиляции. Сохранённое совпадение примеров перепроверяем на точном тексте.
    private fun verifiedChange(meta: JSONObject, row: JSONObject, code: String): String? {
        if (meta.getString("orderId") != ForgeAdmission.REPAIR_ORDER ||
            row.getString("state") != "FINISHED" || !row.isNull("stop") ||
            !row.optBoolean("compiled") || row.optInt("lastTested") != 2 ||
            outcome(2) != "SUCCEEDED" || outcome(1) !in setOf("FAILED", "SUCCEEDED")) return null
        val original = File(dir, "draft-1.kt").readText()
        val task = File(dir, "task.txt").readText()
        if (ForgeIntake.checklistRef(original) != meta.getString("originalHash") ||
            ForgeIntake.checklistRef(task) != meta.getString("taskHash") ||
            ForgeIntake.checklistRef(code) != row.getString("finalHash") ||
            code != File(dir, "draft-2.kt").readText()) return null
        val spec = TaskExamples.parse(task) ?: return null
        if (row.optInt("expressionMatches", -1) != spec.count ||
            row.optInt("controlMatches", 0) != spec.controlCount) return null
        if (meta.optBoolean("stageRepair")) {
            if (outcome(1) != "SUCCEEDED" || row.optInt("attempts") != 2 || meta.has("searchRepair") ||
                row.optString("compilation") != "SUCCEEDED" || row.optBoolean("stringRepair")) return null
            val search = ExampleSearch.from(spec, repair = true, fragments = fragments(meta))
            if ((search?.composition != null) != meta.has("fragments")) return null
            val patch = FunctionPlan.repair(original, spec, search) ?: return null
            if (meta.optBoolean("jointRepair") != (patch.boards != null)) return null
            if (patch.plan is FunctionGraph) {
                if (meta.opt("forkChanges") != patch.changes.size) return null
            } else if (meta.has("forkChanges")) return null
            if (patch.chain != null) {
                if (meta.opt("chainChanges") != patch.changes.size) return null
            } else if (meta.has("chainChanges")) return null
            if (patch.check(code, spec, false)?.matched != spec.count ||
                patch.check(code, spec, true)?.matched != spec.controlCount) return null
            return patch.diff
        }
        val after = FileRepair.read(code, spec) ?: return null
        if (spec.controlCount > 0 && spec.check(after.function, true)?.matched != spec.controlCount) return null
        val before = FileRepair.read(original, spec) ?: return null
        if (meta.optBoolean("searchRepair") != row.has("searchComparisons")) return null
        if (meta.optBoolean("searchRepair")) {
            if (row.optBoolean("stringRepair") || !ExampleSearch.validRepair(spec)) return null
            val first = if (outcome(1) == "SUCCEEDED") {
                spec.check(before.function, hidden = false)?.firstIndex ?: return null
            } else null
            // В прошлых архивах в отчёте записано число сравнений до передачи отказов.
            val replay = ExampleSearch.from(spec, repair = true, first = first, fragments = fragments(meta),
                relay = meta.optBoolean("counterexampleRelay")) ?: return null
            if ((replay.composition != null) != meta.has("fragments")) return null
            if (replay.comparisons != row.getInt("searchComparisons") ||
                before.apply(replay.program ?: return null, spec) != code) return null
        } else if (row.optBoolean("stringRepair")) {
            if (spec !is StringExamples.Spec) return null
            val change = replayRepair(row, spec, before.function) ?: return null
            if (before.apply(change, spec) != code) return null
        }
        if (row.optBoolean("explicitRepair")) {
            if (spec !is IntExamples.Spec || outcome(1) != "SUCCEEDED" ||
                spec.check(before.function, false)?.firstError == null ||
                ForgeInitiative.explicitRepair(before, spec) != code) return null
        }
        return before.diff(code, spec)
    }

    // В старых архивах был доступен только одиночный ремонт. Для нового
    // решения воспроизводим выбор на открытых входах без чтения контроля.
    private fun replayRepair(row: JSONObject, spec: StringExamples.Spec, original: String): String? {
        if (row.has("repairCuts")) {
            if (row.has("repairChecks")) return null
            val review = StringExamples.review(original, spec.examples)
            if (review.cuts == 0 || review.cuts != row.getInt("repairCuts")) return null
            if (review.restored > 0 && spec.controlCount == 0) return null
            return review.draft
        }
        if (!row.has("repairChecks")) return StringExamples.archivedRepair(original, spec.examples)
        val index = spec.check(original, hidden = false)?.firstIndex ?: return null
        val trial = RepairBoards.trial(original, spec.examples, index) ?: return null
        if (trial.spent != row.getInt("repairChecks") || trial.moves.size - 1 != row.getInt("handoffs")) return null
        return trial.draft
    }

    private fun changeOrNull(): String? = try {
        verifiedChange(json("run.json"), json("report.json"), File(dir, "final.kt").readText())
    } catch (_: Exception) { null }

    fun describe(): String = buildString {
        val meta = json("run.json")
        appendLine("${meta.getString("orderId")} · ${meta.getString("revision").take(12)}")
        if (isFileRepair) {
            appendLine("Ремонт копии · проверка выражения по примерам")
            val task = File(dir, "task.txt")
            appendLine(if (task.isFile) task.readText() else "Потерян текст задачи")
        }
        if (meta.getString("orderId") == ForgeAdmission.TASK_ORDER) {
            appendLine("Построение по задаче · ревизия относится к правилам")
            val task = File(dir, "task.txt")
            appendLine(if (task.isFile) task.readText() else "Потерян текст задачи")
        }
        if (meta.optString("origin") == ForgeIntake.Origin.LOCAL_FILE.name) {
            appendLine("Личный файл · ревизия относится к правилам заказа")
        }
        meta.optJSONArray("module")?.let { files ->
            appendLine("Модуль Kotlin · файлов ${files.length()} · одна общая сборка")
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
            if (File(dir, FORECAST).isFile || File(dir, "forecast-1.json").isFile) appendLine("Зеркало ремонта · исход неизвестен")
            appendLine("Нет итогового отчёта. Прогон не завершён или запись оборвалась.")
        } else {
            val row = json("report.json")
            appendLine(row.getString("state") + if (row.isNull("stop")) "" else " · " + row.getString("stop"))
            if ((isFileRepair || row.optString("stop") == "REPAIR_STOPPED" || meta.getString("orderId") == ForgeAdmission.TASK_ORDER) && !row.isNull("reason"))
                appendLine(row.getString("reason"))
            if (row.has("controlCases") && !row.isNull("learning")) appendLine(row.getString("learning"))
            if (row.has("forecastHash")) appendLine(mirrorText(row))
            row.optJSONArray("samples")?.let { samples ->
                for (i in 0 until samples.length()) appendLine("Проверка · " + samples.getString(i))
            }
        }
        if ((meta.has("fragments") || meta.has("stages")) && !isFileRepair && !canExport())
            appendLine("Нет подтверждения результата или исходных фрагментов. Выдача закрыта.")
        if (isLinked) {
            if (canExport()) appendLine(File(dir, "changes.txt").readText())
            else appendLine("Нет подтверждённого комплекта для выдачи")
        } else if (isFileRepair) {
            appendLine(changeOrNull() ?: "Нет подтверждённой правки для выдачи")
        } else if (2 in drafts() && meta.getString("orderId") != ForgeAdmission.TASK_ORDER) appendLine(PrototypeBook.describe(dir))
        ForgeBoard.describe(this@ForgeArchive)?.let { appendLine(it) }
        append("Последняя испытанная попытка: " + (lastTested().takeIf { it > 0 }?.toString() ?: "нет"))
    }

    /** Последний испытанный одиночный файл мог провалить контроль.
     * Это диагностическая запись, даже если компилятор принял исходник. */
    private fun controlAllows(meta: JSONObject, row: JSONObject, code: String): Boolean {
        if (dir.parentFile?.name != ForgeAdmission.TASK_ORDER) return true
        val spec = TaskExamples.parse(File(dir, "task.txt").readText()) ?: return false
        if (spec.controlCount == 0) return !row.has("controlCases")
        if (!row.isNull("stop") || !row.optBoolean("compiled") ||
            row.optInt("expressionCases") != spec.count || row.optInt("expressionMatches") != spec.count ||
            row.optInt("controlCases") != spec.controlCount || row.optInt("controlMatches") != spec.controlCount)
            return false
        // У составных планов своя повторная проверка всех частей.
        if (meta.has("fragments") || meta.has("stages")) return true
        return spec.check(code, false)?.matched == spec.count && spec.check(code, true)?.matched == spec.controlCount
    }

    fun canExport(): Boolean {
        if (isLinked) return try {
            val main = File(dir, "final.kt").readText()
            check(main == File(dir, "draft-1.kt").readText())
            linkedFiles(json("run.json"), json("report.json"), main)
            true
        } catch (_: Exception) { false }
        if (isFileRepair) return changeOrNull() != null
        if (!File(dir, "report.json").isFile || !File(dir, "final.kt").isFile) return false
        return try {
            val row = json("report.json")
            val meta = json("run.json")
            val code = File(dir, "final.kt").readText()
            if (!controlAllows(meta, row, code)) return false
            if (isModule(meta, row, code)) {
                moduleFiles(meta, row, code)
                true
            } else if (meta.has("fragments") || meta.has("stages")) verifiedComposition(meta, row, code)
            else if (meta.optString("origin") == "CORE" && meta.optString("orderId") == ForgeAdmission.TASK_ORDER &&
                StagePlan.looksStaged(code)) false
            else row.getString("state") == "FINISHED" && row.optInt("lastTested") > 0
        } catch (_: Exception) { false }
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
        check(controlAllows(meta, row, code)) { "Нет подтверждения примеров и контроля" }
        val change = if (isFileRepair) checkNotNull(verifiedChange(meta, row, code)) {
            "Копия не прошла проверку или архив повреждён"
        } else null
        val linked = if (isLinked) linkedFiles(meta, row, code) else null
        val module = if (isModule(meta, row, code)) moduleFiles(meta, row, code) else null
        val receipt = JSONObject()
        if (module != null) receipt.put("module", meta.getJSONArray("module"))
        if (linked != null) receipt.put("linked", meta.getJSONObject("linked"))
        if (change != null) {
            receipt.put("originalHash", meta.getString("originalHash"))
            if (meta.optBoolean("stageRepair")) {
                receipt.put("stageRepair", true)
                if (meta.optBoolean("jointRepair")) receipt.put("jointRepair", true)
                if (meta.has("forkChanges")) receipt.put("forkChanges", meta.getInt("forkChanges"))
                if (meta.has("chainChanges")) receipt.put("chainChanges", meta.getInt("chainChanges"))
            }
            if (meta.optBoolean("searchRepair")) receipt.put("searchComparisons", row.getInt("searchComparisons"))
        }
        for (key in listOf("schema", "orderId", "revision", "runId", "source", "origin", "checklist", "pending"))
            receipt.put(key, meta.get(key))
        for (key in listOf("state", "attempts", "compiled", "behavior", "stop", "compilation", "lastTested", "finalHash"))
            receipt.put(key, row.get(key))
        if (row.has("expressionCases")) {
            receipt.put("expressionType", row.optString("expressionType", "Int"))
            receipt.put("expressionCases", row.getInt("expressionCases"))
            receipt.put("expressionMatches", row.get("expressionMatches"))
        }
        if (row.has("repairChecks")) {
            receipt.put("repairChecks", row.getInt("repairChecks")).put("handoffs", row.getInt("handoffs"))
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
            linked != null || module != null -> "CORE"
            (meta.has("fragments") || meta.has("stages")) && change == null -> {
                check(verifiedComposition(meta, row, code)) { "Не подтверждены фрагменты или результат сборки" }
                "CORE"
            }
            n == 1 && meta.getString("origin") == "CORE" -> {
                val task = File(dir, "task.txt").readText()
                check(meta.getString("orderId") == ForgeAdmission.TASK_ORDER &&
                    ForgeIntake.checklistRef(task) == meta.getString("taskHash") &&
                    TaskExamples.parse(task)?.let(FirstDraft::create) == code) { "Не подтверждено происхождение первого черновика" }
                "CORE"
            }
            n == 1 -> meta.getString("origin")
            change != null -> when {
                meta.optBoolean("stageRepair") || meta.optBoolean("searchRepair") ||
                    row.optBoolean("stringRepair") || row.optBoolean("explicitRepair") -> "CORE"
                row.optBoolean("lessonApplied") -> "LESSON"
                else -> "MODEL"
            }
            row.optBoolean("stringRepair") -> {
                val task = File(dir, "task.txt").readText()
                val spec = TaskExamples.parse(task) as? StringExamples.Spec
                val first = File(dir, "draft-1.kt").readText()
                check(n == 2 && spec != null && replayRepair(row, spec, first) == code) {
                    "Не подтверждено происхождение строковой правки"
                }
                "CORE"
            }
            row.optBoolean("lessonApplied") -> "LESSON"
            else -> "MODEL"
        }
        if (isFileRepair || origin == ForgeIntake.Origin.LOCAL_FILE.name || meta.getString("orderId") == ForgeAdmission.TASK_ORDER)
            receipt.put("revisionScope", "ORDER_ONLY")
        if (meta.has("fragments")) receipt.put("fragmentComposition", true)
        if (meta.has("stages")) receipt.put("stages", meta.getInt("stages"))
        receipt.put("finalOrigin", origin)
        receipt.put("finalOutcome", outcome(n))
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            val entries = mutableListOf("report.json" to receipt.toString())
            entries.addAll(module ?: linked ?: listOf("final.kt" to code))
            if (change != null) entries.add("changes.txt" to change)
            for ((name, value) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(value.toByteArray())
                zip.closeEntry()
            }
        }
        return bytes.toByteArray()
    }
}
