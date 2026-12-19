package com.uroboros.project

import com.uroboros.memory.CodeRepair
import com.uroboros.memory.ProjectMemory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.util.UUID

/**
 * Опыт одного прогона. Учит только пару испытанных черновиков с одной и той же
 * явной сигнатурой. Отсутствие результата, остановка, шум и отклонённый ремонт не
 * попадают в статистику. Данные не дают права выполнять код. Хэш формы — типы
 * синтаксических узлов без значений, поэтому совпадение не доказывает тождество.
 */
class RepairStudy(private val db: ProjectMemory, private val allowed: () -> Boolean) {
    private val id = UUID.randomUUID().toString()
    private var before: KotlinTree.Function? = null
    private var key: String? = null
    var status = "нет пары испытанных черновиков"
        private set

    private fun signature(f: KotlinTree.Function) = f.contract.run {
        listOf(owner, name, receiver, parameters.map { it.type }, output).toString()
    }
    private fun one(draft: String): KotlinTree.Function? {
        val parsed = KotlinTree.read("draft.kt", draft)
        return parsed.functions.singleOrNull()?.takeIf {
            parsed.errors.isEmpty() && !it.incomplete && it.contract.output != null
        }
    }

    /** Не давать ошибке необязательной статистики превращаться в ошибку kotlinc. */
    private suspend fun observe(block: suspend () -> String?): String? = withContext(Dispatchers.IO) {
        try {
            if (!allowed()) { status = "нет допуска для разбора"; null } else block()
        } catch (e: CancellationException) { throw e }
        catch (e: LinkageError) { status = "парсер не загружен"; null }
        catch (e: Exception) { status = "сбой памяти ремонта: " + e.javaClass.simpleName; null }
    }

    suspend fun prior(draft: String, diagnostics: List<String>): String? = observe {
        val f = one(draft) ?: run { status = "нет однозначного паспорта исходника"; return@observe null }
        // Только известные классы; новые форматы не учат общую корзину.
        val kinds = diagnostics.map { msg ->
            listOf("unresolved reference", "initializer type mismatch", "return type mismatch",
                "argument type mismatch", "type mismatch").firstOrNull { msg.startsWith(it, true) }
                ?: run { status = "неизвестный класс ошибки"; return@observe null }
        }.sorted()
        require(kinds.isNotEmpty())
        val context = MessageDigest.getInstance("SHA-256")
            .digest(("fwcd-d6af96d|" + signature(f) + "|" + f.shape + "|" + kinds).toByteArray())
            .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
        val rows = db.repairs(context)
        before = f
        key = context
        status = "прошлых проверок: ${rows.size}"
        if (rows.isEmpty()) return@observe null
        val preserved = rows.filter { it.beforeShape == it.afterShape }
        val changed = rows - preserved.toSet()
        "Сходные ремонты, только компиляция. При сохранении формы собралось " +
            "${preserved.count { it.compiled }}/${preserved.size}, при изменении " +
            "${changed.count { it.compiled }}/${changed.size}. Поведение не проверено."
    }

    suspend fun finish(draft: String, compiled: Boolean) {
        val original = before ?: return
        val context = key ?: return
        before = null
        observe {
            val after = one(draft)
            if (after == null || signature(original) != signature(after) || original.digest == after.digest) {
                status = "ремонт несопоставим с исходником"
            } else if (allowed()) {
                db.repair(CodeRepair(id, context, original.shape, after.shape, compiled))
                status = "результат сборки сохранён, поведение не проверено"
            } else status = "нет допуска для записи"
            null
        }
    }
}
