package com.uroboros.will.forge

import com.uroboros.project.KotlinTree
import com.uroboros.util.FragmentContracts
import java.io.File
import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject

/**
 * Индекс при архиве прогона. До второй компиляции фиксируем, что показал
 * ближайший прошлый пример. Результат текущего запуска доступен только
 * следующему читателю. Прогноз не разрешает сборку и не влияет на генерацию.
 */
internal object PrototypeBook {
    const val FILE = "prototype-2.json"
    private const val HISTORY = 24

    private fun digest(text: String) = ForgeIntake.checklistRef(text)

    fun parse(text: String, signal: CodePrototype.Signal): CodePrototype.Pattern? {
        val src = KotlinTree.read("repair.kt", text)
        if (src.functions.size != src.units.size) return null
        val index = src.functions.indices.singleOrNull {
            FragmentContracts.Mark.NO_BODY !in src.functions[it].contract.marks
        } ?: return null
        val f = src.functions[index]
        val tokens = src.units[index]
        val c = f.contract
        if (src.errors.isNotEmpty() || f.incomplete || c.output == null ||
            FragmentContracts.Mark.NO_BODY in c.marks || c.parameters.any { it.type == null }) return null
        val signature = JSONArray().put(c.owner).put(c.name).put(c.receiver.orEmpty()).put(c.output)
            .put(JSONArray(c.marks.map { it.name }.sorted()))
        for (p in c.parameters) signature.put(JSONArray().put(p.type).put(p.vararg).put(p.default))
        return CodePrototype.Pattern(signal.model, digest(signature.toString()), f.shape,
            digest(tokens.joinToString("\u0000")), signal.values)
    }

    private fun read(dir: File, name: String): JSONObject {
        val file = File(dir, name)
        require(file.length() in 1..65536)
        return JSONObject(file.readText())
    }

    private fun example(dir: File, revision: String, source: String): CodePrototype.Example? {
        val run = read(dir, "run.json")
        if (run.getString("revision") != revision || run.getString("source") != source ||
            run.getString("runId") != dir.name || run.getString("orderId") != dir.parentFile?.name) return null
        val report = read(dir, "report.json")
        if (report.getString("state") != "FINISHED" || report.optInt("lastTested") != 2) return null
        val outcome = read(dir, "result-2.json").getString("outcome")
        if (outcome != "SUCCEEDED" && outcome != "FAILED") return null
        val compiled = outcome == "SUCCEEDED"
        if (report.getBoolean("compiled") != compiled) return null
        val row = read(dir, FILE)
        if (row.optString("format") != CodePrototype.FORMAT || row.getString("run") != dir.name) return null
        val hash = row.getString("draft")
        val draft = File(dir, "draft-2.kt")
        if (hash != report.getString("finalHash") || draft.length() !in 1..ForgeRun.MAX_DRAFT_BYTES.toLong() ||
            digest(draft.readText()) != hash) return null
        val bytes = Base64.getDecoder().decode(row.getString("q8"))
        if (bytes.size != row.getInt("width") || digest(row.getString("q8")) != row.getString("vectorHash")) return null
        return CodePrototype.Example(dir.name, CodePrototype.Pattern(row.getString("model"),
            row.getString("contract"), row.getString("shape"), row.getString("lexical"), bytes), compiled)
    }

    fun snapshot(dir: File, input: ForgeAdmission.Input, draft: String, capture: CodePrototype.Draft,
                 parser: (String, CodePrototype.Signal) -> CodePrototype.Pattern? = ::parse): JSONObject {
        val row = JSONObject().put("format", CodePrototype.FORMAT).put("run", dir.name)
            .put("draft", digest(draft)).put("behavior", JSONObject.NULL)
        val signal = capture.signal ?: return row.put("skip", capture.reason ?: "нет измерения")
        if (draft != capture.text || signal.model.isBlank() || signal.values.size !in 1..CodePrototype.MAX_WIDTH)
            return row.put("skip", "изменился кандидат или нет привязки")
        val pattern = parser(draft, signal) ?: return row.put("skip", "нет однозначной функции с типами")
        val encoded = Base64.getEncoder().encodeToString(pattern.vector)
        row.put("model", pattern.model).put("lexical", pattern.lexical).put("shape", pattern.shape)
            .put("contract", pattern.signature).put("width", pattern.vector.size)
            .put("q8", encoded).put("vectorHash", digest(encoded))
        val prior = dir.parentFile?.listFiles().orEmpty().filter {
            it.isDirectory && it != dir && File(it, FILE).isFile
        }.sortedByDescending { it.name }.take(HISTORY).asSequence().mapNotNull {
            try { example(it, input.intake.orderSha.orEmpty(), input.source) }
            catch (_: Exception) { null } // неполная или повреждённая запись
        }
        val match = CodePrototype.nearest(pattern, prior) ?: return row
        return row.put("previous", match.previous.run).put("cosine", match.cosine)
            .put("sameShape", match.sameShape).put("sameLexical", match.sameLexical)
            .put("previousCompiled", match.previous.compiled)
    }

    fun describe(dir: File): String {
        if (!File(dir, FILE).isFile) return "Эталон ремонта отсутствует"
        return try {
            val row = read(dir, FILE)
            if (row.has("skip")) return "Отвод ремонта пропущен · " + row.getString("skip")
            buildString {
                append("Отвод ремонта · int8 × " + row.getInt("width"))
                if (row.has("previous")) {
                    append("\nПрошлый пример " + row.getString("previous").takeLast(6))
                    append(" · косинус %.3f".format(row.getDouble("cosine")))
                    append(if (row.getBoolean("previousCompiled")) " · собрался" else " · ошибка сборки")
                    append(if (row.getBoolean("sameShape")) "\nФорма совпала" else "\nФорма различается")
                    append(if (row.getBoolean("sameLexical")) " · лексемы совпали" else " · лексемы различаются")
                } else append(" · нет единственного ближайшего примера")
                append("\nПоведение не проверено")
            }
        } catch (_: Exception) { "Не удалось прочитать эталон" }
    }
}
