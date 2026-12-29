package com.uroboros.project

import android.app.Activity
import android.app.AlertDialog
import android.text.Editable
import android.text.TextWatcher
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.uroboros.will.forge.ProbePlan
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Буфер одного диалога владельца. Текст примеров и функции не попадает в чат и память. */
internal class ProbePanel(
    private val activity: Activity,
    private val scope: CoroutineScope,
    private val allowed: () -> Boolean,
) {
    private var work: Job? = null
    private var dialog: AlertDialog? = null

    fun open(draft: String?) {
        if (!allowed()) return
        val report = TextView(activity)
        fun field(example: String) = EditText(activity).apply {
            hint = example
            isSaveEnabled = false
            maxLines = 5
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    report.text = ""
                }
            })
        }
        val code = field("fun twice(x: Int) = x * 2\nили def twice(x): return x * 2")
        val shown = field("0 → 0, 3 → 6")
        val held = field("-7 → -14")
        if (draft != null && draft.length <= ProbePlan.SOURCE_LIMIT) code.setText(draft)
        val form = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (18 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
            fun label(text: String) = addView(TextView(activity).apply { this.text = text })
            label("Разовая проверка целочисленного выражения в отдельном процессе. Без сети, модели и запуска файла. " +
                "В журнале останется решение о допуске без кода и чисел.")
            label("Одна функция Kotlin или Python до ${ProbePlan.SOURCE_LIMIT} знаков")
            label("Python · один аргумент и return. Доступны +, −, *, //, %, abs, min и max. Входы и ответы в пределах Int.")
            addView(code)
            label("Примеры. Введите вход и ожидаемый ответ через → или ->")
            addView(shown)
            label("Отдельный контроль. Всего до ${ProbePlan.INPUT_LIMIT} разных входов")
            addView(held)
            addView(report)
        }
        val scroll = ScrollView(activity).apply { addView(form) }
        val window = AlertDialog.Builder(activity)
            .setTitle("Кузница · проверка функции")
            .setView(scroll)
            .setNegativeButton("Закрыть", null)
            .setPositiveButton("Проверить один раз", null)
            .create()
        dialog = window
        window.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        window.setOnDismissListener { close() }
        window.show()
        val check = window.getButton(AlertDialog.BUTTON_POSITIVE)
        val stop = window.getButton(AlertDialog.BUTTON_NEGATIVE)
        fun status(text: String) {
            report.text = text
            scroll.post { scroll.fullScroll(android.view.View.FOCUS_DOWN) }
        }
        fun busy(value: Boolean) {
            listOf(code, shown, held, check).forEach { it.isEnabled = !value }
            stop.text = if (value) "Остановить" else "Закрыть"
        }
        check.setOnClickListener {
            if (work?.isActive == true || dialog !== window) return@setOnClickListener
            if (!allowed()) {
                status("Проверка недоступна. Проверьте допуск, питание и температуру.")
                return@setOnClickListener
            }
            val plan = ProbePlan.prepare(code.text.toString(), shown.text.toString(), held.text.toString())
            if (plan == null) {
                status("Нужны функция и две группы целых чисел. Проверьте длину текста, формат пар и повторы входов.")
                return@setOnClickListener
            }
            busy(true)
            status("Проверяю изоляцию и выражение…")
            work = scope.launch {
                val answer = ProbeClient.check(activity.applicationContext, plan) {
                    dialog === window && window.isShowing && allowed()
                }
                if (window.isShowing && dialog === window) {
                    busy(false)
                    status(if (allowed()) answer else "Проверка остановлена. Допуск изменился.")
                }
            }
        }
    }

    fun close() {
        work?.cancel()
        work = null
        dialog?.let {
            dialog = null
            it.dismiss()
        }
    }
}
