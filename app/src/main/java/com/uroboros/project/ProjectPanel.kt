package com.uroboros.project

import android.net.Uri
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Один сеанс просмотра. Закрытие окна сразу отзывает внутренний допуск.
 * Системное разрешение не сохраняем и не меняем допуск папки модели. */
internal class ProjectPanel(
    private val activity: AppCompatActivity,
    tree: Uri,
    private val visible: () -> Boolean,
    private val safe: () -> Boolean
) {
    private val folder = ProjectFolder(activity.applicationContext, tree)
    private val project = LocalProject(tree.toString()) { safe() && folder.permitted() }
    private var selected: LocalProject.Address? = null
    private var work: Job? = null
    private var choices: AlertDialog? = null
    private val result = TextView(activity).apply { setTextIsSelectable(true) }
    private val query = EditText(activity).apply {
        hint = "Функция, например Reader.answer"
        setSingleLine()
    }
    private val dialog = AlertDialog.Builder(activity)
        .setTitle("Кузница · второй проект")
        .setView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val space = (16 * resources.displayMetrics.density).toInt()
            setPadding(space, space, space, 0)
            addView(query)
            addView(ScrollView(activity).apply { addView(result) })
        })
        .setNeutralButton("Аналог теста", null)
        .setPositiveButton("Найти", null)
        .setNegativeButton("Отключить") { _, _ -> close() }
        .create()

    fun open() {
        dialog.setOnCancelListener { disconnect() }
        dialog.setOnDismissListener { disconnect() }
        dialog.show()
        val compare = dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
        compare.isEnabled = false
        compare.setOnClickListener {
            val hit = selected ?: return@setOnClickListener
            runQuery({
                try {
                    project.compareTest(hit) { activity.assets.open(GraphSnapshot.GRAPH_ASSET) }
                } catch (_: java.io.IOException) {
                    "Не удалось прочитать граф агента"
                }
            }) { result.text = it }
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val symbol = query.text.toString().trim()
            if (symbol.length !in 1..256) query.error = "Введите имя функции до 256 знаков"
            else runQuery({ project.find(symbol) }) { hits ->
                selected = null
                when (hits.size) {
                    0 -> result.text = "Такой функции в снимке нет"
                    1 -> describe(hits.single())
                    else -> choices = AlertDialog.Builder(activity)
                        .setTitle("Выберите объявление")
                        .setItems(hits.map { it.symbol + it.signature + "\n" + it.path + " · " + it.start }
                            .toTypedArray()) { _, index -> describe(hits[index]) }
                        .show()
                }
            }
        }
        runQuery({ project.index(folder::list) }) { result.text = it }
    }

    private fun describe(hit: LocalProject.Address) =
        runQuery({ project.describe(hit) }) {
            selected = hit
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).isEnabled = true
            result.text = it + "\n«Аналог теста» сравнит эту функцию с графом агента из APK."
        }

    private fun <T> runQuery(read: () -> T, show: (T) -> Unit) {
        if (!dialog.isShowing || !visible() || !safe()) return close()
        val search = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).isEnabled = false
        search.isEnabled = false
        result.text = "Проверяю локальный проект…"
        work = activity.lifecycleScope.launch {
            try {
                val answer = withContext(Dispatchers.IO) { read() }
                if (!dialog.isShowing || !visible() || !safe() || !folder.permitted()) return@launch close()
                search.isEnabled = true
                show(answer)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                project.revoke()
                result.text = when (e) {
                    is IllegalArgumentException -> e.message?.takeUnless { it.startsWith("Failed requirement") }
                        ?: "Нужны исходники Kotlin с объявлениями функций"
                    is IllegalStateException -> e.message
                    else -> "Не удалось прочитать файл. Проверьте доступ и кодировку UTF-8"
                }
            } catch (_: LinkageError) {
                project.revoke()
                result.text = "Модуль разбора Kotlin недоступен"
            }
        }
    }

    private fun disconnect() {
        project.revoke()
        selected = null
        work?.cancel()
        choices?.dismiss()
        choices = null
        result.text = ""
        query.text.clear()
    }

    fun close() {
        disconnect()
        dialog.dismiss()
    }
}
