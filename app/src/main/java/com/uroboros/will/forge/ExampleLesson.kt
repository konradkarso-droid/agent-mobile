package com.uroboros.will.forge

import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Один локальный урок на установку. Работает только с новой генерацией из того
 * же заказа. Из памяти можно взять число, но нельзя загрузить файл для сборки.
 * Чтение и публикация на IO, один активный ForgeTask. Архив попыток неизменяем.
 */
internal class ExampleLesson private constructor(
    private val dir: File, private val spec: IntExamples.Spec, revision: String,
) {
    companion object {
        private val literal = Regex("""(?<![a-zA-Z_0-9])[0-9]+""")
        fun open(dir: File, input: ForgeAdmission.Input): ExampleLesson? {
            val spec = input.spec ?: return null
            val revision = input.intake.orderSha ?: return null
            if (input.intake.orderId != ForgeAdmission.TASK_ORDER || spec.controls.isEmpty()) return null
            return ExampleLesson(dir, spec, revision)
        }
    }

    private val scope = ForgeIntake.checklistRef("int-v1\n$revision\n${spec.goal}")
    private val file = File(dir.parentFile, "int-lesson-v1.json")
    private val all = spec.examples + spec.controls
    private var original: String? = null
    private var suggestion: String? = null
    private var pending: JSONObject? = null
    private var byPattern = false
    private var applied = false
    private var revoked = false
    private var status: String? = null

    private fun pattern(code: String): String? =
        IntExamples.pattern(code, spec.examples.first().input)?.let(ForgeIntake::checklistRef)

    /** Холодный старт тоже читает ровно одну небольшую запись, без обхода истории. */
    fun inspect(code: String) {
        original = code
        if (!file.isFile) return
        try {
            require(file.length() in 1L..1024L)
            val row = JSONObject(file.readText())
            if (row.getString("scope") != scope) return
            val exact = row.getString("before") == ForgeIntake.checklistRef(code)
            val replacement = row.getString("number")
            require(replacement.length in 1..10 && literal.matches(replacement))
            val parts = literal.findAll(code)
            val part = if (exact) {
                val position = row.getInt("position")
                parts.firstOrNull { it.range.first == position }
            } else {
                // Старый урок без отпечатков допускает лишь точное совпадение.
                if (!row.has("pattern") || row.getString("pattern") != pattern(code)) return
                parts.elementAtOrNull(row.getInt("ordinal"))
            } ?: return
            val revised = code.replaceRange(part.range, replacement)
            if (exact) require(row.getString("after") == ForgeIntake.checklistRef(revised))
            else require(row.getString("fixedPattern") == pattern(revised))
            val now = IntExamples.check(revised, all) ?: return
            if (now.failures.isNotEmpty()) {
                revoke("новый контрпример")
                return
            }
            byPattern = !exact
            suggestion = revised
            status = "Прошлая замена числа прошла повторную сверку"
        } catch (_: Exception) {
            status = "Урок не прочитан, ремонт доступен модели"
        }
    }

    /** Вызывается только при расхождении на открытой паре после чистой компиляции. */
    fun take(): String? = suggestion?.also {
        applied = true
        val match = if (byPattern) "Совпало выражение" else "Совпал исходник"
        status = "$match · замена числа без вызова модели ремонта"
    }

    private fun revoke(reason: String) {
        revoked = true
        suggestion = null
        status = try {
            Files.deleteIfExists(file.toPath())
            "Урок отозван · $reason"
        } catch (_: IOException) {
            "Урок отклонён · $reason · не удалось удалить запись"
        }
    }

    /** Обе версии скомпилированы. Скрытый вход обязан отличать ошибку от исправления. */
    fun assess(result: ForgeRun.ForgeReport): ForgeRun.ForgeReport {
        val first = original ?: return result
        val secondTested = result.attempts == 2 && result.compilation in
            setOf(ForgeRun.Compilation.SUCCEEDED, ForgeRun.Compilation.FAILED)
        if (applied && secondTested && (!result.compiled || result.stop == ForgeRun.Stop.SAMPLES)) {
            revoke("повторная проверка не пройдена")
        }
        if (!revoked && !applied && secondTested && result.compiled && result.stop == null &&
            result.exampleMatches == spec.examples.size && result.controlMatches == spec.controls.size) {
            val shown = IntExamples.check(first, spec.examples)
            val held = IntExamples.check(first, spec.controls)
            if (shown != null && shown.matched > 0 && shown.failures.isNotEmpty() &&
                held != null && held.failures.isNotEmpty()) {
                pending = change(first, result.draft)
                if (pending != null) status = "Замена одного числа исправила открытый и скрытый примеры"
            } else if (status == null) status = "Недостаточно независимых данных для урока"
        }
        return result.copy(learning = status, lessonApplied = applied && secondTested)
    }

    private fun change(before: String, after: String): JSONObject? {
        val a = literal.findAll(before).toList()
        val b = literal.findAll(after).toList()
        if (a.size != b.size) return null
        val i = a.indices.singleOrNull { a[it].value != b[it].value } ?: return null
        if (before.replaceRange(a[i].range, b[i].value) != after) return null
        return JSONObject().put("scope", scope).put("run", dir.name)
            .put("before", ForgeIntake.checklistRef(before)).put("after", ForgeIntake.checklistRef(after))
            .put("position", a[i].range.first).put("number", b[i].value)
            .put("ordinal", i).put("pattern", pattern(before)).put("fixedPattern", pattern(after))
    }

    /** Публикуем только после записи итогового отчёта. Повтор урока его не усиливает. */
    fun publish(): String? {
        val row = pending ?: return null
        val temp = File(dir, ".lesson.tmp")
        return try {
            FileOutputStream(temp).use { it.write(row.toString().toByteArray()); it.fd.sync() }
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            "Урок сохранён на устройстве"
        } catch (_: IOException) {
            "Не удалось сохранить урок"
        } finally {
            temp.delete()
        }
    }
}
