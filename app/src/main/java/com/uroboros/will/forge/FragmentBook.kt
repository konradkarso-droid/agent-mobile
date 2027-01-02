package com.uroboros.will.forge

import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * Индекс восстанавливается из архива этой сборки. Никаких новых копий текста
 * задачи или исходника. В памяти только проверенные операции и ссылки на прогоны.
 * Составные решения сами не пополняют индекс, глубина повторного использования одна.
 */
internal class FragmentBook {
    @Volatile var entries: List<ForgeFragment> = emptyList()
        private set

    @Synchronized fun refresh(files: File, revision: String, allowed: () -> Boolean) {
        if (!allowed()) return
        val order = File(files, ForgeLayout.dir(ForgeAdmission.TASK_ORDER))
        val found = mutableListOf<ForgeFragment>()
        for (dir in order.listFiles().orEmpty().filter { it.isDirectory }
            .sortedByDescending { it.name }.take(HISTORY)) {
            if (!allowed()) return
            val part = try { load(files, revision, dir.name) } catch (_: Exception) { continue }
            if (found.count { it.type == part.type } < FragmentSearch.LIMIT &&
                found.none { it.program.code == part.program.code }) found += part
            if (found.size == 2 * FragmentSearch.LIMIT) break
        }
        if (allowed()) entries = found.toList()
    }

    companion object {
        private const val HISTORY = 24

        private fun load(files: File, revision: String, name: String): ForgeFragment {
            val dir = ForgeArchive.open(files, ForgeAdmission.TASK_ORDER, name).dir
            fun read(file: String, max: Int): String {
                val path = File(dir, file)
                require(path.length() in 1L..max.toLong())
                return path.readText()
            }
            val run = JSONObject(read("run.json", 16384))
            require(run.getString("revision") == revision && run.getString("runId") == name &&
                run.getString("orderId") == ForgeAdmission.TASK_ORDER && run.getString("origin") == "CORE" &&
                !run.has("fragments") && !run.has("stages"))
            val report = JSONObject(read("report.json", 32768))
            require(report.getString("state") == "FINISHED" && report.isNull("stop") &&
                report.getInt("attempts") == 1 && report.getInt("lastTested") == 1 &&
                report.getBoolean("compiled") && report.getString("compilation") == "SUCCEEDED" &&
                JSONObject(read("result-1.json", 2048)).getString("outcome") == "SUCCEEDED")
            val task = read("task.txt", 1600)
            require(run.getString("taskHash") == ForgeIntake.checklistRef(task))
            val spec = requireNotNull(TaskExamples.parse(task))
            require(spec.count >= 2 && spec.controlCount > 0 &&
                report.getInt("expressionCases") == spec.count && report.getInt("controlCases") == spec.controlCount &&
                report.getInt("expressionMatches") == spec.count && report.getInt("controlMatches") == spec.controlCount)
            // Строим заново из разрешённых действий. Файлы служат только для сверки.
            val part = when (spec) {
                is IntExamples.Spec -> {
                    val chain = if (ExampleSearch.requested(spec.goal, false))
                        requireNotNull(IntSearch.find(spec.examples).chain
                            ?: ExampleSearch.construct(spec.examples, ExampleSearch.Strategy.NEIGHBOURS))
                    else requireNotNull(IntChain.parse(spec.goal))
                    IntFragment(name, revision, chain)
                }
                is StringExamples.Spec -> TextFragment(name, revision, requireNotNull(FirstDraft.textProgram(spec)))
            }
            val code = part.program.code
            require(spec.check(code, false)?.matched == spec.count &&
                spec.check(code, true)?.matched == spec.controlCount &&
                report.getString("finalHash") == ForgeIntake.checklistRef(code) &&
                read("draft-1.kt", ForgeRun.MAX_DRAFT_BYTES) == code &&
                read("final.kt", ForgeRun.MAX_DRAFT_BYTES) == code)
            return part
        }

        fun snapshot(parts: List<ForgeFragment>) = JSONArray(parts.map {
            JSONObject().put("run", it.run).put("hash", ForgeIntake.checklistRef(it.program.code))
        })

        /** Сверяем именно список участников на момент подтверждения, включая проигравших. */
        fun restore(files: File, revision: String, refs: JSONArray): List<ForgeFragment> {
            require(refs.length() in 1..FragmentSearch.LIMIT)
            val parts = List(refs.length()) { i ->
                val ref = refs.getJSONObject(i)
                val part = load(files, revision, ref.getString("run"))
                require(ForgeIntake.checklistRef(part.program.code) == ref.getString("hash"))
                part
            }
            require(parts.all { it.type == parts.first().type })
            require(parts.distinctBy { it.program.code }.size == parts.size)
            return parts
        }
    }
}
