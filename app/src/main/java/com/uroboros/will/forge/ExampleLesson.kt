package com.uroboros.will.forge

import java.io.File

/**
 * Сравнение внутри одной задачи и редакции. Из памяти можно взять число,
 * но нельзя загрузить файл для сборки. Даже точное совпадение проверяем заново.
 */
internal class ExampleLesson private constructor(
    private val dir: File, private val spec: IntExamples.Spec, revision: String, private val file: Boolean,
) {
    companion object {
        private val literal = Regex("""(?<![a-zA-Z_0-9])[0-9]+""")
        fun open(dir: File, input: ForgeAdmission.Input): ExampleLesson? {
            val spec = input.spec as? IntExamples.Spec ?: return null
            val revision = input.intake.orderSha ?: return null
            if (spec.controls.isEmpty()) return null
            val file = input.intake.orderId == ForgeAdmission.REPAIR_ORDER
            if (file) {
                if (input.searchRepair || spec.examples.size < 2 ||
                    FileRepair.read(input.initialDraft, spec) == null) return null
            } else if (input.intake.orderId != ForgeAdmission.TASK_ORDER) return null
            return ExampleLesson(dir, spec, revision, file)
        }
    }

    // У выбранного файла учитываем только извлечённую функцию. Комментарии
    // и окружающие объявления никогда не служат источником числа для замены.
    private fun function(code: String) = if (file) FileRepair.read(code, spec)?.function else code
    private val kind = if (file) "file-int-v1" else "int-v1"
    private val scope = ForgeIntake.checklistRef("$kind\n$revision\n${spec.goal}")
    private var book: LessonBook? = null
    private var selected: LessonEdit? = null
    private var original: String? = null
    private var suggestion: String? = null
    private var pending: LessonEdit? = null
    private var byPattern = false
    // Урок мог встречать этот контроль в прошлой задаче. Зеркало
    // воздерживается от прогноза даже при другом входе в этом прогоне.
    fun reused(code: String) = applied && suggestion == function(code)
    private var applied = false
    private var allowLearning = false
    private var status: String? = null

    private fun pattern(code: String): String? =
        IntExamples.pattern(code, spec.examples.first().input)?.let(ForgeIntake::checklistRef)

    /** Порядок записей не разрешает спор. Для всех подходящих замен
     * сверяем источник, а до проверки примеров допускаем не более одной. */
    fun inspect(draft: String) {
        val code = function(draft) ?: return
        if (file) {
            val check = IntExamples.check(code, spec.examples) ?: return
            if (check.failures.isEmpty()) return
        }
        original = code
        try {
            val library = LessonBook.read(dir)
            book = library
            val candidates = library.accepted.filter { it.scope == scope && !library.blocked(it) }
            if (candidates.isEmpty()) {
                allowLearning = true
                return
            }
            val before = ForgeIntake.checklistRef(code)
            val shape by lazy { pattern(code) }
            val matches = candidates.filter { it.before == before || (it.pattern != null && it.pattern == shape) }
            val row = matches.firstOrNull { it.before == before } ?: matches.firstOrNull()
            if (row == null) {
                allowLearning = true
                return
            }
            if (matches.any { !it.sameRepair(row) }) {
                status = "Уроки противоречат друг другу, ремонт доступен модели"
                return
            }
            val exact = row.before == before
            val parts = literal.findAll(code)
            val part = if (exact) parts.firstOrNull { it.range.first == row.position }
                else parts.elementAtOrNull(requireNotNull(row.ordinal))
            val revised = code.replaceRange(requireNotNull(part).range, row.number)
            if (exact) require(row.after == ForgeIntake.checklistRef(revised))
            else require(row.fixedPattern == pattern(revised))
            val now = IntExamples.check(revised, spec.examples) ?: return
            selected = row
            if (now.failures.isNotEmpty()) {
                revoke("новый контрпример")
                return
            }
            byPattern = !exact
            suggestion = revised
            status = "Прошлая замена числа прошла повторную сверку"
        } catch (_: Exception) {
            status = "Библиотека не прочитана, ремонт доступен модели"
        }
    }

    /** Вызывается только при расхождении на открытой паре после чистой компиляции. */
    fun take(): String? = suggestion?.also {
        applied = true
        val match = if (byPattern) "Совпало выражение" else "Совпал исходник"
        status = "$match · замена числа без вызова модели ремонта"
    }

    private fun revoke(reason: String) {
        suggestion = null
        pending = checkNotNull(selected).copy(rejectedBy = dir.name)
        status = "Замена отклонена · $reason"
    }

    /** Обе версии скомпилированы. Скрытый вход обязан отличать ошибку от исправления. */
    fun assess(result: ForgeRun.ForgeReport): ForgeRun.ForgeReport {
        val first = original ?: return result
        val secondTested = result.attempts == 2 && result.compilation in
            setOf(ForgeRun.Compilation.SUCCEEDED, ForgeRun.Compilation.FAILED)
        if (applied && secondTested && (!result.compiled || result.stop == ForgeRun.Stop.SAMPLES)) {
            revoke("повторная проверка не пройдена")
        }
        if (allowLearning && !applied && secondTested && result.compiled && result.stop == null &&
            result.exampleMatches == spec.examples.size && result.controlMatches == spec.controls.size) {
            val shown = IntExamples.check(first, spec.examples)
            val held = IntExamples.check(first, spec.controls)
            if (shown != null && shown.matched > 0 && shown.failures.isNotEmpty() &&
                held != null && held.failures.isNotEmpty()) {
                function(result.draft)?.let { change(first, it) }?.let { edit ->
                    if (checkNotNull(book).blocked(edit)) {
                        status = "Замена ранее отозвана, повторно не запомнена"
                    } else {
                        pending = edit
                        status = "Замена одного числа исправила открытый и скрытый примеры"
                    }
                }
            } else if (status == null) status = "Недостаточно независимых данных для урока"
        }
        return result.copy(learning = status, lessonApplied = applied && secondTested)
    }

    private fun change(before: String, after: String): LessonEdit? {
        val a = literal.findAll(before).toList()
        val b = literal.findAll(after).toList()
        if (a.size != b.size) return null
        val i = a.indices.singleOrNull { a[it].value != b[it].value } ?: return null
        if (before.replaceRange(a[i].range, b[i].value) != after) return null
        if (b[i].value.length > 10) return null
        return LessonEdit(scope, dir.name, ForgeIntake.checklistRef(before), ForgeIntake.checklistRef(after),
            a[i].range.first, b[i].value, i, pattern(before), pattern(after))
    }

    /** Записываем решение только после закрытия отчёта. Повтор урока его не усиливает. */
    fun publish(): String? {
        val edit = pending ?: return null
        return try {
            checkNotNull(book).publish(edit)
            if (edit.rejectedBy == null) "Урок сохранён на устройстве" else "Урок отозван"
        } catch (_: Exception) {
            "Не удалось обновить библиотеку"
        }
    }
}
